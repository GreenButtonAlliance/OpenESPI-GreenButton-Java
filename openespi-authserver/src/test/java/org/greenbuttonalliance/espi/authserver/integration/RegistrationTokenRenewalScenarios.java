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

import org.greenbuttonalliance.espi.authserver.backchannel.ApplicationInformationBackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.ClientAuthorizationBackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.backchannel.RegistrationTokenBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.registration.RegistrationAccessTokenIssuer;
import org.greenbuttonalliance.espi.authserver.registration.RegistrationTokenRenewal;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.within;
import static org.greenbuttonalliance.espi.authserver.integration.ClientRegistrationScenarios.APPLICATION_INFORMATION_URI;
import static org.greenbuttonalliance.espi.authserver.integration.ClientRegistrationScenarios.DC_ANSWER;
import static org.greenbuttonalliance.espi.authserver.integration.ClientRegistrationScenarios.THIRD_PARTY_SCOPE;
import static org.greenbuttonalliance.espi.authserver.integration.RegistrationRequests.body;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * #251: {@code FB=36_40} replaces a client's registration access token, with the Data Custodian's back-channel mocked.
 * One set of scenarios for H2 ({@code RegistrationTokenRenewalH2Test}), MySQL
 * ({@code RegistrationTokenRenewalIntegrationTest}) and PostgreSQL
 * ({@code RegistrationTokenRenewalPostgreSqlIntegrationTest}), whose row locks and snapshots differ.
 */
interface RegistrationTokenRenewalScenarios extends RegistrationRequests {

	String CLIENT_AUTHORIZATION_URI =
			"https://dc.example/DataCustodian/espi/1_1/resource/Authorization/33333333-3333-5333-8333-333333333333";
	String BULK_URI =
			"https://dc.example/DataCustodian/espi/1_1/resource/Batch/Bulk/44444444-4444-5444-8444-444444444444";

	/** The {@code principal_name} of the rows {@link #insertCustomerGrants} adds. */
	String INSERTED_CUSTOMER = "renewal-scenario-customer";

	/** A registered client, with the registration access token its registration returned. */
	record Registered(String clientId, String clientSecret, String token) {
	}

	@BeforeEach
	default void theDataCustodianAnswers() {
		doReturn(DC_ANSWER).when(dataCustodian()).registerApplication(any());
		doReturn(DC_ANSWER).when(dataCustodian()).replaceRegistrationToken(any());
		doReturn(new ClientAuthorizationBackchannelResponse(
				UUID.fromString("33333333-3333-5333-8333-333333333333"), CLIENT_AUTHORIZATION_URI, BULK_URI, null))
				.when(dataCustodian()).provisionClient(any());
	}

	@Test
	@DisplayName("#251: the new token replaces the old one, here and at the Data Custodian, and nothing else ends")
	default void theNewTokenReplacesTheOldOne() throws Exception {
		Registered client = register();
		Registered another = register();
		String clientAccessToken = (String) body(requestToken(client, "FB=34_35")).get("access_token");
		OAuth2Authorization customerGrant = customerGrant(client);

		MockHttpServletResponse response = requestToken(client, "FB=36_40");

		assertThat(response.getStatus()).isEqualTo(200);
		Map<String, Object> body = body(response);
		assertThat(body)
				.containsOnlyKeys("access_token", "token_type", "expires_in", "scope", "resourceURI",
						"authorizationURI")
				.containsEntry("scope", "FB=36_40")
				.containsEntry("resourceURI", APPLICATION_INFORMATION_URI)
				.containsEntry("authorizationURI", DC_ANSWER.authorizationUri());
		String token = (String) body.get("access_token");
		Map<String, Object> introspection = introspect(token);
		assertThat(introspection)
				.containsAllEntriesOf(Map.of("active", true, "sub", client.clientId(), "client_id", client.clientId(),
						"scope", "FB=36_40", "resourceURI", APPLICATION_INFORMATION_URI,
						"authorizationURI", DC_ANSWER.authorizationUri()))
				.hasEntrySatisfying("exp", exp -> assertThat(((Number) exp).longValue()
						- ((Number) introspection.get("iat")).longValue()).isEqualTo(Duration.ofHours(6).toSeconds()));
		assertThat(registrationTokens(client)).isEqualTo(1);
		assertThat(List.of(active(client.token()), active(clientAccessToken), active(another.token()),
				active(customerGrant.getAccessToken().getToken().getTokenValue()),
				active(customerGrant.getRefreshToken().getToken().getTokenValue())))
				.as("the old token, the client access token, another client's token, and a customer grant's two")
				.containsExactly(false, true, true, true, true);

		ArgumentCaptor<RegistrationTokenBackchannelRequest> sent =
				ArgumentCaptor.forClass(RegistrationTokenBackchannelRequest.class);
		verify(dataCustodian()).replaceRegistrationToken(sent.capture());
		assertThat(sent.getValue())
				.returns(client.clientId(), RegistrationTokenBackchannelRequest::clientId)
				.returns(token, RegistrationTokenBackchannelRequest::accessToken)
				.satisfies(request -> assertThat(UUID.fromString(request.grantKey())).isNotNull())
				.satisfies(request -> assertThat(request.expiresAt())
						.isCloseTo(Instant.now().plus(Duration.ofHours(6)), within(Duration.ofMinutes(1))));
	}

	@Test
	@DisplayName("#251: a failure at the Data Custodian is server_error, and only the old token works")
	default void aDataCustodianFailureKeepsTheOldToken() throws Exception {
		Registered client = register();
		for (RuntimeException failure : List.of(
				new DataCustodianBackchannelException("DC back-channel 404 NOT_FOUND: dc-says-no", false, 404),
				new DataCustodianBackchannelException("DC back-channel 400 BAD_REQUEST: dc-says-no", false, 400),
				new DataCustodianBackchannelException("DC back-channel transport failure: dc-says-no",
						new SocketTimeoutException("dc-says-no")))) {
			doThrow(failure).when(dataCustodian()).replaceRegistrationToken(any());

			MockHttpServletResponse refused = requestToken(client, "FB=36_40");

			assertThat(refused.getStatus()).isEqualTo(400); // what Spring answers to a server_error at this endpoint
			assertThat(body(refused))
					.containsEntry("error", "server_error")
					.containsEntry("error_description",
							"The registration access token could not be renewed. Try again later.")
					.doesNotContainKey("access_token");
			assertThat(registrationTokens(client)).isEqualTo(1);
			assertThat(active(client.token())).isTrue();
		}

		theDataCustodianAnswers();
		assertThat(requestToken(client, "FB=36_40").getStatus()).isEqualTo(200);
		assertThat(active(client.token())).isFalse();
	}

	@Test
	@DisplayName("#251: of two overlapping renewals at two AS instances, the first to reach the Data Custodian wins")
	default void theFirstOfTwoOverlappingRenewalsWins() throws Exception {
		Registered client = register();
		OAuth2Authorization first = issue(client);
		OAuth2Authorization second = issue(client);

		Overlap overlap = overlap(first, second, () -> DC_ANSWER);

		assertThat(overlap)
				.returns(List.of("renewed", "server_error"), Overlap::outcomes)
				.returns(List.of(tokenOf(first)), Overlap::accepted);
		assertThat(List.of(active(tokenOf(first)), active(tokenOf(second)), active(client.token())))
				.containsExactly(true, false, false);
		assertThat(registrationTokens(client)).isEqualTo(1);
	}

	@Test
	@DisplayName("#251: if the first of two overlapping renewals fails at the Data Custodian, the second succeeds")
	default void theSecondRenewalSurvivesTheFirstOnesFailure() throws Exception {
		Registered client = register();
		OAuth2Authorization first = issue(client);
		OAuth2Authorization second = issue(client);

		Overlap overlap = overlap(first, second, () -> {
			throw new DataCustodianBackchannelException("DC back-channel transport failure");
		});

		assertThat(overlap)
				.returns(List.of("server_error", "renewed"), Overlap::outcomes)
				.returns(List.of(tokenOf(second)), Overlap::accepted);
		assertThat(List.of(active(tokenOf(first)), active(tokenOf(second)), active(client.token())))
				.containsExactly(false, true, false);
		assertThat(registrationTokens(client)).isEqualTo(1);
	}

	/** With one DELETE for a client's other tokens, MySQL also locks rows of other clients, and the two deadlock. */
	@Test
	@DisplayName("#251: renewals of two clients do not wait for each other, and each client keeps its own new token")
	default void renewalsOfTwoClientsAreIndependent() throws Exception {
		Registered slow = register();
		Registered quick = register();
		OAuth2Authorization slowToken = issue(slow);
		OAuth2Authorization quickToken = issue(quick);
		// As in a real deployment, most of a client's rows are customer grants. Only then does MySQL look for its
		// tokens through the grant type's index, which leads to the other client's tokens as well.
		insertCustomerGrants(slow, quick);
		refreshStatistics();
		CountDownLatch slowAtTheDc = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		doAnswer(call -> {
			if (call.<RegistrationTokenBackchannelRequest>getArgument(0).accessToken().equals(tokenOf(slowToken))) {
				slowAtTheDc.countDown();
				assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
			}
			return DC_ANSWER;
		}).when(dataCustodian()).replaceRegistrationToken(any());

		boolean quickWaited = false;
		List<String> outcomes;
		try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
			Future<String> slowOutcome = executor.submit(() -> outcome(slowToken));
			Future<String> quickOutcome;
			try {
				assertThat(slowAtTheDc.await(30, TimeUnit.SECONDS)).isTrue();
				quickOutcome = executor.submit(() -> outcome(quickToken));
				try {
					quickOutcome.get(5, TimeUnit.SECONDS);
				}
				catch (TimeoutException e) {
					quickWaited = true; // go on, to see the outcome of both
				}
			}
			finally {
				release.countDown();
			}
			outcomes = List.of(slowOutcome.get(60, TimeUnit.SECONDS), quickOutcome.get(60, TimeUnit.SECONDS));
		}

		assertThat(outcomes).containsExactly("renewed", "renewed");
		assertThat(quickWaited).as("the quick renewal waited for the other client's").isFalse();
		assertThat(List.of(active(tokenOf(slowToken)), active(tokenOf(quickToken)), active(slow.token()),
				active(quick.token()))).containsExactly(true, true, false, false);
		assertThat(List.of(registrationTokens(slow), registrationTokens(quick))).containsExactly(1, 1);
	}

	@Test
	@DisplayName("#251: a new token an administrator revokes during its renewal stays revoked")
	default void aTokenRevokedDuringItsRenewalStaysRevoked() throws Exception {
		Registered client = register();
		OAuth2Authorization renewed = issue(client);
		try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
			List<Future<?>> revocation = new CopyOnWriteArrayList<>();
			doAnswer(call -> {
				Future<?> removal = executor.submit(() -> authorizations().remove(renewed));
				revocation.add(removal);
				assertThatExceptionOfType(TimeoutException.class).as("the revocation waits for the renewal")
						.isThrownBy(() -> removal.get(300, TimeUnit.MILLISECONDS));
				return DC_ANSWER;
			}).when(dataCustodian()).replaceRegistrationToken(any());

			assertThat(outcome(renewed)).isEqualTo("renewed");
			revocation.getFirst().get(30, TimeUnit.SECONDS);
		}
		assertThat(active(tokenOf(renewed))).isFalse();
		assertThat(registrationTokens(client)).isZero();
	}

	/** The outcomes of two overlapping renewals, and the tokens the Data Custodian accepted, in order. */
	record Overlap(List<String> outcomes, List<String> accepted) {
	}

	/** Runs the second renewal while the first waits for the Data Custodian, each at an AS instance of its own. */
	private Overlap overlap(OAuth2Authorization first, OAuth2Authorization second,
			Supplier<ApplicationInformationBackchannelResponse> answerToTheFirst) throws Exception {
		List<String> accepted = new CopyOnWriteArrayList<>();
		CountDownLatch firstAtTheDc = new CountDownLatch(1);
		CountDownLatch secondWaits = new CountDownLatch(1);
		doAnswer(call -> {
			String token = call.<RegistrationTokenBackchannelRequest>getArgument(0).accessToken();
			ApplicationInformationBackchannelResponse answer = DC_ANSWER;
			if (token.equals(tokenOf(first))) {
				firstAtTheDc.countDown();
				assertThat(secondWaits.await(30, TimeUnit.SECONDS)).isTrue();
				answer = answerToTheFirst.get();
			}
			accepted.add(token);
			return answer;
		}).when(dataCustodian()).replaceRegistrationToken(any());

		try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
			Future<String> firstOutcome = executor.submit(() -> outcome(first));
			Future<String> secondOutcome;
			try {
				assertThat(firstAtTheDc.await(30, TimeUnit.SECONDS)).isTrue();
				secondOutcome = executor.submit(() -> outcome(second));
				assertThatExceptionOfType(TimeoutException.class).as("the second waits for the first")
						.isThrownBy(() -> secondOutcome.get(500, TimeUnit.MILLISECONDS));
			}
			finally {
				secondWaits.countDown();
			}
			return new Overlap(List.of(firstOutcome.get(30, TimeUnit.SECONDS), secondOutcome.get(30, TimeUnit.SECONDS)),
					accepted);
		}
	}

	/** {@code renewed}, or the error code, of a renewal at another AS instance on the same database. */
	private String outcome(OAuth2Authorization authorization) {
		RegistrationTokenRenewal anotherInstance = new RegistrationTokenRenewal(
				new TransactionTemplate(context().getBean(PlatformTransactionManager.class)),
				context().getBean(RegisteredClientAdminDao.class), authorizations(), dataCustodian());
		try {
			anotherInstance.renew(authorization.getPrincipalName(), authorization);
			return "renewed";
		}
		catch (OAuth2AuthenticationException e) {
			return e.getError().getErrorCode();
		}
	}

	private Registered register() throws Exception {
		Map<String, Object> body = body(postRegistration(initialToken(),
				ClientRegistrationScenarios.registration("Renewal " + UUID.randomUUID())));
		return new Registered((String) body.get("client_id"), (String) body.get("client_secret"),
				(String) body.get("registration_access_token"));
	}

	private MockHttpServletResponse requestToken(Registered client, String scope) throws Exception {
		return requestToken(client.clientId(), client.clientSecret(), scope);
	}

	/** A new token as Spring has saved it when the token endpoint's success handler begins. */
	private OAuth2Authorization issue(Registered client) {
		return new RegistrationAccessTokenIssuer(new OAuth2AccessTokenGenerator(), authorizations(),
				context().getBean(AuthorizationServerSettings.class)).issue(registeredClient(client));
	}

	/** Brings the optimizer's numbers for {@code oauth2_authorization} up to date, where that changes its choice. */
	default void refreshStatistics() {
	}

	/** Gives each client more customer grants than the database has {@code client_credentials} rows, and at least 200. */
	private void insertCustomerGrants(Registered... clients) {
		int clientCredentials = jdbc().queryForObject("SELECT COUNT(*) FROM oauth2_authorization"
				+ " WHERE authorization_grant_type = 'client_credentials'", Integer.class);
		int perClient = Math.max(200, 2 * clientCredentials);
		for (Registered client : clients) {
			String registeredClientId = registeredClient(client).getId();
			jdbc().batchUpdate("INSERT INTO oauth2_authorization"
							+ " (id, registered_client_id, principal_name, authorization_grant_type) VALUES (?, ?, ?, ?)",
					IntStream.range(0, perClient).mapToObj(i -> new Object[] {UUID.randomUUID().toString(),
							registeredClientId, INSERTED_CUSTOMER, "authorization_code"}).toList());
		}
	}

	@AfterEach
	default void deleteTheInsertedCustomerGrants() {
		jdbc().update("DELETE FROM oauth2_authorization WHERE principal_name = ?", INSERTED_CUSTOMER);
	}

	private OAuth2Authorization customerGrant(Registered client) {
		Instant now = Instant.now();
		OAuth2Authorization grant = OAuth2Authorization.withRegisteredClient(registeredClient(client))
				.principalName("customer")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.authorizedScopes(Set.of(THIRD_PARTY_SCOPE))
				.token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "customer-" + UUID.randomUUID(), now,
						now.plusSeconds(3600), Set.of(THIRD_PARTY_SCOPE)))
				.refreshToken(new OAuth2RefreshToken("refresh-" + UUID.randomUUID(), now, now.plusSeconds(7200)))
				.build();
		authorizations().save(grant);
		return grant;
	}

	private RegisteredClient registeredClient(Registered client) {
		return context().getBean(RegisteredClientRepository.class).findByClientId(client.clientId());
	}

	private OAuth2AuthorizationService authorizations() {
		return context().getBean(OAuth2AuthorizationService.class);
	}

	private static String tokenOf(OAuth2Authorization authorization) {
		return authorization.getAccessToken().getToken().getTokenValue();
	}

	private boolean active(String token) throws Exception {
		return (boolean) introspect(token).get("active");
	}

	private int registrationTokens(Registered client) {
		return jdbc().queryForObject("SELECT COUNT(*) FROM oauth2_authorization WHERE principal_name = ?"
				+ " AND authorized_scopes = 'FB=36_40'", Integer.class, client.clientId());
	}
}
