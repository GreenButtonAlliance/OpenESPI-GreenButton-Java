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
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao.ApplicationInfo;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao.Compliance;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocations;
import org.greenbuttonalliance.espi.authserver.service.ClientAdminService;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #351: the admin client API's writes on the H2 schema (db/vendor/h2, including V13, which adds the columns the
 * create, update and list use). Before V13 a create failed on H2 after the client was saved. MySQL and PostgreSQL
 * are covered end to end by {@code ClientAdminScenarios}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Admin client API on H2 (#351)")
class ClientAdminH2Test {

	private JdbcTemplate jdbc;
	private TransactionTemplate transaction;
	private JdbcRegisteredClientRepository clients;
	private ClientAdminService clientAdmin;

	@BeforeAll
	void migrate() {
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
				"jdbc:h2:mem:client-admin-351;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		Flyway.configure().dataSource(dataSource).locations("classpath:db/vendor/h2").load().migrate();
		jdbc = new JdbcTemplate(dataSource);
		// the service's @Transactional is a proxy's in the AS; here each call runs in a transaction of its own
		transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
		clients = new JdbcRegisteredClientRepository(jdbc);
		clientAdmin = new ClientAdminService(clients,
				new RegisteredClientAdminDao(jdbc, org.mockito.Mockito.mock(GrantRevocations.class)));
	}

	private <T> T inTransaction(Supplier<T> work) {
		return transaction.execute(status -> work.get());
	}

	private RegisteredClient create() {
		String clientId = "h2-351-" + UUID.randomUUID().toString().substring(0, 8);
		RegisteredClient client = RegisteredClient.withId(UUID.randomUUID().toString())
				.clientId(clientId)
				.clientSecret("{noop}secret-" + clientId)
				.clientIdIssuedAt(Instant.now())
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.scope("FB=34_35")
				.build();
		inTransaction(() -> {
			clientAdmin.create(client, new ApplicationInfo(clientId, "H2 TP", "About H2 TP", "client_secret_basic",
					"WEB", "confidential", "gba_certified", "utility", "CA"), new Compliance("high", 200, 5), "admin-1");
			return null;
		});
		return client;
	}

	@Test
	@DisplayName("a create stores the client with its ESPI application info and columns")
	void createStoresTheEspiData() {
		RegisteredClient client = create();

		assertThat(jdbc.queryForMap("""
				SELECT c.espi_version, c.security_level, c.client_status, c.rate_limit_per_minute,
				       c.max_concurrent_sessions, c.created_by, e.security_classification, e.certification_status,
				       e.third_party_application_description, e.business_category, e.service_territory
				FROM oauth2_registered_client c JOIN espi_application_info e ON e.client_id = c.client_id
				WHERE c.client_id = ?""", client.getClientId()))
				.containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
						Map.entry("ESPI_VERSION", "4.0"), Map.entry("SECURITY_LEVEL", "high"),
						Map.entry("CLIENT_STATUS", "active"), Map.entry("RATE_LIMIT_PER_MINUTE", 200),
						Map.entry("MAX_CONCURRENT_SESSIONS", 5), Map.entry("CREATED_BY", "admin-1"),
						Map.entry("SECURITY_CLASSIFICATION", "confidential"),
						Map.entry("CERTIFICATION_STATUS", "gba_certified"),
						Map.entry("THIRD_PARTY_APPLICATION_DESCRIPTION", "About H2 TP"),
						Map.entry("BUSINESS_CATEGORY", "utility"), Map.entry("SERVICE_TERRITORY", "CA")));
	}

	@Test
	@DisplayName("a create whose ESPI data cannot be written keeps nothing, not even the client")
	void failedCreateKeepsNothing() {
		String clientId = "h2-351-bad-" + UUID.randomUUID().toString().substring(0, 8);
		RegisteredClient client = RegisteredClient.withId(UUID.randomUUID().toString())
				.clientId(clientId)
				.clientSecret("{noop}secret-" + clientId)
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.scope("FB=34_35")
				.build();

		// V13's check refuses a security level MySQL's ENUM and PostgreSQL's type refuse too
		assertThatThrownBy(() -> inTransaction(() -> {
			clientAdmin.create(client, new ApplicationInfo(clientId, "Bad", null, "client_secret_basic", "WEB",
					"internal", "self_certified", null, null), new Compliance("extreme", 100, 5), "admin-1");
			return null;
		})).isInstanceOf(RuntimeException.class);
		assertThat(clients.findByClientId(clientId)).isNull();
	}

	@Test
	@DisplayName("an update writes the client and the ESPI columns given; a missing client is not re-inserted")
	void updateWritesTheGivenColumns() {
		RegisteredClient client = create();

		boolean updated = inTransaction(() -> clientAdmin.update(client.getClientId(),
				current -> RegisteredClient.from(current).clientName("Renamed").build(),
				new Compliance("maximum", null, null), "admin-2"));
		boolean missing = inTransaction(() -> clientAdmin.update("no-such-client",
				current -> current, new Compliance("maximum", null, null), "admin-2"));

		assertThat(List.of(updated, missing)).containsExactly(true, false);
		assertThat(jdbc.queryForMap("SELECT client_name, security_level, rate_limit_per_minute, updated_by"
				+ " FROM oauth2_registered_client WHERE client_id = ?", client.getClientId()))
				.containsExactlyInAnyOrderEntriesOf(Map.of("CLIENT_NAME", "Renamed", "SECURITY_LEVEL", "maximum",
						"RATE_LIMIT_PER_MINUTE", 200, "UPDATED_BY", "admin-2"));
		assertThat(clients.findByClientId("no-such-client")).isNull();
		// #344 review: the application info keeps the client's name
		assertThat(jdbc.queryForObject("SELECT client_name FROM espi_application_info WHERE client_id = ?",
				String.class, client.getClientId())).isEqualTo("Renamed");
	}

	@Test
	@DisplayName("#349: revoking a client's tokens deletes its authorizations and keeps the client")
	void revokeTokensDeletesTheAuthorizations() {
		RegisteredClient client = create();
		AuthorizationPurgeFixtures.insertAuthorization(jdbc, false, "authz-1-" + client.getId(), client.getId(), "c1");
		AuthorizationPurgeFixtures.insertAuthorization(jdbc, false, "authz-2-" + client.getId(), client.getId(), "c2");

		OptionalInt revoked = inTransaction(() -> clientAdmin.revokeTokens(client.getClientId()));
		OptionalInt unknown = inTransaction(() -> clientAdmin.revokeTokens("no-such-client"));

		assertThat(List.of(revoked, unknown)).containsExactly(OptionalInt.of(2), OptionalInt.empty());
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM oauth2_authorization WHERE registered_client_id = ?",
				Integer.class, client.getId())).isZero();
		assertThat(clients.findByClientId(client.getClientId())).isNotNull();
	}
}
