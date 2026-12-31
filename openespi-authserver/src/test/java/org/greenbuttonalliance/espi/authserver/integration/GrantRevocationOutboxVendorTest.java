/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.integration;

import org.flywaydb.core.Flyway;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationOutbox;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.greenbuttonalliance.espi.authserver.revocation.PendingRevocation;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The {@code dc_grant_revocation} outbox on MySQL and PostgreSQL (#429): the real vendor migrations, the
 * {@code FOR UPDATE SKIP LOCKED} row claim seen from a second connection, and the exact microsecond round trip.
 */
@Tag("testcontainers-it")
@DisplayName("GrantRevocationOutbox (#429) vendor portability")
class GrantRevocationOutboxVendorTest {

	private static final Instant PRECISE = Instant.parse("2040-01-01T00:00:00.123456Z");

	@Nested
	@TestInstance(TestInstance.Lifecycle.PER_CLASS)
	@DisplayName("MySQL (db/vendor/mysql)")
	class MySql {
		private final MySQLContainer<?> db = new MySQLContainer<>("mysql:8.0")
				.withDatabaseName("oauth2_authserver").withUsername("test_user").withPassword("test_password");

		@BeforeAll
		void start() {
			db.start();
		}

		@AfterAll
		void stop() {
			db.stop();
		}

		@Test
		@DisplayName("a second connection skips the row the first holds; DATETIME(6) keeps the microseconds")
		void skipLockedAndPrecision() {
			verify(db, "mysql");
		}

		@Test
		@DisplayName("round 3: a re-queue re-arms the leased row; outcome writes apply only at its generation")
		void reArmAndConditionalOutcome() {
			reArm(db, "mysql");
		}
	}

	@Nested
	@TestInstance(TestInstance.Lifecycle.PER_CLASS)
	@DisplayName("PostgreSQL (db/vendor/postgresql)")
	class Postgres {
		private final PostgreSQLContainer<?> db = new PostgreSQLContainer<>("postgres:18")
				.withDatabaseName("oauth2_authserver").withUsername("test_user").withPassword("test_password");

		@BeforeAll
		void start() {
			db.start();
		}

		@AfterAll
		void stop() {
			db.stop();
		}

		@Test
		@DisplayName("a second connection skips the row the first holds; TIMESTAMP(6) keeps the microseconds")
		void skipLockedAndPrecision() {
			verify(db, "postgresql");
		}

		@Test
		@DisplayName("a duplicate enqueue keeps the transaction usable and the first reason, and re-arms the row")
		void duplicateDoesNotAbortTransaction() {
			DataSource ds = new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword());
			Flyway.configure().dataSource(ds).locations("classpath:db/vendor/postgresql").load().migrate();
			GrantRevocationOutbox outbox = new GrantRevocationOutbox(new JdbcTemplate(ds));
			TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(ds));

			List<Object> results = tx.execute(s -> {
				boolean first = outbox.enqueue("dup", GrantRevocationReason.CLIENT_DELETED, PRECISE);
				boolean second = outbox.enqueue("dup", GrantRevocationReason.EXCHANGE_REFUSED, PRECISE);
				// would fail with "current transaction is aborted" had the duplicate raised
				Optional<PendingRevocation> after = outbox.claim("dup", PRECISE);
				return List.of(first, second, after.orElseThrow().reason(), after.orElseThrow().generation());
			});

			assertThat(results).containsExactly(true, false, GrantRevocationReason.CLIENT_DELETED, 1L);
		}

		@Test
		@DisplayName("round 3: a re-queue re-arms the leased row; outcome writes apply only at its generation")
		void reArmAndConditionalOutcome() {
			reArm(db, "postgresql");
		}
	}

	/**
	 * Option A of PR #435 round 3: the vendor upsert re-arms a leased row (generation + 1, due now) in the caller's
	 * transaction, and the old lease's delete and reschedule then write nothing.
	 */
	private static void reArm(JdbcDatabaseContainer<?> db, String vendor) {
		DataSource ds = new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword());
		Flyway.configure().dataSource(ds).locations("classpath:db/vendor/" + vendor).load().migrate();
		GrantRevocationOutbox outbox = new GrantRevocationOutbox(new JdbcTemplate(ds));
		TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
		String id = "rearm-" + vendor;
		Instant requeuedAt = PRECISE.plusSeconds(10);
		tx.executeWithoutResult(s -> {
			outbox.enqueue(id, GrantRevocationReason.ADMIN_TOKEN_REVOKED, PRECISE);
			// leased: pushed out while the send is in flight
			outbox.reschedule(id, 0, 0, PRECISE.plusSeconds(300), null, null);
		});

		List<Object> writes = tx.execute(s -> List.of(
				outbox.enqueue(id, GrantRevocationReason.EXCHANGE_REFUSED, requeuedAt),
				// the old lease's outcomes
				outbox.delete(id, 0),
				outbox.reschedule(id, 0, 1, PRECISE.plusSeconds(600), "HTTP 500", null)));

		Optional<PendingRevocation> reArmed = tx.execute(s -> outbox.claim(id, requeuedAt));
		Boolean deletedAtNewGeneration = tx.execute(s -> outbox.delete(id, 1));

		assertThat(writes).containsExactly(false, false, false);
		assertThat(reArmed).hasValue(new PendingRevocation(id, GrantRevocationReason.ADMIN_TOKEN_REVOKED, PRECISE, 0,
				null, null, 1));
		assertThat(deletedAtNewGeneration).isTrue();
	}

	private static void verify(JdbcDatabaseContainer<?> db, String vendor) {
		DataSource ds = new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword());
		Flyway.configure().dataSource(ds).locations("classpath:db/vendor/" + vendor).load().migrate();
		GrantRevocationOutbox outbox = new GrantRevocationOutbox(new JdbcTemplate(ds));
		TransactionTemplate first = new TransactionTemplate(new DataSourceTransactionManager(ds));
		TransactionTemplate second = new TransactionTemplate(new DataSourceTransactionManager(ds));
		first.executeWithoutResult(s -> {
			outbox.enqueue("held", GrantRevocationReason.CLIENT_DELETED, PRECISE);
			outbox.enqueue("free", GrantRevocationReason.REFRESH_REFUSED, PRECISE.plusSeconds(1));
		});

		List<String> firstSaw = first.execute(s -> {
			List<PendingRevocation> mine = outbox.claimDue(PRECISE.plusSeconds(10), 1);
			// the second transaction runs on its own thread, so on its own connection
			List<String> theirs = CompletableFuture.supplyAsync(() -> second.execute(t ->
					outbox.claimDue(PRECISE.plusSeconds(10), 10).stream().map(PendingRevocation::correlationId).toList()))
					.join();
			assertThat(theirs).containsExactly("free");
			return mine.stream().map(PendingRevocation::correlationId).toList();
		});

		assertThat(firstSaw).containsExactly("held");
		Optional<PendingRevocation> held = first.execute(s -> outbox.claim("held", PRECISE));
		assertThat(held)
				.hasValueSatisfying(p -> assertThat(p.createdAt()).isEqualTo(PRECISE));
	}
}
