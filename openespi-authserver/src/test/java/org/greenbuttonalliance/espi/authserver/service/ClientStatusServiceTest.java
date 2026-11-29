/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.authserver.service;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #345: which clients {@link ClientStatusService} lets in, against the real H2 schema (db/vendor/h2, including
 * V12, which adds the status columns there). MySQL and PostgreSQL are covered end to end by the
 * {@code ClientSuspension*IntegrationTest}s.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("ClientStatusService (#345)")
class ClientStatusServiceTest {

	private static final Instant NOW = Instant.parse("2030-01-01T12:00:00Z");

	private JdbcTemplate jdbc;
	private ClientStatusService clientStatus;

	@BeforeAll
	void migrate() {
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
				"jdbc:h2:mem:client-status-345;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		Flyway.configure().dataSource(dataSource).locations("classpath:db/vendor/h2").load().migrate();
		jdbc = new JdbcTemplate(dataSource);
		clientStatus = new ClientStatusService(jdbc, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	/** Inserts a client with the given status and lock (the column default when {@code status} is omitted). */
	private String insertClient(String status, Instant lockedUntil) {
		String id = UUID.randomUUID().toString();
		jdbc.update("INSERT INTO oauth2_registered_client (id, client_id, client_name, client_authentication_methods,"
				+ " authorization_grant_types, scopes, client_settings, token_settings, locked_until)"
				+ " VALUES (?, ?, ?, 'client_secret_basic', 'client_credentials', 'FB=34_35', '{}', '{}', ?)",
				id, "cid-" + id, "client", lockedUntil == null ? null : Timestamp.from(lockedUntil));
		if (status != null) {
			jdbc.update("UPDATE oauth2_registered_client SET client_status = ? WHERE id = ?", status, id);
		}
		return id;
	}

	@ParameterizedTest(name = "status {0}, locked until now{1} min -> {2}")
	@CsvSource(nullValues = "none", value = {
			"none,      none, active",     // the column default, 'active'
			"active,    none, active",
			"suspended, none, suspended",  // until set active again
			"revoked,   none, revoked",
			"active,    60,   suspended",  // a timed suspension or lock, for another hour
			"active,    -1,   active",     // a timed suspension ends when its lock does: it ended a minute ago
			"active,    0,    active",     // a lock that ends now has ended
			"suspended, 60,   suspended",
			"suspended, -1,   suspended",  // #345 review: a lock never ends a stored suspension
			"suspended, 0,    suspended",
			"revoked,   60,   revoked",
			"revoked,   -1,   revoked"     // a revocation never ends on its own
	})
	@DisplayName("the status in force, in Java and in the list's SQL; only an active one lets the client in")
	void statusInForce(String status, Long lockMinutes, String inForce) {
		Instant lockedUntil = lockMinutes == null ? null : NOW.plus(Duration.ofMinutes(lockMinutes));
		String id = insertClient(status, lockedUntil);
		boolean active = ClientStatusService.ACTIVE.equals(inForce);

		assertThat(new Object[] {
				ClientStatusService.statusInForce(status, lockedUntil == null ? null : Timestamp.from(lockedUntil), NOW),
				jdbc.queryForObject("SELECT " + ClientStatusService.STATUS_IN_FORCE_SQL
						+ " FROM oauth2_registered_client c WHERE c.id = ?", String.class, Timestamp.from(NOW), id),
				clientStatus.isActiveId(id), clientStatus.isActiveClientId("cid-" + id)})
				.containsExactly(inForce, inForce, active, active);
	}

	@ParameterizedTest(name = "status {0}, locked until now{1} min -> reported: {2}")
	@CsvSource(nullValues = "none", value = {
			"none,      60,   true",
			"active,    60,   true",   // a timed suspension or lock: it says when the suspension ends
			"active,    -1,   false",  // a lock that has passed decides nothing
			"active,    0,    false",
			"active,    none, false",
			"suspended, 60,   false",  // a stored suspension does not end with the lock
			"revoked,   60,   false"
	})
	@DisplayName("#345 review: only a lock that decides the status is reported")
	void lockInForce(String status, Long lockMinutes, boolean reported) {
		Timestamp lockedUntil = lockMinutes == null ? null : Timestamp.from(NOW.plus(Duration.ofMinutes(lockMinutes)));

		assertThat(ClientStatusService.lockInForce(status, lockedUntil, NOW)).isEqualTo(reported ? lockedUntil : null);
	}

	@Test
	@DisplayName("a stored status other than active or suspended is revoked, in Java and in the list's SQL")
	void anyOtherStatusIsRevoked() {
		assertThat(new Object[] {ClientStatusService.statusInForce("paused", null, NOW),
				jdbc.queryForObject("SELECT " + ClientStatusService.STATUS_IN_FORCE_SQL
						+ " FROM (SELECT 'paused' AS client_status, CAST(NULL AS TIMESTAMP) AS locked_until) c",
						String.class, Timestamp.from(NOW))})
				.containsExactly(ClientStatusService.REVOKED, ClientStatusService.REVOKED);
	}

	@Test
	@DisplayName("#345 review: a lock written onto an open-ended suspension does not end it when the lock passes")
	void aLockNeverEndsAStoredSuspension() {
		String id = insertClient(ClientStatusService.SUSPENDED, null);
		jdbc.update("UPDATE oauth2_registered_client SET locked_until = ? WHERE id = ?",
				Timestamp.from(NOW.minus(Duration.ofMinutes(1))), id);

		assertThat(new boolean[] {clientStatus.isActiveId(id), clientStatus.isActiveClientId("cid-" + id)})
				.containsExactly(false, false);
	}

	@Test
	@DisplayName("now() is the service's clock, which client management reports and sets locks by")
	void nowIsTheClock() {
		assertThat(clientStatus.now()).isEqualTo(NOW);
	}

	@Test
	@DisplayName("an unknown or null client is not active")
	void unknownClientIsNotActive() {
		assertThat(new boolean[] {clientStatus.isActiveId("no-such-id"), clientStatus.isActiveClientId("no-such-client"),
				clientStatus.isActiveId(null), clientStatus.isActiveClientId(null)})
				.containsExactly(false, false, false, false);
	}

	@Test
	@DisplayName("H2's V12 accepts only the statuses MySQL and PostgreSQL accept")
	void h2RefusesAnUnknownStatus() {
		assertThatThrownBy(() -> insertClient("paused", null)).isInstanceOf(DataIntegrityViolationException.class);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource(delimiter = '|', value = {"PostgreSQL|CAST(? AS client_status_type)", "MySQL|?", "H2|?"})
	@DisplayName("the status is written as PostgreSQL's enum type there, and as text elsewhere")
	void statusParameterForTheDatabase(String productName, String parameter) {
		assertThat(ClientStatusService.statusParameterFor(productName)).isEqualTo(parameter);
	}

	@Test
	@DisplayName("the H2 database's own product name gives the plain parameter")
	void statusParameterFromTheDataSource() {
		assertThat(ClientStatusService.statusParameterFor(jdbc)).isEqualTo("?");
	}
}
