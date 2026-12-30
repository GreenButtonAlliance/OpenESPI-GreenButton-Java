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

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.backchannel.GrantRevokedBackchannelRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@DisplayName("GrantRevocationSender")
class GrantRevocationSenderTest {

	private static final Instant NOW = Instant.parse("2026-12-30T10:00:00Z");
	private static final String ID = "0f8c2a4e-6b1d-5c3a-9e7f-1a2b3c4d5e6f";
	private static final String ID2 = "7a9d3b1c-2e4f-5a6b-8c0d-9e1f2a3b4c5d";

	private final GrantRevocationOutbox outbox = mock(GrantRevocationOutbox.class);
	private final DataCustodianBackchannelClient client = mock(DataCustodianBackchannelClient.class);
	private final PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
	private final GrantRevocationProperties properties = new GrantRevocationProperties(true, Duration.ofSeconds(5),
			Duration.ofSeconds(10), 20, Duration.ofSeconds(5), Duration.ofMinutes(5), Duration.ofDays(1));
	private final GrantRevocationSender sender = new GrantRevocationSender(outbox, client,
			new TransactionTemplate(txManager), properties, Clock.fixed(NOW, ZoneOffset.UTC));

	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
	private final Logger logger = (Logger) LoggerFactory.getLogger(GrantRevocationSender.class);

	@BeforeEach
	void setUp() {
		when(txManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
		logger.setLevel(Level.DEBUG);
		logs.start();
		logger.addAppender(logs);
	}

	@AfterEach
	void tearDown() {
		logger.detachAppender(logs);
	}

	private static PendingRevocation row(String id, int attempts, Instant createdAt, Instant failedAt) {
		return new PendingRevocation(id, GrantRevocationReason.REFRESH_TOKEN_REVOKED, createdAt, attempts, failedAt);
	}

	private static DataCustodianBackchannelException http(int status) {
		return new DataCustodianBackchannelException("body must never be logged", false, false, status);
	}

	@Test
	@DisplayName("a 204 deletes the row")
	void successDeletes() {
		when(outbox.claim(ID)).thenReturn(Optional.of(row(ID, 0, NOW, null)));

		sender.sendNow(ID);

		verify(client).revoked(new GrantRevokedBackchannelRequest(ID));
		verify(outbox).delete(ID);
		verify(outbox, never()).reschedule(anyString(), anyInt(), any(), any(), any());
	}

	@Test
	@DisplayName("the DC's own 404 deletes the row")
	void grantEndedDeletes() {
		when(outbox.claim(ID)).thenReturn(Optional.of(row(ID, 3, NOW.minusSeconds(60), null)));
		doThrow(new DataCustodianBackchannelException("gone", true, true, 404)).when(client).revoked(any());

		sender.sendNow(ID);

		verify(outbox).delete(ID);
		verify(outbox, never()).reschedule(anyString(), anyInt(), any(), any(), any());
	}

	@Test
	@DisplayName("a row another node holds, or already gone, sends nothing")
	void noClaimSendsNothing() {
		when(outbox.claim(ID)).thenReturn(Optional.empty());

		sender.sendNow(ID);

		verify(outbox).claim(ID);
		verifyNoMoreInteractions(outbox, client);
	}

	@Test
	@DisplayName("a 500 reschedules with attempts 1 at now + 5s and last_error HTTP 500")
	void failureReschedules() {
		when(outbox.claim(ID)).thenReturn(Optional.of(row(ID, 0, NOW, null)));
		doThrow(http(500)).when(client).revoked(any());

		sender.sendNow(ID);

		verify(outbox).reschedule(ID, 1, NOW.plusSeconds(5), "HTTP 500", null);
		verify(outbox, never()).delete(anyString());
	}

	@Test
	@DisplayName("the backoff doubles per attempt and is capped at backoff-max")
	void backoffDoublesAndCaps() {
		int[] attemptsBefore = {1, 2, 5, 6, 7, 100, 5000};
		long[] expectedSeconds = {10, 20, 160, 300, 300, 300, 300};
		for (int i = 0; i < attemptsBefore.length; i++) {
			GrantRevocationOutbox o = mock(GrantRevocationOutbox.class);
			DataCustodianBackchannelClient c = mock(DataCustodianBackchannelClient.class);
			GrantRevocationSender s = new GrantRevocationSender(o, c, new TransactionTemplate(txManager), properties,
					Clock.fixed(NOW, ZoneOffset.UTC));
			when(o.claim(ID)).thenReturn(Optional.of(row(ID, attemptsBefore[i], NOW, null)));
			doThrow(http(503)).when(c).revoked(any());

			s.sendNow(ID);

			verify(o).reschedule(ID, attemptsBefore[i] + 1, NOW.plusSeconds(expectedSeconds[i]), "HTTP 503", null);
		}
	}

	@Test
	@DisplayName("last_error is HTTP n, unexpected n, or transport")
	void lastErrorCodes() {
		when(outbox.claim(ID)).thenReturn(Optional.of(row(ID, 0, NOW, null)));
		doThrow(new DataCustodianBackchannelException("x", false, false, 200)).when(client).revoked(any());
		sender.sendNow(ID);
		verify(outbox).reschedule(ID, 1, NOW.plusSeconds(5), "unexpected 200", null);

		doThrow(new DataCustodianBackchannelException("x", new RuntimeException("io"))).when(client).revoked(any());
		sender.sendNow(ID);
		verify(outbox).reschedule(ID, 1, NOW.plusSeconds(5), "transport", null);

		doThrow(new IllegalStateException("whatever the body was")).when(client).revoked(any());
		sender.sendNow(ID);
		verify(outbox, org.mockito.Mockito.times(2)).reschedule(ID, 1, NOW.plusSeconds(5), "transport", null);
	}

	@Test
	@DisplayName("at created_at + give-up-after failed_at is set, ERROR is logged once and the retry moves to backoff-max")
	void givesUpOnce() {
		Instant created = NOW.minus(Duration.ofDays(1));
		when(outbox.claim(ID)).thenReturn(Optional.of(row(ID, 400, created, null)));
		doThrow(http(500)).when(client).revoked(any());

		sender.sendNow(ID);

		verify(outbox).reschedule(ID, 401, NOW.plus(Duration.ofMinutes(5)), "HTTP 500", NOW);
		assertThat(logs.list).filteredOn(e -> e.getLevel() == Level.ERROR).hasSize(1)
				.allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain(ID)
						.doesNotContain("body must never"));

		// a later attempt on the given-up row keeps failed_at and does not log ERROR again
		logs.list.clear();
		Instant failedAt = NOW.minusSeconds(300);
		when(outbox.claim(ID2)).thenReturn(Optional.of(row(ID2, 401, created, failedAt)));
		sender.sendNow(ID2);

		verify(outbox).reschedule(ID2, 402, NOW.plus(Duration.ofMinutes(5)), "HTTP 500", failedAt);
		assertThat(logs.list).noneMatch(e -> e.getLevel() == Level.ERROR);
	}

	@Test
	@DisplayName("no log line above DEBUG carries the correlation id or the failure's message")
	void logsNeverCarryIdOrBody() {
		when(outbox.claim(ID)).thenReturn(Optional.of(row(ID, 0, NOW, null)));
		doThrow(http(500)).when(client).revoked(any());

		sender.sendNow(ID);

		assertThat(logs.list).filteredOn(e -> e.getLevel().isGreaterOrEqual(Level.INFO))
				.isNotEmpty()
				.allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain(ID)
						.doesNotContain("body must never")
						.contains("HTTP 500"));
	}

	@Test
	@DisplayName("sendNow with the DC down leaves the row and throws nothing")
	void sendNowNeverThrows() {
		when(outbox.claim(ID)).thenReturn(Optional.of(row(ID, 0, NOW, null)));
		doThrow(new DataCustodianBackchannelException("down", new RuntimeException("refused"), true))
				.when(client).revoked(any());

		sender.sendNow(ID);

		verify(outbox, never()).delete(anyString());
		verify(outbox).reschedule(ID, 1, NOW.plusSeconds(5), "transport", null);
	}

	@Test
	@DisplayName("sendNow swallows a database failure")
	void sendNowSwallowsDatabaseFailure() {
		when(outbox.claim(ID)).thenThrow(new IllegalStateException("database down"));

		sender.sendNow(ID);

		verify(client, never()).revoked(any());
		assertThat(logs.list).filteredOn(e -> e.getLevel() == Level.WARN).hasSize(1)
				.allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain("database down"));
	}

	@Test
	@DisplayName("sendDue sends each due row, deletes the delivered ones and returns their number")
	void sendDueDelivers() {
		when(outbox.claimDue(NOW, 20)).thenReturn(List.of(row(ID, 0, NOW, null), row(ID2, 2, NOW, null)));

		int delivered = sender.sendDue();

		assertThat(delivered).isEqualTo(2);
		verify(outbox).delete(ID);
		verify(outbox).delete(ID2);
	}

	@Test
	@DisplayName("a row whose send throws IllegalStateException is rescheduled and the next row is still sent")
	void oneBadRowDoesNotStopTheBatch() {
		when(outbox.claimDue(NOW, 20)).thenReturn(List.of(row(ID, 0, NOW, null), row(ID2, 0, NOW, null)));
		doThrow(new IllegalStateException("boom")).when(client).revoked(new GrantRevokedBackchannelRequest(ID));

		int delivered = sender.sendDue();

		assertThat(delivered).isEqualTo(1);
		verify(outbox).reschedule(eq(ID), eq(1), eq(NOW.plusSeconds(5)), eq("transport"), eq(null));
		verify(outbox).delete(ID2);
	}
}
