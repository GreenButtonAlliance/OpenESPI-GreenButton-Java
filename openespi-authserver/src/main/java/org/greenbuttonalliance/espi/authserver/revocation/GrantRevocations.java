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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;

/**
 * The one entry point for code that ends a customer grant (#429): queue the revocation in the caller's transaction
 * and, once that transaction commits, send it to the Data Custodian on the task executor. A failed or rejected send
 * never fails the caller: the retry job delivers the row.
 */
@Component
public class GrantRevocations {

	private static final Logger logger = LoggerFactory.getLogger(GrantRevocations.class);

	private final GrantRevocationOutbox outbox;
	private final GrantRevocationSender sender;
	private final TaskExecutor executor;
	private final Clock clock;

	@Autowired
	public GrantRevocations(GrantRevocationOutbox outbox, GrantRevocationSender sender,
			@Qualifier("applicationTaskExecutor") TaskExecutor executor, ObjectProvider<Clock> clock) {
		this(outbox, sender, executor, clock.getIfAvailable(Clock::systemUTC));
	}

	GrantRevocations(GrantRevocationOutbox outbox, GrantRevocationSender sender, TaskExecutor executor, Clock clock) {
		this.outbox = outbox;
		this.sender = sender;
		this.executor = executor;
		this.clock = clock;
	}

	/**
	 * Queues the grant's revocation and sends it after commit. A grant already queued has its row re-armed (a new
	 * generation, due now) and is sent after commit too: a send already in flight may have been answered before the
	 * DC saved the grant (PR #435 round 3, option A, owner ruling).
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void revoke(String correlationId, GrantRevocationReason reason) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			throw new IllegalStateException("A grant revocation must be queued inside a transaction");
		}
		if (!outbox.enqueue(correlationId, reason, clock.instant())) {
			logger.debug("Grant revocation already queued; re-armed: correlation_id={}", correlationId);
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				try {
					executor.execute(() -> sender.sendNow(correlationId));
				}
				catch (RuntimeException e) {
					// the retry job delivers the row
					logger.debug("Grant revocation send was not submitted; the retry job will send it");
				}
			}
		});
	}
}
