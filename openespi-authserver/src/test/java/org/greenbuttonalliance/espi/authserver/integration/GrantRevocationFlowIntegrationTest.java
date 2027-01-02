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
import org.greenbuttonalliance.espi.authserver.AuthorizationServerApplication;
import org.greenbuttonalliance.espi.authserver.backchannel.BackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationSender;
import org.greenbuttonalliance.espi.authserver.service.ClientAdminService;
import org.greenbuttonalliance.espi.authserver.web.delegate.DelegationStateService;
import org.greenbuttonalliance.espi.handoff.SignedHandoff;
import org.greenbuttonalliance.espi.handoff.SignedHandoffCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #429: every AS event that ends a customer grant queues one {@code revoked} for the Data Custodian, and nothing else
 * does (design §2). Driven end to end on the H2 {@code local} profile: real customer grants from the delegated flow
 * (the DC back-channel mocked), then {@code /oauth2/revoke}, the token endpoint and the admin API. The send itself
 * ({@link GrantRevocationSender}) is mocked and the retry job is off, so the outbox rows stay to be read.
 */
@SpringBootTest(classes = AuthorizationServerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("local")
@TestPropertySource(properties = {
		"spring.datasource.url=jdbc:h2:mem:grant-revocation-429;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
		"spring.jpa.show-sql=false",
		"logging.file.name=",
		"logging.level.org.hibernate.SQL=INFO",
		"logging.level.org.hibernate.orm.jdbc.bind=INFO",
		"espi.authserver.grant-revocation.enabled=false",
		"espi.authserver.admin-client.secret=" + GrantRevocationFlowIntegrationTest.ADMIN_SECRET})
@DisplayName("#429: AS events that end a customer grant queue its revocation")
class GrantRevocationFlowIntegrationTest {

	static final String ADMIN_SECRET = "it-espi-admin-secret-429-grant-revocation";
	private static final String REDIRECT_URI = "https://tp.example/cb";
	private static final String SCOPE = "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";
	private static final String CLIENT_CREDENTIALS_SCOPE = "ThirdParty_Admin_Access";
	private static final String CUSTOMER_ID = "89b48a80-4453-5af4-beec-f80e151886f9";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private RegisteredClientRepository registeredClientRepository;

	@Autowired
	private DelegationStateService delegationStateService;

	@Autowired
	private SignedHandoffCodec codec;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private OAuth2AuthorizationService authorizationService;

	@Autowired
	private ClientAdminService clientAdminService;

	@MockitoBean
	private DataCustodianBackchannelClient backchannelClient;

	@MockitoBean
	private GrantRevocationSender sender;

	/** The tokens of one customer grant, and its correlation id. */
	private record Grant(String correlationId, String code, String accessToken, String refreshToken) {
	}

	private String clientId;
	private String clientSecret;

	@BeforeEach
	void registerClient() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		clientId = "tp-429-" + suffix;
		clientSecret = "secret-429-" + suffix;
		register(clientId, clientSecret, true);
		UUID authorizationId = UUID.randomUUID();
		UUID subscriptionId = UUID.randomUUID();
		when(backchannelClient.provision(any())).thenReturn(new BackchannelResponse(authorizationId, subscriptionId,
				null, "https://dc.example/Batch/Subscription/" + subscriptionId,
				"https://dc.example/Authorization/" + authorizationId, null));
	}

	@Test
	@DisplayName("/oauth2/revoke of the refresh token queues refresh_token_revoked; revoking it again succeeds and"
			+ " queues nothing more")
	void refreshTokenRevocationQueuesOneRow() throws Exception {
		Grant grant = grant();

		revoke(grant.refreshToken(), "refresh_token");
		revoke(grant.refreshToken(), "refresh_token");

		assertThat(rows(grant)).containsExactly(Map.of("correlation_id", grant.correlationId(),
				"reason", "refresh_token_revoked"));
	}

	@Test
	@DisplayName("/oauth2/revoke of the access token only queues nothing: the refresh token still works")
	void accessTokenRevocationQueuesNothing() throws Exception {
		Grant grant = grant();

		revoke(grant.accessToken(), "access_token");

		assertThat(rows(grant)).isEmpty();
		refresh(grant.refreshToken(), clientId, clientSecret);
	}

	@Test
	@DisplayName("a refresh, keeping the refresh token or rotating it, queues nothing")
	void refreshQueuesNothing() throws Exception {
		Grant kept = grant();
		refresh(kept.refreshToken(), clientId, clientSecret);

		String suffix = UUID.randomUUID().toString().substring(0, 8);
		clientId = "tp-429-rotating-" + suffix;
		clientSecret = "secret-429-rotating-" + suffix;
		register(clientId, clientSecret, false);
		Grant rotated = grant();
		String newRefreshToken = refresh(rotated.refreshToken(), clientId, clientSecret);

		assertThat(newRefreshToken).isNotEqualTo(rotated.refreshToken());
		assertThat(rows(kept, rotated)).isEmpty();
	}

	@Test
	@DisplayName("an authorization-code replay invalidates the tokens issued from it and queues refresh_token_revoked")
	void codeReplayQueuesTheRevocation() throws Exception {
		Grant grant = grant();

		mockMvc.perform(post("/oauth2/token")
						.with(httpBasic(clientId, clientSecret))
						.param("grant_type", "authorization_code")
						.param("code", grant.code())
						.param("redirect_uri", REDIRECT_URI))
				.andExpect(status().isBadRequest());

		assertThat(rows(grant)).containsExactly(Map.of("correlation_id", grant.correlationId(),
				"reason", "refresh_token_revoked"));
	}

	@Test
	@DisplayName("an admin revoke of one token queues admin_token_revoked")
	void adminTokenRevokeQueuesTheRevocation() throws Exception {
		Grant grant = grant();

		mockMvc.perform(post("/admin/oauth2/tokens/revoke")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken())
						.contentType(MediaType.APPLICATION_FORM_URLENCODED)
						.content("token=" + grant.accessToken()))
				.andExpect(status().isOk());

		assertThat(rows(grant)).containsExactly(Map.of("correlation_id", grant.correlationId(),
				"reason", "admin_token_revoked"));
	}

	@Test
	@DisplayName("revoke-all (#349) queues client_tokens_revoked for each customer grant, none for a client token")
	void revokeAllQueuesEachCustomerGrant() throws Exception {
		Grant first = grant();
		Grant second = grant();
		int before = countRows();
		clientCredentialsToken();

		mockMvc.perform(delete("/admin/oauth2/clients/" + clientId + "/tokens")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken()))
				.andExpect(status().isOk());

		assertThat(rows(first, second)).containsExactlyInAnyOrder(
				Map.of("correlation_id", first.correlationId(), "reason", "client_tokens_revoked"),
				Map.of("correlation_id", second.correlationId(), "reason", "client_tokens_revoked"));
		assertThat(countRows()).isEqualTo(before + 2);
	}

	@Test
	@DisplayName("revoke-all of a grant whose revocation is still pending succeeds and keeps the one row and its reason")
	void revokeAllAfterARefreshTokenRevocationKeepsOneRow() throws Exception {
		Grant grant = grant();
		revoke(grant.refreshToken(), "refresh_token");

		mockMvc.perform(delete("/admin/oauth2/clients/" + clientId + "/tokens")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken()))
				.andExpect(status().isOk());

		assertThat(rows(grant)).containsExactly(Map.of("correlation_id", grant.correlationId(),
				"reason", "refresh_token_revoked"));
	}

	@Test
	@DisplayName("a client delete queues client_deleted for each customer grant, none for a client token")
	void clientDeleteQueuesEachCustomerGrant() throws Exception {
		Grant first = grant();
		Grant second = grant();
		int before = countRows();
		clientCredentialsToken();

		mockMvc.perform(delete("/admin/oauth2/clients/" + clientId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken()))
				.andExpect(status().is2xxSuccessful());

		assertThat(rows(first, second)).containsExactlyInAnyOrder(
				Map.of("correlation_id", first.correlationId(), "reason", "client_deleted"),
				Map.of("correlation_id", second.correlationId(), "reason", "client_deleted"));
		assertThat(countRows()).isEqualTo(before + 2);
	}

	@Test
	@DisplayName("a code exchange the DC does not activate is refused with server_error, its authorization removed and"
			+ " exchange_refused queued")
	void refusedExchangeQueuesExchangeRefused() throws Exception {
		doThrow(new DataCustodianBackchannelException("DC back-channel 500: dc-private-detail", false, 500))
				.when(backchannelClient).tokenIssued(any());
		String correlationId = "corr-429-" + UUID.randomUUID();
		String code = authorizationCode(correlationId);

		String body = mockMvc.perform(post("/oauth2/token")
						.with(httpBasic(clientId, clientSecret))
						.param("grant_type", "authorization_code")
						.param("code", code)
						.param("redirect_uri", REDIRECT_URI))
				.andExpect(status().isBadRequest())
				.andReturn().getResponse().getContentAsString();

		assertThat(body).doesNotContain("access_token", "dc-private-detail");
		assertThat(JsonPath.<String>read(body, "$.error")).isEqualTo("server_error");
		assertThat(JsonPath.<String>read(body, "$.error_description"))
				.isEqualTo("The Data Custodian could not activate the grant");
		verify(backchannelClient, times(1)).tokenIssued(any());
		assertThat(authorizationService.findByToken(code, new OAuth2TokenType(OAuth2ParameterNames.CODE))).isNull();
		assertThat(rows(new Grant(correlationId, code, null, null))).containsExactly(
				Map.of("correlation_id", correlationId, "reason", "exchange_refused"));
	}

	@Test
	@DisplayName("a refresh the DC refuses with its 404 is invalid_grant, removes the authorization and queues"
			+ " refresh_refused; the same refresh token again is invalid_grant without a DC call")
	void refreshRefusedByTheDcRemovesTheAuthorization() throws Exception {
		Grant grant = grant();
		doThrow(new DataCustodianBackchannelException("DC back-channel 404 NOT_FOUND: dc-private-detail", true, 404))
				.when(backchannelClient).tokenRefreshed(any());

		for (int i = 0; i < 2; i++) {
			mockMvc.perform(post("/oauth2/token")
							.with(httpBasic(clientId, clientSecret))
							.param("grant_type", "refresh_token")
							.param("refresh_token", grant.refreshToken()))
					.andExpect(status().isBadRequest())
					.andExpect(jsonPath("$.error").value("invalid_grant"))
					.andExpect(jsonPath("$.access_token").doesNotExist());
		}

		verify(backchannelClient, times(1)).tokenRefreshed(any());
		assertThat(authorizationService.findByToken(grant.refreshToken(), OAuth2TokenType.REFRESH_TOKEN)).isNull();
		assertThat(rows(grant)).containsExactly(Map.of("correlation_id", grant.correlationId(),
				"reason", "refresh_refused"));
	}

	@Test
	@DisplayName("a refresh the DC fails with a 500 is server_error and keeps the authorization; nothing is queued")
	void refreshFailedAtTheDcKeepsTheAuthorization() throws Exception {
		Grant grant = grant();
		doThrow(new DataCustodianBackchannelException("DC back-channel 500: dc-private-detail", false, 500))
				.when(backchannelClient).tokenRefreshed(any());

		String body = mockMvc.perform(post("/oauth2/token")
						.with(httpBasic(clientId, clientSecret))
						.param("grant_type", "refresh_token")
						.param("refresh_token", grant.refreshToken()))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error").value("server_error"))
				.andExpect(jsonPath("$.error_description")
						.value("The Data Custodian could not record the refreshed access token"))
				.andExpect(jsonPath("$.access_token").doesNotExist())
				.andReturn().getResponse().getContentAsString();

		assertThat(body).doesNotContain("dc-private-detail");
		verify(backchannelClient, times(1)).tokenRefreshed(any());
		assertThat(authorizationService.findByToken(grant.refreshToken(), OAuth2TokenType.REFRESH_TOKEN)).isNotNull();
		assertThat(rows(grant)).isEmpty();
	}

	@Test
	@DisplayName("PR #435 round 2: an admin revoke-all while the code exchange is provisioning at the DC refuses the"
			+ " exchange with invalid_grant, never re-inserts the authorization, queues exchange_refused and never"
			+ " sends token-issued")
	void adminRevocationDuringTheExchangeRefusesIt() throws Exception {
		String correlationId = "corr-429-" + UUID.randomUUID();
		String code = authorizationCode(correlationId);
		UUID dcAuthorizationId = UUID.randomUUID();
		UUID subscriptionId = UUID.randomUUID();
		BackchannelResponse provisioned = new BackchannelResponse(dcAuthorizationId, subscriptionId, null,
				"https://dc.example/Batch/Subscription/" + subscriptionId,
				"https://dc.example/Authorization/" + dcAuthorizationId, null);
		when(backchannelClient.provision(any())).thenAnswer(call -> {
			// The admin's revoke-all, its own request on another thread, while the DC is still provisioning
			ExecutorService admin = Executors.newSingleThreadExecutor();
			try {
				assertThat(admin.submit(() -> clientAdminService.revokeTokens(clientId)).get(30, TimeUnit.SECONDS))
						.hasValue(1);
			}
			finally {
				admin.shutdown();
			}
			// Its revocation reached the DC before the DC saved the grant: the DC's own 404 ended the row
			assertThat(rows(new Grant(correlationId, code, null, null))).containsExactly(
					Map.of("correlation_id", correlationId, "reason", "client_tokens_revoked"));
			jdbcTemplate.update("DELETE FROM dc_grant_revocation WHERE correlation_id = ?", correlationId);
			return provisioned; // the DC has now saved the grant, PENDING
		});

		String body = mockMvc.perform(post("/oauth2/token")
						.with(httpBasic(clientId, clientSecret))
						.param("grant_type", "authorization_code")
						.param("code", code)
						.param("redirect_uri", REDIRECT_URI))
				.andExpect(status().isBadRequest())
				.andReturn().getResponse().getContentAsString();

		assertThat(body).doesNotContain("access_token");
		assertThat(List.<String>of(JsonPath.read(body, "$.error"), JsonPath.read(body, "$.error_description")))
				.containsExactly("invalid_grant", "The authorization was revoked");
		verify(backchannelClient, times(1)).provision(any());
		verify(backchannelClient, never()).tokenIssued(any());
		assertThat(authorizationService.findByToken(code, new OAuth2TokenType(OAuth2ParameterNames.CODE))).isNull();
		assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM oauth2_authorization WHERE registered_client_id ="
				+ " (SELECT id FROM oauth2_registered_client WHERE client_id = ?)", Integer.class, clientId)).isZero();
		assertThat(rows(new Grant(correlationId, code, null, null))).containsExactly(
				Map.of("correlation_id", correlationId, "reason", "exchange_refused"));
	}

	@Test
	@DisplayName("#439: an unexpected failure while provisioning a code exchange is a server_error body, not a bare 500")
	void unexpectedProvisioningFailureIsServerError() throws Exception {
		when(backchannelClient.provision(any())).thenThrow(new IllegalStateException("private-detail"));

		String body = redeem(authorizationCode("corr-439-" + UUID.randomUUID()));

		assertThat(body).doesNotContain("private-detail");
		assertThat(List.<String>of(JsonPath.read(body, "$.error"), JsonPath.read(body, "$.error_description")))
				.containsExactly("server_error", "Subscription provisioning failed at the Data Custodian");
	}

	@Test
	@DisplayName("#440: a code another server redeemed while this one was provisioning is refused with invalid_grant;"
			+ " the other server's tokens end and exchange_refused is queued")
	void codeRedeemedOnAnotherServerMeanwhileIsRefused() throws Exception {
		String correlationId = "corr-440-" + UUID.randomUUID();
		String code = authorizationCode(correlationId);
		BackchannelResponse provisioned = provisioned();
		when(backchannelClient.provision(any())).thenAnswer(call -> {
			// The other server's exchange: it loaded the same unused code, and saves its tokens first. Only the
			// database is shared, so Spring's in-memory claim of the code on this server does not see it.
			OAuth2Authorization stored = authorizationService.findByToken(code, CODE);
			Instant now = Instant.now();
			authorizationService.save(OAuth2Authorization.from(stored)
					.token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "other-access-" + correlationId,
							now, now.plusSeconds(3600)))
					.token(new OAuth2RefreshToken("other-refresh-" + correlationId, now, now.plusSeconds(86_400)))
					.invalidate(stored.getToken(OAuth2AuthorizationCode.class).getToken())
					.build());
			return provisioned;
		});

		String body = redeem(code);

		assertThat(List.<String>of(JsonPath.read(body, "$.error"), JsonPath.read(body, "$.error_description")))
				.containsExactly("invalid_grant", "The authorization was revoked");
		verify(backchannelClient, never()).tokenIssued(any());
		assertThat(authorizationService.findByToken("other-access-" + correlationId, OAuth2TokenType.ACCESS_TOKEN)).isNull();
		assertThat(authorizationService.findByToken("other-refresh-" + correlationId, OAuth2TokenType.REFRESH_TOKEN)).isNull();
		assertThat(authorizationService.findByToken(code, CODE)).isNull();
		assertThat(rows(new Grant(correlationId, code, null, null))).containsExactly(
				Map.of("correlation_id", correlationId, "reason", "exchange_refused"));
	}

	@Test
	@DisplayName("PR #473: a refresh token revoked while its refresh is at the DC stays revoked: the refresh is"
			+ " invalid_grant and one refresh_token_revoked is queued")
	void refreshTokenRevokedDuringItsRefreshStaysRevoked() throws Exception {
		Grant grant = grant();
		doAnswer(call -> {
			ExecutorService customer = Executors.newSingleThreadExecutor();
			try {
				customer.submit(() -> {
					revoke(grant.refreshToken(), "refresh_token");
					return null;
				}).get(30, TimeUnit.SECONDS);
			}
			finally {
				customer.shutdown();
			}
			return null;
		}).when(backchannelClient).tokenRefreshed(any());

		String body = refusedRefresh(grant.refreshToken());

		assertThat(List.<String>of(JsonPath.read(body, "$.error"), JsonPath.read(body, "$.error_description")))
				.containsExactly("invalid_grant", "The refresh token is no longer valid");
		assertThat(authorizationService.findByToken(grant.refreshToken(), OAuth2TokenType.REFRESH_TOKEN))
				.satisfies(stored -> assertThat(stored.getRefreshToken().isInvalidated()).isTrue())
				.satisfies(stored -> assertThat(stored.getAccessToken().isInvalidated()).isTrue());
		assertThat(rows(grant)).containsExactly(Map.of("correlation_id", grant.correlationId(),
				"reason", "refresh_token_revoked"));
	}

	@Test
	@DisplayName("PR #473: a rotating refresh token another server used meanwhile is invalid_grant here; the other"
			+ " server's tokens stay and nothing is queued")
	void rotatingRefreshTokenUsedOnAnotherServerMeanwhileIsRefused() throws Exception {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		clientId = "tp-473-rotating-" + suffix;
		clientSecret = "secret-473-rotating-" + suffix;
		register(clientId, clientSecret, false);
		Grant grant = grant();
		String othersRefreshToken = "other-refresh-" + grant.correlationId();
		doAnswer(call -> {
			// The other server's refresh of the same token, saved first; only the database is shared
			OAuth2Authorization stored = authorizationService.findByToken(grant.refreshToken(),
					OAuth2TokenType.REFRESH_TOKEN);
			Instant now = Instant.now();
			authorizationService.save(OAuth2Authorization.from(stored)
					.token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "other-access-"
							+ grant.correlationId(), now, now.plusSeconds(3600)))
					.token(new OAuth2RefreshToken(othersRefreshToken, now, now.plusSeconds(86_400)))
					.build());
			return null;
		}).when(backchannelClient).tokenRefreshed(any());

		assertThat(JsonPath.<String>read(refusedRefresh(grant.refreshToken()), "$.error")).isEqualTo("invalid_grant");

		assertThat(authorizationService.findByToken(othersRefreshToken, OAuth2TokenType.REFRESH_TOKEN))
				.satisfies(stored -> assertThat(stored.getRefreshToken().isInvalidated()).isFalse())
				.satisfies(stored -> assertThat(stored.getAccessToken().isInvalidated()).isFalse());
		assertThat(rows(grant)).isEmpty();
	}

	@Test
	@DisplayName("#440: two requests for one code at once on one server: neither gets a token (Spring Security's own"
			+ " single-use claim, 7.0.9), and the grant ends at the DC")
	void codeRedeemedTwiceOnOneServerIsRefused() throws Exception {
		String correlationId = "corr-440-" + UUID.randomUUID();
		String code = authorizationCode(correlationId);
		BackchannelResponse provisioned = provisioned();
		when(backchannelClient.provision(any())).thenAnswer(call -> {
			ExecutorService second = Executors.newSingleThreadExecutor();
			try {
				String body = second.submit(() -> redeem(code)).get(30, TimeUnit.SECONDS);
				assertThat(JsonPath.<String>read(body, "$.error")).isEqualTo("invalid_grant");
			}
			finally {
				second.shutdown();
			}
			return provisioned;
		});

		assertThat(JsonPath.<String>read(redeem(code), "$.error")).isEqualTo("invalid_grant");

		verify(backchannelClient, times(1)).provision(any());
		verify(backchannelClient, never()).tokenIssued(any());
		assertThat(rows(new Grant(correlationId, code, null, null))).containsExactly(
				Map.of("correlation_id", correlationId, "reason", "refresh_token_revoked"));
	}

	// --- helpers ---------------------------------------------------------------------------------------------

	private static final OAuth2TokenType CODE = new OAuth2TokenType(OAuth2ParameterNames.CODE);

	private static BackchannelResponse provisioned() {
		UUID dcAuthorizationId = UUID.randomUUID();
		UUID subscriptionId = UUID.randomUUID();
		return new BackchannelResponse(dcAuthorizationId, subscriptionId, null,
				"https://dc.example/Batch/Subscription/" + subscriptionId,
				"https://dc.example/Authorization/" + dcAuthorizationId, null);
	}

	/** A code exchange that is refused with 400 and no token; its body. */
	private String redeem(String code) throws Exception {
		String body = mockMvc.perform(post("/oauth2/token")
						.with(httpBasic(clientId, clientSecret))
						.param("grant_type", "authorization_code")
						.param("code", code)
						.param("redirect_uri", REDIRECT_URI))
				.andExpect(status().isBadRequest())
				.andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain("access_token");
		return body;
	}

	private void register(String id, String secret, boolean reuseRefreshTokens) {
		registeredClientRepository.save(RegisteredClient.withId(UUID.randomUUID().toString())
				.clientId(id)
				.clientName("#429 Test ThirdParty")
				.clientSecret("{noop}" + secret)
				.clientIdIssuedAt(Instant.now())
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.redirectUri(REDIRECT_URI)
				.scope(SCOPE)
				.scope(CLIENT_CREDENTIALS_SCOPE)
				.clientSettings(ClientSettings.builder()
						.requireAuthorizationConsent(true)
						.requireProofKey(false)
						.build())
				.tokenSettings(TokenSettings.builder()
						.accessTokenFormat(OAuth2TokenFormat.REFERENCE)
						.accessTokenTimeToLive(Duration.ofMinutes(360))
						.reuseRefreshTokens(reuseRefreshTokens)
						.build())
				.build());
	}

	/** A customer grant for the current client: the DC return handoff, the code, then the code exchange. */
	private Grant grant() throws Exception {
		String correlationId = "corr-429-" + UUID.randomUUID();
		String code = authorizationCode(correlationId);
		String body = mockMvc.perform(post("/oauth2/token")
						.with(httpBasic(clientId, clientSecret))
						.param("grant_type", "authorization_code")
						.param("code", code)
						.param("redirect_uri", REDIRECT_URI))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		return new Grant(correlationId, code, JsonPath.read(body, "$.access_token"),
				JsonPath.read(body, "$.refresh_token"));
	}

	/** The authorization code of a customer grant for the current client: the DC return handoff, then the replay. */
	private String authorizationCode(String correlationId) throws Exception {
		delegationStateService.save(correlationId, clientId, REDIRECT_URI, "tp-state-" + correlationId, SCOPE);
		Instant now = Instant.now();
		String handoff = codec.encode(SignedHandoff.Return.of(correlationId, now, now.plusSeconds(300),
				UUID.randomUUID().toString().replace("-", ""), CUSTOMER_ID, List.of(UUID.randomUUID()),
				SignedHandoff.Return.CONSENT_ALLOW, SCOPE, "P1Y"));
		MvcResult continueResult = mockMvc.perform(get("/oauth2/authorize/continue").param("handoff", handoff))
				.andExpect(status().is3xxRedirection())
				.andReturn();
		MockHttpSession session = (MockHttpSession) continueResult.getRequest().getSession(false);
		String location = mockMvc.perform(get(URI.create(continueResult.getResponse().getHeader("Location")))
						.session(session))
				.andExpect(status().is3xxRedirection())
				.andReturn().getResponse().getHeader("Location");
		return UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
	}

	private void revoke(String token, String hint) throws Exception {
		mockMvc.perform(post("/oauth2/revoke")
						.with(httpBasic(clientId, clientSecret))
						.param("token", token)
						.param("token_type_hint", hint))
				.andExpect(status().isOk());
	}

	/** A refresh that is refused with 400 and no token; its body. */
	private String refusedRefresh(String refreshToken) throws Exception {
		String body = mockMvc.perform(post("/oauth2/token")
						.with(httpBasic(clientId, clientSecret))
						.param("grant_type", "refresh_token")
						.param("refresh_token", refreshToken))
				.andExpect(status().isBadRequest())
				.andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain("access_token");
		return body;
	}

	/** Refreshes and returns the refresh token the response carries. */
	private String refresh(String refreshToken, String id, String secret) throws Exception {
		String body = mockMvc.perform(post("/oauth2/token")
						.with(httpBasic(id, secret))
						.param("grant_type", "refresh_token")
						.param("refresh_token", refreshToken))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.refresh_token");
	}

	private void clientCredentialsToken() throws Exception {
		mockMvc.perform(post("/oauth2/token")
						.with(httpBasic(clientId, clientSecret))
						.param("grant_type", "client_credentials")
						.param("scope", CLIENT_CREDENTIALS_SCOPE))
				.andExpect(status().isOk());
	}

	private String adminToken() throws Exception {
		String body = mockMvc.perform(post("/oauth2/token")
						.with(httpBasic("espi_admin", ADMIN_SECRET))
						.param("grant_type", "client_credentials")
						.param("scope", "authserver.admin"))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		return JsonPath.read(body, "$.access_token");
	}

	private List<Map<String, Object>> rows(Grant... grants) {
		return List.of(grants).stream()
				.flatMap(grant -> jdbcTemplate.queryForList(
						"SELECT correlation_id, reason FROM dc_grant_revocation WHERE correlation_id = ?",
						grant.correlationId()).stream())
				// queryForList's rows are case-insensitive maps; copied into plain ones to compare
				.map(row -> Map.<String, Object>of("correlation_id", row.get("correlation_id"),
						"reason", row.get("reason")))
				.toList();
	}

	private int countRows() {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM dc_grant_revocation", Integer.class);
	}
}
