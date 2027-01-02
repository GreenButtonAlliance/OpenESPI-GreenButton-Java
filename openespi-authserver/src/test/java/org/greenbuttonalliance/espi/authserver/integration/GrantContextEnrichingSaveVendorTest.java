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
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocations;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * #429, PR #435 round 2: a customer grant's code exchange saved through {@link GrantContextEnrichingAuthorizationService}
 * locks its {@code oauth2_authorization} row ({@code SELECT ... FOR UPDATE}) on MySQL and PostgreSQL, in a
 * {@code DataSourceTransactionManager} transaction on the delegate's {@code DataSource}: a row that is there is saved
 * as before, a row deleted first is never inserted again, queues {@code exchange_refused} inside the transaction and
 * refuses the exchange with {@code invalid_grant}. #440: of two exchanges of one code saved at once, one is refused and
 * the grant ends. H2 is covered by {@code GrantRevocationFlowIntegrationTest}.
 */
@Tag("testcontainers-it")
@DisplayName("GrantContextEnrichingAuthorizationService locked save (#429) vendor portability")
class GrantContextEnrichingSaveVendorTest {

	@AfterEach
	void clearRequest() {
		RequestContextHolder.resetRequestAttributes();
	}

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
		@DisplayName("a code exchange saves over its locked row; one whose row was deleted is refused, not re-inserted")
		void lockedSave() {
			verifyLockedSave(db, "mysql");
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
		@DisplayName("a code exchange saves over its locked row; one whose row was deleted is refused, not re-inserted")
		void lockedSave() {
			verifyLockedSave(db, "postgresql");
		}
	}

	private static void verifyLockedSave(JdbcDatabaseContainer<?> db, String vendor) {
		DataSource ds = new DriverManagerDataSource(db.getJdbcUrl(), db.getUsername(), db.getPassword());
		Flyway.configure().dataSource(ds).locations("classpath:db/vendor/" + vendor).load().migrate();
		JdbcTemplate jdbc = new JdbcTemplate(ds);
		JdbcRegisteredClientRepository clients = new JdbcRegisteredClientRepository(jdbc);
		JdbcOAuth2AuthorizationService delegate = new JdbcOAuth2AuthorizationService(jdbc, clients);
		GrantRevocations revocations = mock(GrantRevocations.class);
		List<Boolean> transactionAtRevoke = new ArrayList<>();
		doAnswer(call -> transactionAtRevoke.add(TransactionSynchronizationManager.isActualTransactionActive()))
				.when(revocations).revoke(anyString(), any());
		GrantContextEnrichingAuthorizationService service = new GrantContextEnrichingAuthorizationService(delegate,
				revocations, new TransactionTemplate(new DataSourceTransactionManager(ds)),
				GrantContextEnrichingAuthorizationService.StoredAuthorizationLock.jdbc(jdbc));
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setParameter("grant_type", "authorization_code");
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
		RegisteredClient client = client(clients);

		// the row is there: the exchange saves over it
		OAuth2Authorization kept = codeIssued(client, "corr-429-" + vendor + "-kept");
		service.save(kept);
		service.save(exchanged(kept));
		assertThat(delegate.findById(kept.getId()))
				.extracting(a -> a.getAccessToken().getToken().getTokenValue(), a -> a.getRefreshToken() != null)
				.containsExactly("access-" + kept.getId(), true);

		// the row was deleted first (an admin removed it during the exchange): refused, never inserted again
		String removedCorrelationId = "corr-429-" + vendor + "-removed";
		OAuth2Authorization removed = codeIssued(client, removedCorrelationId);
		service.save(removed);
		jdbc.update("DELETE FROM oauth2_authorization WHERE id = ?", removed.getId());
		assertThatThrownBy(() -> service.save(exchanged(removed)))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError().getErrorCode()).isEqualTo("invalid_grant"));
		assertThat(delegate.findById(removed.getId())).isNull();
		verify(revocations).revoke(removedCorrelationId, GrantRevocationReason.EXCHANGE_REFUSED);
		assertThat(transactionAtRevoke).containsExactly(true);

		// #440: one code redeemed by two servers at once, sharing only this database: one save wins, the other waits
		// for its lock, sees the used code, is refused and ends the grant, so neither's tokens stay
		String twiceCorrelationId = "corr-440-" + vendor;
		OAuth2Authorization twice = codeIssued(client, twiceCorrelationId);
		service.save(twice);
		assertThat(saveAtOnce(service, request, exchanged(twice), exchanged(twice)))
				.containsExactlyInAnyOrder("saved", "invalid_grant");
		assertThat(delegate.findById(twice.getId())).isNull();
		verify(revocations).revoke(twiceCorrelationId, GrantRevocationReason.EXCHANGE_REFUSED);

		// PR #473: one rotating refresh token used on two servers at once: one save wins and keeps its tokens, the
		// other sees that the token it presented was replaced and is refused; nothing is revoked
		OAuth2Authorization rotating = codeIssued(client, "corr-473-" + vendor);
		service.save(rotating);
		OAuth2Authorization exchanged = exchanged(rotating);
		service.save(exchanged);
		request.setParameter("grant_type", "refresh_token");
		request.setParameter("refresh_token", exchanged.getRefreshToken().getToken().getTokenValue());
		assertThat(saveAtOnce(service, request, refreshed(exchanged, "a"), refreshed(exchanged, "b")))
				.containsExactlyInAnyOrder("saved", "invalid_grant");
		assertThat(delegate.findById(rotating.getId()).getRefreshToken())
				.satisfies(stored -> assertThat(stored.isInvalidated()).isFalse())
				.satisfies(stored -> assertThat(stored.getToken().getTokenValue()).isIn("rotated-a", "rotated-b"));
		verify(revocations, never()).revoke(eq("corr-473-" + vendor), any());
	}

	/** A rotating client's refresh: a new access token and a new refresh token. */
	private static OAuth2Authorization refreshed(OAuth2Authorization authorization, String server) {
		Instant now = Instant.now();
		return OAuth2Authorization.from(authorization)
				.token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "refreshed-" + server, now,
						now.plusSeconds(3600)))
				.token(new OAuth2RefreshToken("rotated-" + server, now, now.plusSeconds(86_400)))
				.build();
	}

	/** Saves each on its own thread, started together; "saved" or the OAuth2 error code of each. */
	private static List<String> saveAtOnce(GrantContextEnrichingAuthorizationService service,
			MockHttpServletRequest request, OAuth2Authorization... authorizations) {
		CyclicBarrier start = new CyclicBarrier(authorizations.length);
		try (ExecutorService servers = Executors.newFixedThreadPool(authorizations.length)) {
			List<Future<String>> outcomes = new ArrayList<>();
			for (OAuth2Authorization authorization : authorizations) {
				outcomes.add(servers.submit(() -> {
					RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
					start.await(30, TimeUnit.SECONDS);
					try {
						service.save(authorization);
						return "saved";
					}
					catch (OAuth2AuthenticationException e) {
						return e.getError().getErrorCode();
					}
				}));
			}
			List<String> results = new ArrayList<>();
			for (Future<String> outcome : outcomes) {
				results.add(outcome.get(60, TimeUnit.SECONDS));
			}
			return results;
		}
		catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	private static RegisteredClient client(JdbcRegisteredClientRepository clients) {
		String id = UUID.randomUUID().toString();
		RegisteredClient client = RegisteredClient.withId(id)
				.clientId("tp-429-" + id.substring(0, 8))
				.clientSecret("{noop}secret-" + id)
				.clientIdIssuedAt(Instant.now())
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
				.redirectUri("https://tp.example/cb")
				.scope("FB=4_5_15")
				.build();
		clients.save(client);
		return client;
	}

	/** A customer grant as stored at the authorization request: stamped, carrying only its code. */
	private static OAuth2Authorization codeIssued(RegisteredClient client, String correlationId) {
		Instant now = Instant.now();
		return OAuth2Authorization.withRegisteredClient(client)
				.id(UUID.randomUUID().toString())
				.principalName("89b48a80-4453-5af4-beec-f80e151886f9")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB=4_5_15")
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID, correlationId)
				.token(new OAuth2AuthorizationCode("code-" + UUID.randomUUID(), now, now.plusSeconds(300)))
				.build();
	}

	/** The code exchange's save: new access and refresh tokens, the code invalidated. */
	private static OAuth2Authorization exchanged(OAuth2Authorization codeIssued) {
		Instant now = Instant.now();
		return OAuth2Authorization.from(codeIssued)
				.token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-" + codeIssued.getId(), now,
						now.plusSeconds(3600)))
				.token(new OAuth2RefreshToken("refresh-" + codeIssued.getId(), now, now.plusSeconds(86_400)))
				.invalidate(codeIssued.getToken(OAuth2AuthorizationCode.class).getToken())
				.build();
	}
}
