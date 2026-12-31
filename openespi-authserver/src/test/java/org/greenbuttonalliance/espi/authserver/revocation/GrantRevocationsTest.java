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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("GrantRevocations")
class GrantRevocationsTest {

	private static final Instant NOW = Instant.parse("2026-12-30T10:00:00Z");
	private static final String ID = "0f8c2a4e-6b1d-5c3a-9e7f-1a2b3c4d5e6f";

	private final GrantRevocationOutbox outbox = mock(GrantRevocationOutbox.class);
	private final GrantRevocationSender sender = mock(GrantRevocationSender.class);
	private final List<Runnable> submitted = new ArrayList<>();
	private final TaskExecutor executor = submitted::add;
	private final GrantRevocations revocations = new GrantRevocations(outbox, sender, executor,
			Clock.fixed(NOW, ZoneOffset.UTC));

	@BeforeEach
	void startTransaction() {
		TransactionSynchronizationManager.initSynchronization();
	}

	@AfterEach
	void endTransaction() {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	@Test
	@DisplayName("a new row registers an after-commit send that goes to the executor")
	void newRowSendsAfterCommit() {
		when(outbox.enqueue(ID, GrantRevocationReason.CLIENT_DELETED, NOW)).thenReturn(true);

		revocations.revoke(ID, GrantRevocationReason.CLIENT_DELETED);

		assertThat(submitted).isEmpty();
		verifyNoInteractions(sender);
		TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
		assertThat(submitted).hasSize(1);
		submitted.get(0).run();
		verify(sender).sendNow(ID);
	}

	@Test
	@DisplayName("an already queued correlation id is re-armed and also sent after commit (round 3, option A)")
	void reArmedRowSendsAfterCommit() {
		when(outbox.enqueue(ID, GrantRevocationReason.CLIENT_DELETED, NOW)).thenReturn(false);

		revocations.revoke(ID, GrantRevocationReason.CLIENT_DELETED);

		TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
		assertThat(submitted).hasSize(1);
		submitted.get(0).run();
		verify(sender).sendNow(ID);
	}

	@Test
	@DisplayName("a rolled back transaction submits nothing")
	void rollbackSubmitsNothing() {
		when(outbox.enqueue(ID, GrantRevocationReason.CLIENT_DELETED, NOW)).thenReturn(true);

		revocations.revoke(ID, GrantRevocationReason.CLIENT_DELETED);
		TransactionSynchronizationManager.getSynchronizations()
				.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

		assertThat(submitted).isEmpty();
		verifyNoInteractions(sender);
	}

	@Test
	@DisplayName("an executor that rejects the task does not fail the caller")
	void rejectedTaskIsSwallowed() {
		TaskExecutor rejecting = task -> {
			throw new TaskRejectedException("full");
		};
		GrantRevocations rejectingRevocations = new GrantRevocations(outbox, sender, rejecting,
				Clock.fixed(NOW, ZoneOffset.UTC));
		when(outbox.enqueue(ID, GrantRevocationReason.CLIENT_DELETED, NOW)).thenReturn(true);

		rejectingRevocations.revoke(ID, GrantRevocationReason.CLIENT_DELETED);

		assertThatCode(() -> TransactionSynchronizationManager.getSynchronizations()
				.forEach(TransactionSynchronization::afterCommit)).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("without an active transaction synchronization it refuses")
	void requiresTransaction() {
		TransactionSynchronizationManager.clearSynchronization();

		assertThatThrownBy(() -> revocations.revoke(ID, GrantRevocationReason.CLIENT_DELETED))
				.isInstanceOf(IllegalStateException.class);
	}
}
