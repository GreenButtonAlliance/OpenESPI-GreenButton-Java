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

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("GrantRevocationOutbox (#429) on H2")
class GrantRevocationOutboxTest {

	private static final Instant NOW = Instant.parse("2035-01-01T00:00:00.123456Z");
	private static final String ID = "0a1b2c3d-4e5f-5a6b-8c7d-9e0f1a2b3c4d";

	private JdbcTemplate jdbc;
	private TransactionTemplate tx;
	private GrantRevocationOutbox outbox;

	@BeforeEach
	void migrate() {
		DriverManagerDataSource ds = new DriverManagerDataSource(
				"jdbc:h2:mem:outbox" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		Flyway.configure().dataSource(ds).locations("classpath:db/vendor/h2").load().migrate();
		jdbc = new JdbcTemplate(ds);
		tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
		outbox = new GrantRevocationOutbox(jdbc);
	}

	private <T> T inTx(java.util.function.Supplier<T> work) {
		return tx.execute(status -> work.get());
	}

	@Test
	@DisplayName("enqueue then claim returns the row, with the Instants unchanged")
	void enqueueThenClaim() {
		boolean queued = inTx(() -> outbox.enqueue(ID, GrantRevocationReason.CLIENT_DELETED, NOW));

		assertThat(queued).isTrue();
		assertThat(inTx(() -> outbox.claim(ID, NOW))).hasValue(
				new PendingRevocation(ID, GrantRevocationReason.CLIENT_DELETED, NOW, 0, null, null, 0));
	}

	@Test
	@DisplayName("a second enqueue of the same id returns false, keeps the first reason and re-arms the row")
	void duplicateEnqueueReArms() {
		tx.executeWithoutResult(s -> outbox.enqueue(ID, GrantRevocationReason.CLIENT_DELETED, NOW));
		// the row is leased: pushed out while its send is in flight
		tx.executeWithoutResult(s -> outbox.reschedule(ID, 0, 0, NOW.plusSeconds(300), null, null));
		boolean again = inTx(() -> outbox.enqueue(ID, GrantRevocationReason.EXCHANGE_REFUSED, NOW.plusSeconds(10)));

		assertThat(again).isFalse();
		assertThat(inTx(() -> outbox.claim(ID, NOW.plusSeconds(10)))).hasValue(
				new PendingRevocation(ID, GrantRevocationReason.CLIENT_DELETED, NOW, 0, null, null, 1));
	}

	@Test
	@DisplayName("delete and reschedule at an older generation write nothing; at the current one they apply")
	void outcomeWritesAreConditionalOnGeneration() {
		tx.executeWithoutResult(s -> outbox.enqueue(ID, GrantRevocationReason.ADMIN_TOKEN_REVOKED, NOW));
		tx.executeWithoutResult(s -> outbox.enqueue(ID, GrantRevocationReason.EXCHANGE_REFUSED, NOW));

		boolean staleReschedule = inTx(() -> outbox.reschedule(ID, 0, 1, NOW.plusSeconds(600), "HTTP 500", null));
		boolean staleDelete = inTx(() -> outbox.delete(ID, 0));

		assertThat(List.of(staleReschedule, staleDelete)).containsExactly(false, false);
		assertThat(inTx(() -> outbox.claim(ID, NOW))).hasValue(
				new PendingRevocation(ID, GrantRevocationReason.ADMIN_TOKEN_REVOKED, NOW, 0, null, null, 1));

		boolean currentReschedule = inTx(() -> outbox.reschedule(ID, 1, 1, NOW.plusSeconds(600), "HTTP 500", null));
		boolean currentDelete = inTx(() -> outbox.delete(ID, 1));

		assertThat(List.of(currentReschedule, currentDelete)).containsExactly(true, true);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dc_grant_revocation", Integer.class)).isZero();
	}

	@Test
	@DisplayName("a re-queued given-up row is due now again, at a new generation, its history kept")
	void reArmsAGivenUpRow() {
		Instant givenUp = NOW.plusSeconds(86_400);
		tx.executeWithoutResult(s -> outbox.enqueue(ID, GrantRevocationReason.CLIENT_DELETED, NOW));
		tx.executeWithoutResult(s -> outbox.reschedule(ID, 0, 400, givenUp.plusSeconds(300), "HTTP 500", givenUp));
		Instant requeued = givenUp.plusSeconds(10);

		tx.executeWithoutResult(s -> outbox.enqueue(ID, GrantRevocationReason.EXCHANGE_REFUSED, requeued));

		assertThat(inTx(() -> outbox.claimDue(requeued, 10))).singleElement().isEqualTo(
				new PendingRevocation(ID, GrantRevocationReason.CLIENT_DELETED, NOW, 400, givenUp, "HTTP 500", 1));
	}

	@Test
	@DisplayName("claimDue skips a row due in the future and honours the limit")
	void claimDue() {
		tx.executeWithoutResult(s -> {
			outbox.enqueue("a", GrantRevocationReason.REFRESH_REFUSED, NOW);
			outbox.enqueue("b", GrantRevocationReason.REFRESH_REFUSED, NOW.plusSeconds(1));
			outbox.enqueue("c", GrantRevocationReason.REFRESH_REFUSED, NOW.plusSeconds(3600));
		});

		assertThat(inTx(() -> outbox.claimDue(NOW.plusSeconds(10), 10)))
				.extracting(PendingRevocation::correlationId).containsExactly("a", "b");
		assertThat(inTx(() -> outbox.claimDue(NOW.plusSeconds(10), 1)))
				.extracting(PendingRevocation::correlationId).containsExactly("a");
	}

	@Test
	@DisplayName("reschedule moves the row on and records the failure; delete removes it")
	void rescheduleAndDelete() {
		tx.executeWithoutResult(s -> outbox.enqueue(ID, GrantRevocationReason.ADMIN_TOKEN_REVOKED, NOW));
		Instant later = NOW.plusSeconds(600);
		tx.executeWithoutResult(s -> outbox.reschedule(ID, 0, 2, later, "HTTP 503", null));

		assertThat(inTx(() -> outbox.claimDue(NOW.plusSeconds(10), 10))).isEmpty();
		assertThat(inTx(() -> outbox.claimDue(later, 10))).singleElement()
				.extracting(PendingRevocation::attempts).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT last_error FROM dc_grant_revocation", String.class)).isEqualTo("HTTP 503");

		tx.executeWithoutResult(s -> outbox.reschedule(ID, 0, 3, later, "HTTP 400", later));
		// a given-up row is kept and still retried once due
		assertThat(inTx(() -> outbox.claimDue(later, 10))).singleElement()
				.extracting(PendingRevocation::failedAt).isEqualTo(later);
		assertThat(inTx(() -> outbox.claim(ID, later))).hasValueSatisfying(p -> assertThat(p)
				.extracting(PendingRevocation::failedAt, PendingRevocation::lastError, PendingRevocation::attempts)
				.containsExactly(later, "HTTP 400", 3));

		tx.executeWithoutResult(s -> outbox.delete(ID, 0));
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dc_grant_revocation", Integer.class)).isZero();
	}

	@Test
	@DisplayName("claim by id skips a row that is leased (not yet due)")
	void claimSkipsLeasedRow() {
		tx.executeWithoutResult(s -> outbox.enqueue(ID, GrantRevocationReason.CLIENT_DELETED, NOW));
		tx.executeWithoutResult(s -> outbox.reschedule(ID, 0, 0, NOW.plusSeconds(300), null, null));

		assertThat(inTx(() -> outbox.claim(ID, NOW.plusSeconds(10)))).isEmpty();
		assertThat(inTx(() -> outbox.claim(ID, NOW.plusSeconds(300)))).isPresent();
	}

	@Test
	@DisplayName("every reason round-trips through its code")
	void reasonCodes() {
		assertThat(GrantRevocationReason.values()).extracting(GrantRevocationReason::code).containsExactly(
				"refresh_token_revoked", "admin_token_revoked", "client_tokens_revoked", "client_deleted",
				"exchange_refused", "refresh_refused");
	}

	@Test
	@DisplayName("every method refuses to run outside a transaction")
	void requiresTransaction() {
		// MANDATORY is enforced by Spring's proxy
		var ctx = new AnnotationConfigApplicationContext();
		ctx.registerBean(JdbcTemplate.class, () -> jdbc);
		ctx.registerBean(PlatformTransactionManager.class,
				() -> new DataSourceTransactionManager(jdbc.getDataSource()));
		ctx.register(TxConfig.class, GrantRevocationOutbox.class);
		ctx.refresh();
		GrantRevocationOutbox proxied = ctx.getBean(GrantRevocationOutbox.class);

		assertThatThrownBy(() -> proxied.enqueue(ID, GrantRevocationReason.CLIENT_DELETED, NOW))
				.isInstanceOf(IllegalTransactionStateException.class);
		assertThatThrownBy(() -> proxied.claimDue(NOW, 1)).isInstanceOf(IllegalTransactionStateException.class);
		assertThatThrownBy(() -> proxied.claim(ID, NOW)).isInstanceOf(IllegalTransactionStateException.class);
		assertThatThrownBy(() -> proxied.delete(ID, 0)).isInstanceOf(IllegalTransactionStateException.class);
		assertThatThrownBy(() -> proxied.reschedule(ID, 0, 1, NOW, "transport", null))
				.isInstanceOf(IllegalTransactionStateException.class);
		ctx.close();
	}

	@Configuration
	@EnableTransactionManagement
	static class TxConfig {
	}
}
