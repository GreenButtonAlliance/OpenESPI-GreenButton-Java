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
		@DisplayName("a duplicate enqueue keeps the transaction usable and the first reason")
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
				return List.of(first, second, after.orElseThrow().reason());
			});

			assertThat(results).containsExactly(true, false, GrantRevocationReason.CLIENT_DELETED);
		}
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
