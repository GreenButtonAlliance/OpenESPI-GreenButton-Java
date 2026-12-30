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
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
		return new PendingRevocation(id, GrantRevocationReason.REFRESH_TOKEN_REVOKED, createdAt, attempts, failedAt, null);
	}

	private static DataCustodianBackchannelException http(int status) {
		return new DataCustodianBackchannelException("body must never be logged", false, status);
	}

	@Test
	@DisplayName("a 204 deletes the row")
	void successDeletes() {
		when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 0, NOW, null)));

		sender.sendNow(ID);

		verify(client).revoked(new GrantRevokedBackchannelRequest(ID));
		verify(outbox).delete(ID);
		verify(outbox, times(1)).reschedule(anyString(), anyInt(), any(), any(), any()); // the lease only
	}

	private static DataCustodianBackchannelException grantEnded() {
		return new DataCustodianBackchannelException("gone", true, 404);
	}

	@Nested
	@DisplayName("the DC's own 404 ends a row only once the row is backoff-max old (the provisioning race)")
	class GrantEnded {

		@Test
		@DisplayName("a row created just now is rescheduled with attempts 1 at now + 5s and last_error HTTP 404")
		void freshRowIsRescheduled() {
			when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 0, NOW, null)));
			doThrow(grantEnded()).when(client).revoked(any());

			sender.sendNow(ID);

			verify(outbox).reschedule(ID, 1, NOW.plusSeconds(5), "HTTP 404", null);
			verify(outbox, never()).delete(anyString());
		}

		@Test
		@DisplayName("a row created just under backoff-max ago is rescheduled")
		void rowJustUnderBackoffMaxIsRescheduled() {
			Instant created = NOW.minus(Duration.ofMinutes(5)).plusMillis(1);
			when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 3, created, null)));
			doThrow(grantEnded()).when(client).revoked(any());

			sender.sendNow(ID);

			verify(outbox).reschedule(ID, 4, NOW.plusSeconds(40), "HTTP 404", null);
			verify(outbox, never()).delete(anyString());
		}

		@Test
		@DisplayName("a row created backoff-max ago is deleted")
		void rowBackoffMaxOldIsDeleted() {
			when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(
					row(ID, 3, NOW.minus(Duration.ofMinutes(5)), null)));
			doThrow(grantEnded()).when(client).revoked(any());

			sender.sendNow(ID);

			verify(outbox).delete(ID);
			verify(outbox, times(1)).reschedule(anyString(), anyInt(), any(), any(), any()); // the lease only
		}

		@Test
		@DisplayName("a 204 on a row created just now deletes it at once")
		void successOnFreshRowDeletes() {
			when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 0, NOW, null)));

			sender.sendNow(ID);

			verify(outbox).delete(ID);
			verify(outbox, times(1)).reschedule(anyString(), anyInt(), any(), any(), any()); // the lease only
		}

		@Test
		@DisplayName("revoked before the DC saved the grant: 404 keeps the row, the later 204 deletes it")
		void provisioningRace() {
			// the admin's revocation reaches the DC while the code exchange is still provisioning: unknown there
			when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 0, NOW, null)));
			doThrow(grantEnded()).when(client).revoked(any());

			sender.sendNow(ID);

			verify(outbox).reschedule(ID, 1, NOW.plusSeconds(5), "HTTP 404", null);
			verify(outbox, never()).delete(anyString());

			// the exchange then completed (the DC saved and activated the grant); the retry revokes it there
			Instant later = NOW.plusSeconds(5);
			GrantRevocationSender retry = new GrantRevocationSender(outbox, client, new TransactionTemplate(txManager),
					properties, Clock.fixed(later, ZoneOffset.UTC));
			when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 1, NOW, null)));
			doAnswer(call -> null).when(client).revoked(any());

			retry.sendNow(ID);

			verify(client, times(2)).revoked(new GrantRevokedBackchannelRequest(ID));
			verify(outbox).delete(ID);
		}
	}

	@Test
	@DisplayName("a row another node holds, or already gone, sends nothing")
	void noClaimSendsNothing() {
		when(outbox.claim(eq(ID), any())).thenReturn(Optional.empty());

		sender.sendNow(ID);

		verify(outbox).claim(ID, NOW);
		verifyNoMoreInteractions(outbox, client);
	}

	@Test
	@DisplayName("a 500 reschedules with attempts 1 at now + 5s and last_error HTTP 500")
	void failureReschedules() {
		when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 0, NOW, null)));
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
			when(o.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, attemptsBefore[i], NOW, null)));
			doThrow(http(503)).when(c).revoked(any());

			s.sendNow(ID);

			verify(o).reschedule(ID, attemptsBefore[i] + 1, NOW.plusSeconds(expectedSeconds[i]), "HTTP 503", null);
		}
	}

	@Test
	@DisplayName("last_error is HTTP n, unexpected n, or transport")
	void lastErrorCodes() {
		when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 0, NOW, null)));
		doThrow(new DataCustodianBackchannelException("x", false, 200)).when(client).revoked(any());
		sender.sendNow(ID);
		verify(outbox).reschedule(ID, 1, NOW.plusSeconds(5), "unexpected 200", null);

		doThrow(new DataCustodianBackchannelException("x", new RuntimeException("io"))).when(client).revoked(any());
		sender.sendNow(ID);
		verify(outbox).reschedule(ID, 1, NOW.plusSeconds(5), "transport", null);

		doThrow(new IllegalStateException("whatever the body was")).when(client).revoked(any());
		sender.sendNow(ID);
		verify(outbox, times(2)).reschedule(ID, 1, NOW.plusSeconds(5), "transport", null);
	}

	@Test
	@DisplayName("at created_at + give-up-after failed_at is set, ERROR is logged once and the retry moves to backoff-max")
	void givesUpOnce() {
		Instant created = NOW.minus(Duration.ofDays(1));
		when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 400, created, null)));
		doThrow(http(500)).when(client).revoked(any());

		sender.sendNow(ID);

		verify(outbox).reschedule(ID, 401, NOW.plus(Duration.ofMinutes(5)), "HTTP 500", NOW);
		assertThat(logs.list).filteredOn(e -> e.getLevel() == Level.ERROR).hasSize(1)
				.allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain(ID)
						.doesNotContain("body must never"));

		// a later attempt on the given-up row keeps failed_at and does not log ERROR again
		logs.list.clear();
		Instant failedAt = NOW.minusSeconds(300);
		when(outbox.claim(eq(ID2), any())).thenReturn(Optional.of(row(ID2, 401, created, failedAt)));
		sender.sendNow(ID2);

		verify(outbox).reschedule(ID2, 402, NOW.plus(Duration.ofMinutes(5)), "HTTP 500", failedAt);
		assertThat(logs.list).noneMatch(e -> e.getLevel() == Level.ERROR);
	}

	@Test
	@DisplayName("no log line above DEBUG carries the correlation id or the failure's message")
	void logsNeverCarryIdOrBody() {
		when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 0, NOW, null)));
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
		when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(row(ID, 0, NOW, null)));
		doThrow(new DataCustodianBackchannelException("down", new RuntimeException("refused")))
				.when(client).revoked(any());

		sender.sendNow(ID);

		verify(outbox, never()).delete(anyString());
		verify(outbox).reschedule(ID, 1, NOW.plusSeconds(5), "transport", null);
	}

	@Test
	@DisplayName("sendNow swallows a database failure")
	void sendNowSwallowsDatabaseFailure() {
		when(outbox.claim(eq(ID), any())).thenThrow(new IllegalStateException("database down"));

		sender.sendNow(ID);

		verify(client, never()).revoked(any());
		assertThat(logs.list).filteredOn(e -> e.getLevel() == Level.WARN).hasSize(1)
				.allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain("database down"));
	}

	@Test
	@DisplayName("sendDue sends each due row, deletes the delivered ones and returns their number")
	void sendDueDelivers() {
		when(outbox.claimDue(NOW, 1)).thenReturn(List.of(row(ID, 0, NOW, null)), List.of(row(ID2, 2, NOW, null)),
				List.of());

		int delivered = sender.sendDue();

		assertThat(delivered).isEqualTo(2);
		verify(outbox).delete(ID);
		verify(outbox).delete(ID2);
	}

	@Test
	@DisplayName("a row whose send throws IllegalStateException is rescheduled and the next row is still sent")
	void oneBadRowDoesNotStopTheBatch() {
		when(outbox.claimDue(NOW, 1)).thenReturn(List.of(row(ID, 0, NOW, null)), List.of(row(ID2, 0, NOW, null)),
				List.of());
		doThrow(new IllegalStateException("boom")).when(client).revoked(new GrantRevokedBackchannelRequest(ID));

		int delivered = sender.sendDue();

		assertThat(delivered).isEqualTo(1);
		verify(outbox).reschedule(eq(ID), eq(1), eq(NOW.plusSeconds(5)), eq("transport"), eq(null));
		verify(outbox).delete(ID2);
	}

	@Test
	@DisplayName("the lease reschedules the claimed row backoff-max ahead with attempts, last_error and failed_at unchanged")
	void leaseKeepsTheRowsState() {
		Instant failedAt = NOW.minusSeconds(900);
		when(outbox.claim(eq(ID), any())).thenReturn(Optional.of(
				new PendingRevocation(ID, GrantRevocationReason.REFRESH_REFUSED, NOW.minusSeconds(9000), 7, failedAt,
						"HTTP 502")));

		sender.sendNow(ID);

		verify(outbox).reschedule(ID, 7, NOW.plus(Duration.ofMinutes(5)), "HTTP 502", failedAt);
	}

	@Test
	@DisplayName("sendDue stops after batch-size rows, and when nothing is due")
	void sendDueBounds() {
		GrantRevocationProperties two = new GrantRevocationProperties(true, Duration.ofSeconds(5),
				Duration.ofSeconds(10), 2, Duration.ofSeconds(5), Duration.ofMinutes(5), Duration.ofDays(1));
		GrantRevocationSender bounded = new GrantRevocationSender(outbox, client, new TransactionTemplate(txManager),
				two, Clock.fixed(NOW, ZoneOffset.UTC));
		when(outbox.claimDue(NOW, 1)).thenReturn(List.of(row(ID, 0, NOW, null)), List.of(row(ID2, 0, NOW, null)),
				List.of(row("third", 0, NOW, null)));

		assertThat(bounded.sendDue()).isEqualTo(2);
		verify(outbox, times(2)).claimDue(NOW, 1);
	}

	@Nested
	@DisplayName("against a real database and transaction manager")
	class WithDatabase {

		private final DriverManagerDataSource ds = new DriverManagerDataSource(
				"jdbc:h2:mem:sender" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		private final DataSourceTransactionManager realTx = new DataSourceTransactionManager(ds);
		private final TransactionTemplate tx = new TransactionTemplate(realTx);
		private final JdbcTemplate jdbc = new JdbcTemplate(ds);
		private final DataCustodianBackchannelClient dc = mock(DataCustodianBackchannelClient.class);
		private GrantRevocationOutbox real;
		private GrantRevocationOutbox spied;
		private GrantRevocationSender dbSender;

		@BeforeEach
		void migrate() {
			Flyway.configure().dataSource(ds).locations("classpath:db/vendor/h2").load().migrate();
			real = new GrantRevocationOutbox(jdbc);
			spied = spy(real);
			dbSender = new GrantRevocationSender(spied, dc, tx, properties, Clock.fixed(NOW, ZoneOffset.UTC));
		}

		private void queue(String id) {
			tx.executeWithoutResult(s -> real.enqueue(id, GrantRevocationReason.CLIENT_DELETED, NOW));
		}

		private List<PendingRevocation> dueAt(Instant at) {
			return tx.execute(s -> real.claimDue(at, 10));
		}

		private int rows() {
			return jdbc.queryForObject("SELECT COUNT(*) FROM dc_grant_revocation", Integer.class);
		}

		@Test
		@DisplayName("the call to the DC runs outside any transaction, with the row leased")
		void sendRunsOutsideATransaction() {
			queue(ID);
			boolean[] activeDuringSend = {true};
			String[] rowDuringSend = new String[1];
			doAnswer(call -> {
				activeDuringSend[0] = TransactionSynchronizationManager.isActualTransactionActive();
				rowDuringSend[0] = jdbc.queryForObject("SELECT next_attempt_at FROM dc_grant_revocation",
						String.class);
				return null;
			}).when(dc).revoked(any());

			dbSender.sendNow(ID);

			assertThat(activeDuringSend[0]).isFalse();
			assertThat(rowDuringSend[0]).startsWith("2026-12-30 10:05:00");
			assertThat(rows()).isZero();
		}

		@Test
		@DisplayName("the lease keeps attempts, last_error and failed_at in the stored row")
		void leaseKeepsStoredState() {
			queue(ID);
			tx.executeWithoutResult(s -> real.reschedule(ID, 3, NOW, "HTTP 500", NOW.minusSeconds(60)));
			Object[] during = new Object[3];
			doAnswer(call -> {
				var row = jdbc.queryForMap("SELECT attempts, last_error, failed_at FROM dc_grant_revocation");
				during[0] = row.get("ATTEMPTS");
				during[1] = row.get("LAST_ERROR");
				during[2] = row.get("FAILED_AT");
				throw http(500);
			}).when(dc).revoked(any());

			dbSender.sendNow(ID);

			assertThat(during[0]).isEqualTo(3);
			assertThat(during[1]).isEqualTo("HTTP 500");
			assertThat(during[2]).isNotNull();
		}

		@Test
		@DisplayName("sendNow skips a row another node has leased")
		void sendNowSkipsLeasedRow() {
			queue(ID);
			tx.executeWithoutResult(s -> real.reschedule(ID, 0, NOW.plusSeconds(300), null, null));

			dbSender.sendNow(ID);

			verify(dc, never()).revoked(any());
			assertThat(rows()).isEqualTo(1);
		}

		@Test
		@DisplayName("a failing outcome write for row 1 neither stops row 2 nor undoes its delete")
		void failingOutcomeWriteDoesNotAffectNextRow() {
			queue(ID);
			tx.executeWithoutResult(s -> real.enqueue(ID2, GrantRevocationReason.CLIENT_DELETED, NOW.plusSeconds(1)));
			GrantRevocationSender later = new GrantRevocationSender(spied, dc, tx, properties,
					Clock.fixed(NOW.plusSeconds(10), ZoneOffset.UTC));
			doThrow(new IllegalStateException("write failed")).when(spied).delete(ID);

			int removed = later.sendDue();

			assertThat(removed).isEqualTo(1);
			assertThat(jdbc.queryForList("SELECT correlation_id FROM dc_grant_revocation", String.class))
					.containsExactly(ID);
			// row 1 stays leased, so it is not claimed again until the lease expires
			assertThat(dueAt(NOW.plusSeconds(60))).isEmpty();
			assertThat(dueAt(NOW.plusSeconds(400))).hasSize(1);
		}
	}
}
