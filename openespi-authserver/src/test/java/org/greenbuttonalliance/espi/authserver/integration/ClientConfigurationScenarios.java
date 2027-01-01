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

import org.greenbuttonalliance.espi.authserver.backchannel.ClientAuthorizationBackchannelResponse;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.greenbuttonalliance.espi.authserver.registration.ClientConfigurationController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.greenbuttonalliance.espi.authserver.integration.ClientRegistrationScenarios.DC_ANSWER;
import static org.greenbuttonalliance.espi.authserver.integration.ClientRegistrationScenarios.THIRD_PARTY_SCOPE;
import static org.greenbuttonalliance.espi.authserver.integration.RegistrationRequests.body;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #251: {@code GET /oauth2/register/{client_id}} (RFC 7592 section 2.1) with the Data Custodian's back-channel mocked.
 * One set of scenarios for H2 ({@code ClientConfigurationH2Test}), MySQL ({@code ClientConfigurationIntegrationTest})
 * and PostgreSQL ({@code ClientConfigurationPostgreSqlIntegrationTest}).
 */
interface ClientConfigurationScenarios extends RegistrationRequests {

	/** A registered client, with the registration response its registration returned. */
	record Registered(String clientId, String clientSecret, String token, Map<String, Object> response) {
	}

	@BeforeEach
	default void theDataCustodianAnswers() {
		doReturn(DC_ANSWER).when(dataCustodian()).registerApplication(any());
		doReturn(DC_ANSWER).when(dataCustodian()).replaceRegistrationToken(any());
		doReturn(new ClientAuthorizationBackchannelResponse(UUID.fromString("33333333-3333-5333-8333-333333333333"),
				"https://dc.example/DataCustodian/espi/1_1/resource/Authorization/33333333-3333-5333-8333-333333333333",
				"https://dc.example/DataCustodian/espi/1_1/resource/Batch/Bulk/44444444-4444-5444-8444-444444444444",
				null)).when(dataCustodian()).provisionClient(any());
	}

	@Test
	@DisplayName("#251: a client reads its registration, as registered, without its secret, and the token it used")
	default void aClientReadsItsRegistration() throws Exception {
		Registered client = register();
		clearInvocations(dataCustodian());

		MockHttpServletResponse response = read(client.clientId(), client.token());

		Map<String, Object> expected = new LinkedHashMap<>(client.response());
		expected.remove("client_secret");
		assertThat(response)
				.returns(200, MockHttpServletResponse::getStatus)
				.satisfies(r -> assertThat(r.getContentType()).startsWith("application/json"))
				.satisfies(r -> assertThat(r.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store"))
				.satisfies(r -> assertThat(text(r)).doesNotContain(client.clientSecret()));
		assertThat(body(response)).isEqualTo(expected)
				.containsEntry("registration_access_token", client.token())
				.doesNotContainKey("client_secret");
		verifyNoInteractions(dataCustodian());
	}

	@Test
	@DisplayName("#251: after a renewal the new token reads the registration, and repeats itself")
	default void theNewTokenReadsTheRegistration() throws Exception {
		Registered client = register();
		String renewed = (String) body(requestToken(client.clientId(), client.clientSecret(), "FB=36_40"))
				.get("access_token");

		MockHttpServletResponse response = read(client.clientId(), renewed);

		assertThat(response.getStatus()).isEqualTo(200);
		assertThat(body(response)).containsEntry("registration_access_token", renewed)
				.containsEntry("resourceURI", DC_ANSWER.applicationInformationUri());
	}

	@Test
	@DisplayName("#251: another client's id, an unknown id and a token of another kind all get the same 403")
	default void everyRefusalToAnotherIdOrKindIsTheSame403() throws Exception {
		Registered client = register();
		Registered another = register();
		String clientAccessToken = (String) body(requestToken(client.clientId(), client.clientSecret(), "FB=34_35"))
				.get("access_token");
		String createToken = initialToken();
		String customerToken = customerToken(client);

		List<MockHttpServletResponse> refused = List.of(
				read(another.clientId(), client.token()),
				read("no-such-client-" + UUID.randomUUID(), client.token()),
				read(client.clientId(), clientAccessToken),
				read(client.clientId(), createToken),
				read("espi_registrar", createToken),
				read(client.clientId(), customerToken));

		assertThat(refused).extracting(MockHttpServletResponse::getStatus).containsOnly(403);
		assertThat(refused).extracting(ClientConfigurationScenarios::text).containsOnly(text(refused.get(0)));
		assertThat(refused).extracting(MockHttpServletResponse::getContentType).containsOnly(refused.get(0).getContentType());
		assertThat(refused).extracting(r -> r.getHeader(HttpHeaders.WWW_AUTHENTICATE))
				.containsOnly(refused.get(0).getHeader(HttpHeaders.WWW_AUTHENTICATE));
		assertThat(refused).extracting(r -> r.getHeader(HttpHeaders.CACHE_CONTROL))
				.allSatisfy(cacheControl -> assertThat(cacheControl).contains("no-store"));
		assertThat(text(refused.get(0))).doesNotContain(client.clientId(), another.clientId());
	}

	@Test
	@DisplayName("#251: no token, an unknown token, an expired one, a replaced one and a suspended client get 401")
	default void aTokenThatDoesNotWorkGets401() throws Exception {
		Registered client = register();
		Registered expired = register();
		Registered replaced = register();
		Registered suspended = register();
		Registered revoked = register();
		mvc().perform(post("/oauth2/revoke").with(httpBasic(revoked.clientId(), revoked.clientSecret()))
				.param("token", revoked.token())).andExpect(status().isOk());
		jdbc().update("UPDATE oauth2_authorization SET access_token_issued_at = ?, access_token_expires_at = ?"
				+ " WHERE principal_name = ? AND authorized_scopes = 'FB=36_40'",
				Timestamp.from(Instant.now().minus(Duration.ofHours(7))),
				Timestamp.from(Instant.now().minus(Duration.ofHours(1))), expired.clientId());
		requestToken(replaced.clientId(), replaced.clientSecret(), "FB=36_40");
		jdbc().update("UPDATE oauth2_registered_client SET locked_until = ? WHERE client_id = ?",
				Timestamp.from(Instant.now().plus(Duration.ofHours(1))), suspended.clientId());

		List<MockHttpServletResponse> refused = List.of(
				mvcGet(client.clientId(), null),
				read(client.clientId(), "not-a-token-" + UUID.randomUUID()),
				read(expired.clientId(), expired.token()),
				read(replaced.clientId(), replaced.token()),
				read(suspended.clientId(), suspended.token()),
				read(revoked.clientId(), revoked.token()));

		assertThat(refused).extracting(MockHttpServletResponse::getStatus).containsOnly(401);
		assertThat(refused).extracting(r -> r.getHeader(HttpHeaders.WWW_AUTHENTICATE))
				.allSatisfy(challenge -> assertThat(challenge).startsWith("Bearer"));
		assertThat(read(client.clientId(), client.token()).getStatus()).isEqualTo(200);
	}

	@Test
	@DisplayName("#251: a client whose stored registration is gone gets 401, and one WARN naming only its id")
	default void aClientWithoutAStoredRegistrationGets401() throws Exception {
		Registered client = register();
		jdbc().update("DELETE FROM espi_application_info WHERE client_id = ?", client.clientId());
		Logger logger = (Logger) LoggerFactory.getLogger(ClientConfigurationController.class);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		try {
			MockHttpServletResponse response = read(client.clientId(), client.token());

			assertThat(response.getStatus()).isEqualTo(401);
			assertThat(response.getHeader(HttpHeaders.WWW_AUTHENTICATE)).startsWith("Bearer");
		}
		finally {
			logger.detachAppender(appender);
		}
		assertThat(appender.list).singleElement()
				.returns(Level.WARN, ILoggingEvent::getLevel)
				.satisfies(event -> assertThat(event.getFormattedMessage()).contains(client.clientId())
						.doesNotContain(client.token(), client.clientSecret()));
	}

	/**
	 * {@code {id}} is the client's own id. Below the endpoint only one segment belongs to the registration chain: the
	 * others fall to the session-login chain (302 to the login page), and the firewall refuses an encoded slash.
	 */
	@ParameterizedTest(name = "{0} -> {1}")
	@CsvSource(delimiter = '|', textBlock = """
			/oauth2/register/        | 404
			/oauth2/register/{id}/   | 302
			/oauth2/register/{id}/x  | 302
			/oauth2/register/{id}%2F | 400
			""")
	@DisplayName("#251: other shapes of the path, with a valid token, never answer with the registration")
	default void otherPathShapesDoNotAnswerWithTheRegistration(String pattern, int expected) throws Exception {
		Registered client = register();

		MockHttpServletResponse response = mvc().perform(get(URI.create(pattern.replace("{id}", client.clientId())))
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + client.token())).andReturn().getResponse();

		assertThat(response.getStatus()).isEqualTo(expected);
		assertThat(text(response)).doesNotContain(client.token(), "registration_client_uri");
	}

	@Test
	@DisplayName("#251: any method but GET is 405 with a valid token, and 401 without one")
	default void onlyGetIsAllowed() throws Exception {
		Registered client = register();
		String url = "/oauth2/register/" + client.clientId();
		for (HttpMethod method : List.of(HttpMethod.PUT, HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.PATCH,
				HttpMethod.OPTIONS, HttpMethod.POST)) {
			MockHttpServletResponse withoutToken = mvc().perform(request(method, url).contentType("application/json")
					.content("{}")).andReturn().getResponse();
			MockHttpServletResponse withToken = mvc().perform(request(method, url).contentType("application/json")
					.content("{}").header(HttpHeaders.AUTHORIZATION, "Bearer " + client.token()))
					.andReturn().getResponse();

			assertThat(withToken).as("%s with a token", method)
					.returns(405, MockHttpServletResponse::getStatus)
					.returns("GET", r -> r.getHeader(HttpHeaders.ALLOW));
			assertThat(withoutToken.getStatus()).as("%s without one", method).isEqualTo(401);
		}
		assertThat(read(client.clientId(), client.token()).getStatus()).isEqualTo(200);
	}

	private Registered register() throws Exception {
		Map<String, Object> response = body(postRegistration(initialToken(),
				ClientRegistrationScenarios.registration("Configuration " + UUID.randomUUID())));
		return new Registered((String) response.get("client_id"), (String) response.get("client_secret"),
				(String) response.get("registration_access_token"), response);
	}

	private MockHttpServletResponse read(String clientId, String token) throws Exception {
		return mvcGet(clientId, token);
	}

	private MockHttpServletResponse mvcGet(String clientId, String token) throws Exception {
		MockHttpServletRequestBuilder request = get("/oauth2/register/" + clientId);
		if (token != null) {
			request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
		}
		return mvc().perform(request).andReturn().getResponse();
	}

	/** A customer grant's access token, as the client's Third Party would hold it. */
	private String customerToken(Registered client) {
		OAuth2AuthorizationService authorizations = context().getBean(OAuth2AuthorizationService.class);
		Instant now = Instant.now();
		String value = "customer-" + UUID.randomUUID();
		authorizations.save(OAuth2Authorization
				.withRegisteredClient(context().getBean(RegisteredClientRepository.class)
						.findByClientId(client.clientId()))
				.principalName("customer")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.authorizedScopes(Set.of(THIRD_PARTY_SCOPE))
				.token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, value, now, now.plusSeconds(3600),
						Set.of(THIRD_PARTY_SCOPE)))
				.build());
		return value;
	}

	private static String text(MockHttpServletResponse response) {
		try {
			return response.getContentAsString(StandardCharsets.UTF_8);
		}
		catch (java.io.UnsupportedEncodingException e) {
			throw new IllegalStateException(e);
		}
	}
}
