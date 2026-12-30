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

/**
 * Sends the revocations in the outbox to the Data Custodian (#429): one row right after the transaction that queued
 * it, and the due rows from the retry job. Each attempt runs in its own transaction, which holds the row's lock
 * ({@code FOR UPDATE SKIP LOCKED}) while the call is made, so two nodes never send the same row.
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

	/** Sends one row, if this node can claim it. Never throws: the retry job delivers whatever this leaves. */
	public void sendNow(String correlationId) {
		try {
			transactionTemplate.executeWithoutResult(status ->
					outbox.claim(correlationId).ifPresent(this::attempt));
		}
		catch (RuntimeException e) {
			logger.warn("Grant revocation could not be sent now; the retry job will send it ({})", code(e));
		}
	}

	/** Sends the rows due now, one bad row never stopping the rest. Returns the number removed from the outbox. */
	public int sendDue() {
		Integer delivered = transactionTemplate.execute(status -> {
			int count = 0;
			for (PendingRevocation row : outbox.claimDue(clock.instant(), properties.batchSize())) {
				if (attempt(row)) {
					count++;
				}
			}
			return count;
		});
		return delivered == null ? 0 : delivered;
	}

	/** @return true when the row was removed (delivered, or the DC no longer has the grant) */
	private boolean attempt(PendingRevocation row) {
		try {
			client.revoked(new GrantRevokedBackchannelRequest(row.correlationId()));
		}
		catch (DataCustodianBackchannelException e) {
			if (e.isGrantEnded()) {
				outbox.delete(row.correlationId());
				return true;
			}
			fail(row, e.failureCode());
			return false;
		}
		catch (RuntimeException e) {
			fail(row, TRANSPORT);
			return false;
		}
		outbox.delete(row.correlationId());
		logger.debug("Grant revocation delivered: correlation_id={}", row.correlationId());
		return true;
	}

	private void fail(PendingRevocation row, String failureCode) {
		Instant now = clock.instant();
		int attempts = row.attempts() + 1;
		Instant failedAt = row.failedAt();
		Duration delay = backoff(attempts);
		if (failedAt == null && Duration.between(row.createdAt(), now).compareTo(properties.giveUpAfter()) >= 0) {
			failedAt = now;
			delay = properties.backoffMax();
			logger.error("Grant revocation not delivered to the Data Custodian after {}; giving up (reason={}, last"
					+ " failure {}) and retrying every {}", properties.giveUpAfter(), row.reason().code(), failureCode,
					properties.backoffMax());
		}
		else if (failedAt != null) {
			delay = properties.backoffMax();
		}
		outbox.reschedule(row.correlationId(), attempts, now.plus(delay), failureCode, failedAt);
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

	private static String code(RuntimeException e) {
		return e instanceof DataCustodianBackchannelException back ? back.failureCode() : TRANSPORT;
	}
}
