/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.revocation;

import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.backchannel.GrantRevokedBackchannelRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Function;

/**
 * Sends the revocations in the outbox to the Data Custodian (#429): one row right after the transaction that queued
 * it, and the due rows from the retry job.
 *
 * <p>Each row is sent in three steps, and the call to the Data Custodian is made in none of the transactions, so it
 * holds no row lock and no database connection:</p>
 * <ol>
 *   <li>a short transaction claims the row ({@code FOR UPDATE SKIP LOCKED}, only if it is due) and leases it: the
 *       row is rescheduled {@code backoffMax} ahead with its attempts, last error and failed-at unchanged, so no
 *       other node or run claims it while the send is in flight;</li>
 *   <li>the call is made outside any transaction;</li>
 *   <li>a second short transaction applies the outcome (delete, or the next attempt). If that write fails the row is
 *       left leased and is retried when the lease expires.</li>
 * </ol>
 *
 * <p>The lease is {@code backoffMax} (5 minutes by default), far longer than one send: the back-channel client
 * gives up after a 5 second connect timeout and a 10 second read timeout. A {@code backoffMax} configured below
 * that could let a slow send overlap a retry; the DC answers a repeat with {@code 204}, which deletes the row, or its
 * own {@code 404}, which deletes it once the row is old enough (below).</p>
 *
 * <p>Outcomes: a {@code 204} deletes the row at once. The DC's own {@code 404} (it has no grant with that
 * correlation id) deletes the row only when the row is at least {@code backoffMax} old ({@code now - createdAt >=
 * backoffMax}); a younger row that gets it is rescheduled like any failure (attempts + 1, the normal backoff,
 * {@code last_error} {@code HTTP 404}). The reason is a race with a code exchange in flight: an admin revokes a
 * client's tokens while one of its code exchanges is waiting on the DC (the {@code subscriptions} provisioning call,
 * then {@code token-issued}). The revocation can reach the DC before the DC has saved that grant, so the DC answers
 * {@code 404}; if that deleted the row, the exchange would then complete, Spring Authorization Server would store
 * the authorization again and {@code token-issued} would activate the grant: live on both sides, nothing pending. A
 * young row's {@code 404} is therefore retried until the exchange has either finished (the DC then revokes the
 * grant, {@code 204}) or can no longer finish. The window must exceed a code exchange's duration: each back-channel
 * call gives up after a 5 second connect and a 10 second read timeout, two calls, so at most about 30 seconds;
 * {@code backoffMax} (5 minutes by default) is well above that. Any other failure, the give-up rule and the lease
 * are unchanged.</p>
 *
 * <p>Logging: only the failure code ({@code HTTP n}, {@code unexpected n}, {@code transport}) is ever logged or
 * stored, never the DC's response body; the correlation id is logged at DEBUG only.</p>
 */
@Component
@EnableConfigurationProperties(GrantRevocationProperties.class)
public class GrantRevocationSender {

	private static final Logger logger = LoggerFactory.getLogger(GrantRevocationSender.class);
	private static final String TRANSPORT = "transport";

	private final GrantRevocationOutbox outbox;
	private final DataCustodianBackchannelClient client;
	private final TransactionTemplate transactionTemplate;
	private final GrantRevocationProperties properties;
	private final Clock clock;

	@Autowired
	public GrantRevocationSender(GrantRevocationOutbox outbox, DataCustodianBackchannelClient client,
			PlatformTransactionManager transactionManager, GrantRevocationProperties properties,
			ObjectProvider<Clock> clock) {
		this(outbox, client, new TransactionTemplate(transactionManager), properties,
				clock.getIfAvailable(Clock::systemUTC));
	}

	GrantRevocationSender(GrantRevocationOutbox outbox, DataCustodianBackchannelClient client,
			TransactionTemplate transactionTemplate, GrantRevocationProperties properties, Clock clock) {
		this.outbox = outbox;
		this.client = client;
		this.transactionTemplate = transactionTemplate;
		this.properties = properties;
		this.clock = clock;
	}

	/** Sends one row, if it is due and this node can claim it. Never throws: the retry job delivers what this leaves. */
	public void sendNow(String correlationId) {
		try {
			lease(now -> outbox.claim(correlationId, now)).ifPresent(this::sendAndApply);
		}
		catch (RuntimeException e) {
			logger.warn("Grant revocation could not be sent now; the retry job will send it ({})", code(e));
		}
	}

	/**
	 * Sends up to {@code batchSize} due rows, one at a time, each leased just before its own send; one failed send
	 * (or outcome write) never stops the rest. A failed lease write (the database is down) ends the run by throwing:
	 * the job logs it and the next run continues. Returns the number of rows removed from the outbox.
	 */
	public int sendDue() {
		int removed = 0;
		for (int i = 0; i < properties.batchSize(); i++) {
			Optional<PendingRevocation> row = lease(now -> outbox.claimDue(now, 1).stream().findFirst());
			if (row.isEmpty()) {
				break;
			}
			if (sendAndApply(row.get())) {
				removed++;
			}
		}
		return removed;
	}

	/** Step 1: claims a due row and leases it, in one short transaction. */
	private Optional<PendingRevocation> lease(Function<Instant, Optional<PendingRevocation>> claim) {
		Optional<PendingRevocation> leased = transactionTemplate.execute(status -> {
			Instant now = clock.instant();
			Optional<PendingRevocation> row = claim.apply(now);
			row.ifPresent(r -> outbox.reschedule(r.correlationId(), r.attempts(), now.plus(properties.backoffMax()),
					r.lastError(), r.failedAt()));
			return row;
		});
		return leased == null ? Optional.empty() : leased;
	}

	/** Steps 2 and 3. Never throws. @return true when the row was removed (delivered, or an old enough row the DC has no grant for) */
	private boolean sendAndApply(PendingRevocation row) {
		boolean removed;
		String failureCode = null;
		try {
			client.revoked(new GrantRevokedBackchannelRequest(row.correlationId()));
			removed = true;
		}
		catch (DataCustodianBackchannelException e) {
			removed = e.isGrantEnded() && oldEnoughToEnd(row);
			failureCode = removed ? null : e.failureCode();
		}
		catch (RuntimeException e) {
			removed = false;
			failureCode = TRANSPORT;
		}
		try {
			if (removed) {
				transactionTemplate.executeWithoutResult(status -> outbox.delete(row.correlationId()));
				logger.debug("Grant revocation removed from the outbox: correlation_id={}", row.correlationId());
			}
			else {
				fail(row, failureCode);
			}
			return removed;
		}
		catch (RuntimeException e) {
			// the row stays leased and is retried when the lease expires
			logger.warn("Grant revocation outcome could not be stored; it is retried when its lease expires ({})",
					code(e));
			return false;
		}
	}

	/** Whether the DC's own {@code 404} ends this row: only once the row is {@code backoffMax} old (see the class). */
	private boolean oldEnoughToEnd(PendingRevocation row) {
		return Duration.between(row.createdAt(), clock.instant()).compareTo(properties.backoffMax()) >= 0;
	}

	private void fail(PendingRevocation row, String failureCode) {
		Instant now = clock.instant();
		int attempts = row.attempts() + 1;
		Instant failedAt = row.failedAt();
		Duration delay = backoff(attempts);
		boolean givingUp = failedAt == null
				&& Duration.between(row.createdAt(), now).compareTo(properties.giveUpAfter()) >= 0;
		if (givingUp) {
			failedAt = now;
		}
		if (givingUp || failedAt != null) {
			delay = properties.backoffMax();
		}
		Instant storedFailedAt = failedAt;
		Instant next = now.plus(delay);
		transactionTemplate.executeWithoutResult(status ->
				outbox.reschedule(row.correlationId(), attempts, next, failureCode, storedFailedAt));
		if (givingUp) {
			logger.error("Grant revocation not delivered to the Data Custodian after {}; giving up (reason={}, last"
					+ " failure {}) and retrying every {}", properties.giveUpAfter(), row.reason().code(), failureCode,
					properties.backoffMax());
		}
		logger.warn("Grant revocation not delivered to the Data Custodian ({}); attempt {} will be retried",
				failureCode, attempts);
		logger.debug("Grant revocation retry scheduled: correlation_id={}", row.correlationId());
	}

	/** {@code min(backoffMax, backoffInitial * 2^(attempts - 1))}, without overflow. */
	private Duration backoff(int attempts) {
		Duration delay = properties.backoffInitial();
		for (int i = 1; i < attempts && delay.compareTo(properties.backoffMax()) < 0; i++) {
			delay = delay.multipliedBy(2);
		}
		return delay.compareTo(properties.backoffMax()) > 0 ? properties.backoffMax() : delay;
	}

	/**
	 * What the log says about a failure: the back-channel code, else the exception's simple class name (never its
	 * message), so a database failure on the lease or outcome write is not mistaken for a network one. Only the
	 * stored {@code last_error} is limited to the fixed codes.
	 */
	private static String code(RuntimeException e) {
		return e instanceof DataCustodianBackchannelException back ? back.failureCode() : e.getClass().getSimpleName();
	}
}
