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
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocations;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * #429: the admin bulk deletes read each customer grant's correlation id from the {@code attributes} column as
 * Spring Authorization Server's {@link JdbcOAuth2AuthorizationService} writes it on MySQL (BLOB) and PostgreSQL
 * (TEXT), and queue its revocation with the delete's reason; a client access token queues nothing. The H2 column is
 * covered by {@code GrantRevocationFlowIntegrationTest}.
 */
@Tag("testcontainers-it")
@DisplayName("RegisteredClientAdminDao bulk-delete revocations (#429) vendor portability")
class RegisteredClientAdminDaoVendorTest {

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
		@DisplayName("revoke-all and client delete pass each customer grant's correlation id with their reason")
		void bulkDeletesQueueEachCustomerGrant() {
			verifyBulkDeletes(db, "mysql");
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
		@DisplayName("revoke-all and client delete pass each customer grant's correlation id with their reason")
		void bulkDeletesQueueEachCustomerGrant() {
			verifyBulkDeletes(db, "postgresql");
		}
	}

	/** What {@code revoke} was called with. */
	private record Revoked(String correlationId, GrantRevocationReason reason) {
	}

	private static void verifyBulkDeletes(JdbcDatabaseContainer<?> db, String vendor) {
		DataSource ds = new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword());
		Flyway.configure().dataSource(ds).locations("classpath:db/vendor/" + vendor).load().migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		JdbcRegisteredClientRepository clients = new JdbcRegisteredClientRepository(jdbc);
		JdbcOAuth2AuthorizationService authorizations = new JdbcOAuth2AuthorizationService(jdbc, clients);
		GrantRevocations revocations = mock(GrantRevocations.class);
		RegisteredClientAdminDao dao = new RegisteredClientAdminDao(jdbc, revocations);
		TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(ds));

		RegisteredClient revoked = client(clients);
		authorizations.save(customerGrant(revoked, "corr-429-" + vendor + "-a"));
		authorizations.save(customerGrant(revoked, "corr-429-" + vendor + "-b"));
		authorizations.save(clientAccessToken(revoked));
		RegisteredClient deleted = client(clients);
		authorizations.save(customerGrant(deleted, "corr-429-" + vendor + "-c"));
		authorizations.save(clientAccessToken(deleted));

		Integer revokedCount = tx.execute(s -> dao.lockByClientId(revoked.getClientId())
				.map(dao::deleteAuthorizations).orElseThrow());
		RegisteredClientAdminDao.Deleted deletedCount = tx.execute(s -> dao.deleteByClientId(deleted.getClientId()));

		ArgumentCaptor<String> correlationIds = ArgumentCaptor.forClass(String.class);
		ArgumentCaptor<GrantRevocationReason> reasons = ArgumentCaptor.forClass(GrantRevocationReason.class);
		verify(revocations, times(3)).revoke(correlationIds.capture(), reasons.capture());
		List<Revoked> calls = java.util.stream.IntStream.range(0, 3)
				.mapToObj(i -> new Revoked(correlationIds.getAllValues().get(i), reasons.getAllValues().get(i)))
				.toList();
		assertThat(calls).containsExactlyInAnyOrder(
				new Revoked("corr-429-" + vendor + "-a", GrantRevocationReason.CLIENT_TOKENS_REVOKED),
				new Revoked("corr-429-" + vendor + "-b", GrantRevocationReason.CLIENT_TOKENS_REVOKED),
				new Revoked("corr-429-" + vendor + "-c", GrantRevocationReason.CLIENT_DELETED));
		assertThat(List.of(revokedCount, deletedCount.clients(), deletedCount.authorizations()))
				.containsExactly(3, 1, 2);
	}

	private static RegisteredClient client(JdbcRegisteredClientRepository clients) {
		String id = UUID.randomUUID().toString();
		RegisteredClient client = RegisteredClient.withId(id)
				.clientId("tp-429-" + id.substring(0, 8))
				.clientSecret("{noop}secret-" + id) // Spring AS refuses two clients with one secret
				.clientIdIssuedAt(Instant.now())
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.redirectUri("https://tp.example/cb")
				.scope("FB=4_5_15")
				.build();
		clients.save(client);
		return client;
	}

	private static OAuth2Authorization customerGrant(RegisteredClient client, String correlationId) {
		return authorization(client, AuthorizationGrantType.AUTHORIZATION_CODE, "89b48a80-4453-5af4-beec-f80e151886f9")
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB=4_5_15")
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID, correlationId)
				.build();
	}

	private static OAuth2Authorization clientAccessToken(RegisteredClient client) {
		return authorization(client, AuthorizationGrantType.CLIENT_CREDENTIALS, client.getClientId()).build();
	}

	private static OAuth2Authorization.Builder authorization(RegisteredClient client, AuthorizationGrantType grantType,
			String principal) {
		Instant now = Instant.now();
		return OAuth2Authorization.withRegisteredClient(client)
				.id(UUID.randomUUID().toString())
				.principalName(principal)
				.authorizationGrantType(grantType)
				.token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, UUID.randomUUID().toString(), now,
						now.plusSeconds(3600)));
	}
}
