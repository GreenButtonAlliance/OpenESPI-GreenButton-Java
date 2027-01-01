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

import com.jayway.jsonpath.JsonPath;
import org.greenbuttonalliance.espi.authserver.backchannel.ApplicationInformationBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.backchannel.ApplicationInformationBackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.config.RegistrationProviders;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.authorization.OAuth2ClientRegistration;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.http.converter.OAuth2ClientRegistrationHttpMessageConverter;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * #251: {@code POST /oauth2/register} end to end with the Data Custodian's back-channel mocked: the response, and one
 * transaction with the DC call. One set of scenarios for H2 ({@code ClientRegistrationH2Test}), MySQL
 * ({@code OAuth2DynamicClientRegistrationIntegrationTest}) and PostgreSQL
 * ({@code ClientRegistrationPostgreSqlIntegrationTest}), whose errors for a refused row lock differ.
 */
interface ClientRegistrationScenarios {

	String THIRD_PARTY_SCOPE =
			"FB=4_5_15_17;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";
	String APPLICATION_INFORMATION_URI = "https://dc.example/DataCustodian/espi/1_1/resource/ApplicationInformation/"
			+ "d8fb2aad-d313-5c8a-852b-3e0b0a30bf90";
	ApplicationInformationBackchannelResponse DC_ANSWER = new ApplicationInformationBackchannelResponse(
			APPLICATION_INFORMATION_URI,
			"https://dc.example/DataCustodian/espi/1_1/resource/Authorization/11111111-1111-5111-8111-111111111111");

	/** The AS, with {@link DataCustodianBackchannelClient} mocked. */
	ApplicationContext context();

	String registrarSecret();

	private MockMvc mvc() {
		return context().getBean(MockMvc.class);
	}

	private JdbcTemplate jdbc() {
		return context().getBean(JdbcTemplate.class);
	}

	private DataCustodianBackchannelClient dataCustodian() {
		return context().getBean(DataCustodianBackchannelClient.class);
	}

	@BeforeEach
	default void theDataCustodianAnswers() {
		doReturn(DC_ANSWER).when(dataCustodian()).registerApplication(any());
	}

	@Test
	@DisplayName("#251: the response has every registered value, both URLs and an active registration access token")
	default void returnsEveryRegisteredValue() throws Exception {
		MockHttpServletResponse response = postRegistration(initialToken(), registration("\u00c9nergie Montr\u00e9al"));

		assertThat(response.getStatus()).isEqualTo(201);
		Map<String, Object> body = body(response);
		String clientId = (String) body.get("client_id");
		String token = (String) body.get("registration_access_token");
		assertThat(body)
				.containsOnlyKeys("client_id", "client_secret", "client_id_issued_at", "client_secret_expires_at",
						"client_name", "redirect_uris", "grant_types", "response_types", "token_endpoint_auth_method",
						"scope", "software_id", "software_version", "thirdPartyNotifyUri", "client_uri", "logo_uri",
						"tos_uri", "policy_uri", "jwks_uri", "contacts", "thirdPartyApplicationDescription",
						"thirdPartyApplicationStatus", "thirdPartyApplicationType", "thirdPartyApplicationUse",
						"thirdPartyPhone", "thirdPartyUserPortalScreenURI", "registration_client_uri", "resourceURI",
						"registration_access_token")
				.containsAllEntriesOf(Map.ofEntries(
						Map.entry("client_secret_expires_at", 0),
						Map.entry("client_name", "\u00c9nergie Montr\u00e9al"),
						Map.entry("redirect_uris", List.of("https://dcr-tp.example/cb")),
						Map.entry("response_types", List.of("code")),
						Map.entry("token_endpoint_auth_method", "client_secret_basic"),
						Map.entry("software_id", "6d1f0c3a-84b2-5e97-a3c1-2f7b9e4d8a60"),
						Map.entry("software_version", "1.0"),
						Map.entry("thirdPartyNotifyUri", "https://dcr-tp.example/notify"),
						Map.entry("client_uri", "https://dcr-tp.example"),
						Map.entry("logo_uri", "https://dcr-tp.example/logo.png"),
						Map.entry("tos_uri", "https://dcr-tp.example/terms"),
						Map.entry("policy_uri", "https://dcr-tp.example/privacy"),
						Map.entry("jwks_uri", "https://dcr-tp.example/jwks"),
						Map.entry("contacts", List.of("support@dcr-tp.example", "security@dcr-tp.example")),
						Map.entry("thirdPartyApplicationDescription", "Compares energy use"),
						Map.entry("thirdPartyApplicationStatus", 2),
						Map.entry("thirdPartyApplicationType", 1),
						Map.entry("thirdPartyApplicationUse", 3),
						Map.entry("thirdPartyPhone", "+1 514 555 0100"),
						Map.entry("thirdPartyUserPortalScreenURI", "https://dcr-tp.example/home"),
						Map.entry("registration_client_uri", "http://localhost:9999/oauth2/register/" + clientId),
						Map.entry("resourceURI", APPLICATION_INFORMATION_URI)))
				.hasEntrySatisfying("grant_types", grants -> assertThat((List<?>) grants).map(Object::toString)
						.containsExactlyInAnyOrder("authorization_code", "refresh_token", "client_credentials"))
				.hasEntrySatisfying("scope", scope -> assertThat(((String) scope).split(" "))
						.containsExactlyInAnyOrder(THIRD_PARTY_SCOPE, "FB=34_35", "FB=36_40"))
				.hasEntrySatisfying("client_id_issued_at", issued -> assertThat(((Number) issued).longValue())
						.isCloseTo(Instant.now().getEpochSecond(), within(60L)));

		Map<String, Object> introspection = introspect(token);
		assertThat(introspection)
				.containsAllEntriesOf(Map.of("active", true, "sub", clientId, "client_id", clientId,
						"scope", "FB=36_40", "resourceURI", APPLICATION_INFORMATION_URI))
				.hasEntrySatisfying("exp", exp -> assertThat(((Number) exp).longValue()
						- ((Number) introspection.get("iat")).longValue()).isEqualTo(Duration.ofHours(6).toSeconds()));
	}

	@Test
	@DisplayName("#251: the Data Custodian gets the registered values, the readable secret and the token")
	default void sendsTheRegistrationToTheDataCustodian() throws Exception {
		Map<String, Object> body = body(postRegistration(initialToken(), registration("To the DC")));

		assertThat(lastRequest())
				.returns(body.get("client_id"), ApplicationInformationBackchannelRequest::clientId)
				.returns(body.get("client_secret"), ApplicationInformationBackchannelRequest::clientSecret)
				.returns(((Number) body.get("client_id_issued_at")).longValue(),
						ApplicationInformationBackchannelRequest::clientIdIssuedAt)
				.returns("To the DC", ApplicationInformationBackchannelRequest::clientName)
				.returns(List.of("https://dcr-tp.example/cb"), ApplicationInformationBackchannelRequest::redirectUris)
				.returns("6d1f0c3a-84b2-5e97-a3c1-2f7b9e4d8a60", ApplicationInformationBackchannelRequest::softwareId)
				.returns("1.0", ApplicationInformationBackchannelRequest::softwareVersion)
				.returns("https://dcr-tp.example/notify", ApplicationInformationBackchannelRequest::thirdPartyNotifyUri)
				.returns("https://dcr-tp.example", ApplicationInformationBackchannelRequest::clientUri)
				.returns("https://dcr-tp.example/logo.png", ApplicationInformationBackchannelRequest::logoUri)
				.returns("https://dcr-tp.example/terms", ApplicationInformationBackchannelRequest::tosUri)
				.returns("https://dcr-tp.example/privacy", ApplicationInformationBackchannelRequest::policyUri)
				.returns(List.of("support@dcr-tp.example", "security@dcr-tp.example"),
						ApplicationInformationBackchannelRequest::contacts)
				.returns("Compares energy use",
						ApplicationInformationBackchannelRequest::thirdPartyApplicationDescription)
				.returns(2, ApplicationInformationBackchannelRequest::thirdPartyApplicationStatus)
				.returns(1, ApplicationInformationBackchannelRequest::thirdPartyApplicationType)
				.returns(3, ApplicationInformationBackchannelRequest::thirdPartyApplicationUse)
				.returns("+1 514 555 0100", ApplicationInformationBackchannelRequest::thirdPartyPhone)
				.returns("https://dcr-tp.example/home",
						ApplicationInformationBackchannelRequest::thirdPartyUserPortalScreenUri)
				.satisfies(request -> assertThat(request.grantTypes())
						.containsExactlyInAnyOrder("authorization_code", "refresh_token", "client_credentials"))
				.satisfies(request -> assertThat(request.scopes())
						.containsExactlyInAnyOrder(THIRD_PARTY_SCOPE, "FB=34_35", "FB=36_40"))
				.satisfies(request -> assertThat(request.registration())
						.returns(body.get("registration_access_token"),
								ApplicationInformationBackchannelRequest.Registration::accessToken)
						.satisfies(registration -> assertThat(UUID.fromString(registration.grantKey())).isNotNull())
						.satisfies(registration -> assertThat(registration.expiresAt())
								.isCloseTo(Instant.now().plus(Duration.ofHours(6)),
										within(Duration.ofMinutes(1)))));
	}

	@Test
	@DisplayName("#251: a failure at the Data Custodian keeps nothing, and the same initial token then registers")
	default void aDataCustodianFailureKeepsNothing() throws Exception {
		String initial = initialToken();
		String name = "Rolled back " + UUID.randomUUID();
		int tokensBefore = registrationTokens();
		for (RuntimeException failure : List.of(
				new DataCustodianBackchannelException("DC back-channel 409 CONFLICT: dc-says-no", false, 409),
				new DataCustodianBackchannelException("DC back-channel transport failure: dc-says-no",
						new IOException("dc-says-no")))) {
			doThrow(failure).when(dataCustodian()).registerApplication(any());

			MockHttpServletResponse refused = postRegistration(initial, registration(name));

			assertThat(refused.getStatus()).isEqualTo(503);
			assertThat(body(refused)).isEqualTo(Map.of("error", "server_error", "error_description",
					"The registration could not be completed. Try again later."));
			assertThat(List.of(clientsNamed(name), metadataNamed(name), registrationTokens()))
					.containsExactly(0, 0, tokensBefore);
			assertThat(introspect(lastRequest().registration().accessToken())).isEqualTo(Map.of("active", false));
		}

		theDataCustodianAnswers();
		assertThat(postRegistration(initial, registration(name)).getStatus()).isEqualTo(201);
		assertThat(List.of(clientsNamed(name), metadataNamed(name), registrationTokens()))
				.containsExactly(1, 1, tokensBefore + 1);
		assertThat(postRegistration(initial, registration(name)).getStatus()).isEqualTo(401);
	}

	@Test
	@DisplayName("#251: while one registration runs, others with the same initial token get 401, and it succeeds")
	default void oneInitialTokenRegistersOneClient() throws Exception {
		String initial = initialToken();
		String name = "Concurrent " + UUID.randomUUID();
		CountDownLatch firstAtTheDc = new CountDownLatch(1);
		CountDownLatch othersAnswered = new CountDownLatch(1);
		doAnswer(call -> {
			firstAtTheDc.countDown();
			assertThat(othersAnswered.await(30, TimeUnit.SECONDS)).isTrue();
			return DC_ANSWER;
		}).when(dataCustodian()).registerApplication(any());

		try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
			Future<MockHttpServletResponse> first = executor.submit(() -> postRegistration(initial, registration(name)));
			MockHttpServletResponse second;
			MockHttpServletResponse third;
			try {
				assertThat(firstAtTheDc.await(30, TimeUnit.SECONDS)).isTrue();
				second = postRegistration(initial, registration(name));
				third = postRegistration(initial, registration(name)); // the refusal did not release the first's claim
			}
			finally {
				othersAnswered.countDown();
			}

			assertThat(List.of(first.get(30, TimeUnit.SECONDS).getStatus(), second.getStatus(), third.getStatus()))
					.containsExactly(201, 401, 401);
			assertThat(body(second)).containsEntry("error", "invalid_token");
		}
		assertThat(clientsNamed(name)).isEqualTo(1);
		assertThat(postRegistration(initial, registration(name)).getStatus()).isEqualTo(401);
	}

	@Test
	@DisplayName("#251: while one AS instance registers with an initial token, another instance refuses it")
	default void oneInitialTokenRegistersOneClientAcrossInstances() throws Exception {
		AuthenticationProvider first = RegistrationProviders.ofAnotherInstance(context());
		AuthenticationProvider second = RegistrationProviders.ofAnotherInstance(context());
		String initial = initialToken();
		String name = "Two instances " + UUID.randomUUID();

		assertThat(overlap(first, second, initial, name, () -> DC_ANSWER)).containsExactly("registered", "invalid_token");

		assertThat(clientsNamed(name)).isEqualTo(1);
		assertThat(outcome(second, initial, name)).as("after the first has committed").isEqualTo("invalid_token");
		assertThat(clientsNamed(name)).isEqualTo(1);
	}

	@Test
	@DisplayName("#251: after a Data Custodian failure at one instance, either instance registers with the initial token")
	default void aFailureAtOneInstanceLeavesTheTokenToEither() throws Exception {
		AuthenticationProvider first = RegistrationProviders.ofAnotherInstance(context());
		AuthenticationProvider second = RegistrationProviders.ofAnotherInstance(context());
		for (AuthenticationProvider next : List.of(first, second)) {
			String initial = initialToken();
			String name = "Failed at one " + UUID.randomUUID();

			assertThat(overlap(first, second, initial, name, () -> {
				throw new DataCustodianBackchannelException("DC back-channel transport failure");
			})).containsExactly("server_error", "invalid_token");
			assertThat(clientsNamed(name)).isZero();

			theDataCustodianAnswers();
			assertThat(outcome(next, initial, name)).isEqualTo("registered");
			assertThat(clientsNamed(name)).isEqualTo(1);
		}
	}

	@Test
	@DisplayName("#251: a jwks_uri too long to store is refused by name")
	default void aLongJwksUriIsRefused() throws Exception {
		MockHttpServletResponse refused = postRegistration(initialToken(), registration("Long JWKS")
				.replace("https://dcr-tp.example/jwks", "https://dcr-tp.example/" + "j".repeat(2000)));

		assertThat(refused.getStatus()).isEqualTo(400);
		assertThat(body(refused)).containsEntry("error", "invalid_client_metadata")
				.containsEntry("error_description", "jwks_uri must be at most 500 characters");
	}

	/** The outcomes of two registrations with one initial token, the second made while the first waits for the DC. */
	private List<String> overlap(AuthenticationProvider first, AuthenticationProvider second, String initial,
			String name, Supplier<ApplicationInformationBackchannelResponse> dcAnswer) throws Exception {
		CountDownLatch firstAtTheDc = new CountDownLatch(1);
		CountDownLatch secondAnswered = new CountDownLatch(1);
		doAnswer(call -> {
			firstAtTheDc.countDown();
			assertThat(secondAnswered.await(30, TimeUnit.SECONDS)).isTrue();
			return dcAnswer.get();
		}).when(dataCustodian()).registerApplication(any());
		try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
			Future<String> firstOutcome = executor.submit(() -> outcome(first, initial, name));
			String secondOutcome;
			try {
				assertThat(firstAtTheDc.await(30, TimeUnit.SECONDS)).isTrue();
				secondOutcome = outcome(second, initial, name);
			}
			finally {
				secondAnswered.countDown();
			}
			return List.of(firstOutcome.get(30, TimeUnit.SECONDS), secondOutcome);
		}
	}

	/** {@code registered}, or the error code, of a registration made straight at a provider. */
	private static String outcome(AuthenticationProvider provider, String initial, String name) throws IOException {
		OAuth2AccessToken token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, initial, null, null);
		BearerTokenAuthentication bearer = new BearerTokenAuthentication(new DefaultOAuth2AuthenticatedPrincipal(
				"espi_registrar", Map.of("sub", "espi_registrar"), List.of()), token, List.of());
		OAuth2ClientRegistration request = new OAuth2ClientRegistrationHttpMessageConverter().read(
				OAuth2ClientRegistration.class,
				new MockHttpInputMessage(registration(name).getBytes(StandardCharsets.UTF_8)));
		try {
			provider.authenticate(new OAuth2ClientRegistrationAuthenticationToken(bearer, request));
			return "registered";
		}
		catch (OAuth2AuthenticationException e) {
			return e.getError().getErrorCode();
		}
	}

	@Test
	@DisplayName("#251: an invalid redirect URI is still 400 invalid_redirect_uri, and reaches no Data Custodian")
	default void anInvalidRedirectUriIsRefused() throws Exception {
		MockHttpServletResponse refused = postRegistration(initialToken(),
				registration("Bad redirect").replace("https://dcr-tp.example/cb", "https://dcr-tp.example/cb#part"));

		assertThat(refused.getStatus()).isEqualTo(400);
		assertThat(body(refused)).containsEntry("error", "invalid_redirect_uri");
		verify(dataCustodian(), never()).registerApplication(any());
	}

	/** A registration request with every member the AS keeps, and one it does not know. */
	static String registration(String clientName) {
		return """
				{
				  "client_name": "%s",
				  "redirect_uris": ["https://dcr-tp.example/cb"],
				  "grant_types": ["authorization_code", "refresh_token", "client_credentials"],
				  "scope": "%s",
				  "software_id": "6d1f0c3a-84b2-5e97-a3c1-2f7b9e4d8a60",
				  "software_version": "1.0",
				  "thirdPartyNotifyUri": "https://dcr-tp.example/notify",
				  "client_uri": "https://dcr-tp.example",
				  "logo_uri": "https://dcr-tp.example/logo.png",
				  "tos_uri": "https://dcr-tp.example/terms",
				  "policy_uri": "https://dcr-tp.example/privacy",
				  "jwks_uri": "https://dcr-tp.example/jwks",
				  "contacts": ["support@dcr-tp.example", "security@dcr-tp.example"],
				  "thirdPartyApplicationDescription": "Compares energy use",
				  "thirdPartyApplicationStatus": 2,
				  "thirdPartyApplicationType": 1,
				  "thirdPartyApplicationUse": 3,
				  "thirdPartyPhone": "+1 514 555 0100",
				  "thirdPartyUserPortalScreenURI": "https://dcr-tp.example/home",
				  "x_test": "ignored"
				}
				""".formatted(clientName, THIRD_PARTY_SCOPE);
	}

	default MockHttpServletResponse postRegistration(String bearer, String json) throws Exception {
		return mvc().perform(post("/oauth2/register")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json)).andReturn().getResponse();
	}

	default String initialToken() throws Exception {
		return (String) body(mvc().perform(post("/oauth2/token")
				.with(httpBasic("espi_registrar", registrarSecret()))
				.param("grant_type", "client_credentials")
				.param("scope", "client.create")).andReturn().getResponse()).get("access_token");
	}

	private Map<String, Object> introspect(String token) throws Exception {
		return body(mvc().perform(post("/oauth2/introspect")
				.with(httpBasic("datacustodian", "datacustodian-secret"))
				.param("token", token)).andReturn().getResponse());
	}

	static Map<String, Object> body(MockHttpServletResponse response) throws Exception {
		return JsonPath.read(response.getContentAsString(StandardCharsets.UTF_8), "$");
	}

	/** The last request the Data Custodian was sent. */
	default ApplicationInformationBackchannelRequest lastRequest() {
		ArgumentCaptor<ApplicationInformationBackchannelRequest> request =
				ArgumentCaptor.forClass(ApplicationInformationBackchannelRequest.class);
		verify(dataCustodian(), atLeastOnce()).registerApplication(request.capture());
		return request.getValue();
	}

	private int clientsNamed(String name) {
		return count("SELECT COUNT(*) FROM oauth2_registered_client WHERE client_name = ?", name);
	}

	private int metadataNamed(String name) {
		return count("SELECT COUNT(*) FROM espi_application_info WHERE client_name = ?", name);
	}

	private int registrationTokens() {
		return count("SELECT COUNT(*) FROM oauth2_authorization WHERE authorized_scopes = ?", "FB=36_40");
	}

	private int count(String sql, String value) {
		return jdbc().queryForObject(sql, Integer.class, value);
	}
}
