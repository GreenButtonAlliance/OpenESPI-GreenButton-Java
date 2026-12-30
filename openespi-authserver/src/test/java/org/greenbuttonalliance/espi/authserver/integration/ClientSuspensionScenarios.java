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

package org.greenbuttonalliance.espi.authserver.integration;

import org.greenbuttonalliance.espi.authserver.backchannel.ClientAuthorizationBackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.greenbuttonalliance.espi.authserver.integration.AdminMfaTestSupport.adminWithBothFactors;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #345: a client suspended, revoked or locked through client management gets no token, no authorization and no
 * active introspection, and works again once reactivated or once its lock ends. Run against MySQL
 * ({@link ClientSuspensionMySqlIntegrationTest}) and PostgreSQL ({@link ClientSuspensionPostgreSqlIntegrationTest}),
 * whose {@code client_status} columns differ (an ENUM, a named enum type). The status is changed through
 * {@code PUT /admin/oauth2/clients/{clientId}/status}, as an administrator would. A timed suspension through that
 * endpoint is stored as an active client with a lock; a lock with no suspension asked for (as a future failure
 * lockout would set, #353) is written directly.
 */
interface ClientSuspensionScenarios {

	String REDIRECT_URI = "https://tp.example/cb";
	String CUSTOMER_SCOPE = "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";

	MockMvc mockMvc();

	JdbcTemplate jdbcTemplate();

	/** A mock: every {@code FB=34_35} client access token calls the DC back-channel (#202). */
	DataCustodianBackchannelClient backchannelClient();

	@BeforeEach
	default void stubClientAuthorizationBackchannel() {
		UUID authorizationId = UUID.fromString("11111111-1111-5111-8111-111111111111");
		when(backchannelClient().provisionClient(any())).thenReturn(new ClientAuthorizationBackchannelResponse(
				authorizationId,
				"https://dc.example/DataCustodian/espi/1_1/resource/Authorization/" + authorizationId,
				"https://dc.example/DataCustodian/espi/1_1/resource/Batch/Bulk/22222222-2222-5222-8222-222222222222",
				null));
	}

	RegisteredClientRepository registeredClientRepository();

	/** Each client's own secret: Spring refuses two clients with the same one. */
	private static String secret(String clientId) {
		return clientId + "-secret";
	}

	/** A Third Party client: a client access token ({@code FB=34_35}) and customer authorization. */
	private String registerClient(String prefix) {
		String clientId = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
		registeredClientRepository().save(RegisteredClient.withId(UUID.randomUUID().toString())
				.clientId(clientId)
				.clientName(clientId)
				.clientSecret("{noop}" + secret(clientId))
				.clientIdIssuedAt(Instant.now())
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
				.redirectUri(REDIRECT_URI)
				.scope("FB=34_35")
				.scope(CUSTOMER_SCOPE)
				.clientSettings(ClientSettings.builder().requireAuthorizationConsent(true).requireProofKey(false).build())
				.tokenSettings(TokenSettings.builder().accessTokenFormat(OAuth2TokenFormat.REFERENCE).build())
				.build());
		return clientId;
	}

	private ResultActions requestToken(String clientId) throws Exception {
		return mockMvc().perform(post("/oauth2/token").with(httpBasic(clientId, secret(clientId)))
				.param("grant_type", "client_credentials").param("scope", "FB=34_35"));
	}

	private String token(String clientId) throws Exception {
		String body = requestToken(clientId).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return new tools.jackson.databind.ObjectMapper().readTree(body).get("access_token").asString();
	}

	private ResultActions introspect(String introspector, String token) throws Exception {
		return mockMvc().perform(post("/oauth2/introspect").with(httpBasic(introspector, secret(introspector)))
				.param("token", token));
	}

	private void setStatus(String clientId, String status) throws Exception {
		mockMvc().perform(put("/admin/oauth2/clients/" + clientId + "/status").with(csrf())
						.with(adminWithBothFactors("suspension-admin", "ROLE_ADMIN"))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"" + status + "\",\"reason\":\"#345 test\"}"))
				.andExpect(status().isOk());
	}

	private ResultActions authorize(String clientId) throws Exception {
		return mockMvc().perform(get("/oauth2/authorize")
				.queryParam("response_type", "code")
				.queryParam("client_id", clientId)
				.queryParam("redirect_uri", REDIRECT_URI)
				.queryParam("scope", CUSTOMER_SCOPE)
				.queryParam("state", "tp-state"));
	}

	@Test
	@DisplayName("a suspended client gets no token; reactivated, it gets one again")
	default void suspendedClientGetsNoToken() throws Exception {
		String clientId = registerClient("suspend-token");
		requestToken(clientId).andExpect(status().isOk());

		setStatus(clientId, "suspended");
		requestToken(clientId).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error").value("invalid_client"))
				.andExpect(jsonPath("$.error_description").doesNotExist());

		setStatus(clientId, "active");
		requestToken(clientId).andExpect(status().isOk());
	}

	@Test
	@DisplayName("a revoked client gets no token")
	default void revokedClientGetsNoToken() throws Exception {
		String clientId = registerClient("revoke-token");

		setStatus(clientId, "revoked");

		requestToken(clientId).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error").value("invalid_client"));
	}

	@Test
	@DisplayName("a locked client gets no token until the lock ends, on its own")
	default void lockedClientGetsNoTokenUntilTheLockEnds() throws Exception {
		String clientId = registerClient("lock-token");
		String lock = "UPDATE oauth2_registered_client SET locked_until = ? WHERE client_id = ?";

		jdbcTemplate().update(lock, Timestamp.from(Instant.now().plus(Duration.ofHours(1))), clientId);
		requestToken(clientId).andExpect(status().isUnauthorized());

		jdbcTemplate().update(lock, Timestamp.from(Instant.now().minus(Duration.ofMinutes(1))), clientId);
		requestToken(clientId).andExpect(status().isOk());
	}

	@Test
	@DisplayName("a client suspended with lock_duration_minutes gets no token until the lock ends, then gets one")
	default void timedSuspensionEndsWithItsLock() throws Exception {
		String clientId = registerClient("timed-suspension");
		mockMvc().perform(put("/admin/oauth2/clients/" + clientId + "/status").with(csrf())
						.with(adminWithBothFactors("suspension-admin", "ROLE_ADMIN"))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"suspended\",\"lock_duration_minutes\":30}"))
				.andExpect(status().isOk());
		// #345 review: stored as active with a lock, in whole seconds, since a lock never ends a stored suspension
		record StoredRow(String status, Timestamp lockedUntil) {
		}
		StoredRow stored = jdbcTemplate().queryForObject(
				"SELECT client_status, locked_until FROM oauth2_registered_client WHERE client_id = ?",
				(rs, rowNum) -> new StoredRow(rs.getString("client_status"), rs.getTimestamp("locked_until")),
				clientId);
		assertThat(stored).returns("active", StoredRow::status)
				.extracting(StoredRow::lockedUntil).isNotNull()
				.satisfies(lock -> assertThat(lock.toInstant())
						.isBetween(Instant.now().plus(Duration.ofMinutes(29)), Instant.now().plus(Duration.ofMinutes(31)))
						.matches(instant -> instant.getNano() == 0, "in whole seconds"));
		requestToken(clientId).andExpect(status().isUnauthorized());
		assertStatusReported(clientId, "suspended", true);

		// The 30 minutes pass: the lock is moved into the past rather than waited for.
		jdbcTemplate().update("UPDATE oauth2_registered_client SET locked_until = ? WHERE client_id = ?",
				Timestamp.from(Instant.now().minus(Duration.ofMinutes(1))), clientId);
		requestToken(clientId).andExpect(status().isOk());
		// #345 review: the lock that has passed decides nothing, so it is no longer reported
		assertStatusReported(clientId, "active", false);
	}

	@Test
	@DisplayName("#345 review: a lock written onto a suspension without lock_duration_minutes does not end it")
	default void lockNeverEndsAnOpenEndedSuspension() throws Exception {
		String clientId = registerClient("open-ended-suspension");
		mockMvc().perform(put("/admin/oauth2/clients/" + clientId + "/status").with(csrf())
						.with(adminWithBothFactors("suspension-admin", "ROLE_ADMIN"))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"status\":\"suspended\"}"))
				.andExpect(status().isOk());
		// a lock from elsewhere (the database, or a future failure lockout, #353) that has already passed
		jdbcTemplate().update("UPDATE oauth2_registered_client SET locked_until = ? WHERE client_id = ?",
				Timestamp.from(Instant.now().minus(Duration.ofMinutes(1))), clientId);

		requestToken(clientId).andExpect(status().isUnauthorized());
		// the lock decides nothing, so it is not reported: nothing says the suspension ends
		assertStatusReported(clientId, "suspended", false);
	}

	/**
	 * Client details and the list's {@code status} filter report {@code status} for the client, with
	 * {@code locked_until} exactly when {@code lockReported}, and the other filter values leave it out.
	 */
	private void assertStatusReported(String clientId, String status, boolean lockReported) throws Exception {
		mockMvc().perform(get("/admin/oauth2/clients/" + clientId)
						.with(adminWithBothFactors("suspension-admin", "ROLE_ADMIN")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value(status))
				.andExpect(lockReported ? jsonPath("$.locked_until").isNotEmpty() : jsonPath("$.locked_until").doesNotExist());
		for (String filter : new String[] {"active", "suspended", "revoked"}) {
			mockMvc().perform(get("/admin/oauth2/clients").queryParam("status", filter).queryParam("search", clientId)
							.with(adminWithBothFactors("suspension-admin", "ROLE_ADMIN")))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.total_elements").value(filter.equals(status) ? 1 : 0))
					.andExpect(jsonPath("$.clients.length()").value(filter.equals(status) ? 1 : 0));
		}
	}

	@Test
	@DisplayName("a suspended client's existing token introspects inactive, and active again once it is reactivated")
	default void suspendedClientsTokenIntrospectsInactive() throws Exception {
		String clientId = registerClient("suspend-introspect");
		String introspector = registerClient("introspector");
		String token = token(clientId);
		introspect(introspector, token).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));

		setStatus(clientId, "suspended");
		introspect(introspector, token).andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(false))
				.andExpect(jsonPath("$.client_id").doesNotExist())
				.andExpect(jsonPath("$.scope").doesNotExist());

		setStatus(clientId, "active");
		introspect(introspector, token).andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
	}

	@Test
	@DisplayName("a suspended client cannot introspect, even its own token")
	default void suspendedClientCannotIntrospect() throws Exception {
		String clientId = registerClient("suspend-introspector");
		String token = token(clientId);

		setStatus(clientId, "suspended");

		introspect(clientId, token).andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.error").value("invalid_client"));
	}

	@Test
	@DisplayName("a suspended client's authorization request is a 400, not redirected to it nor sent to the DC")
	default void suspendedClientsAuthorizationRequestIsRefused() throws Exception {
		String clientId = registerClient("suspend-authorize");
		String delegated = authorize(clientId).andExpect(status().is3xxRedirection())
				.andReturn().getResponse().getHeader("Location");
		assertThat(delegated).as("an active client's request goes to the Data Custodian").contains("/authorize/delegate");

		setStatus(clientId, "suspended");

		authorize(clientId).andExpect(status().isBadRequest()).andExpect(header().doesNotExist("Location"));
		mockMvc().perform(get("/authorize/delegate").queryParam("client_id", clientId)
						.queryParam("scope", CUSTOMER_SCOPE).queryParam("state", "tp-state")
						.queryParam("redirect_uri", REDIRECT_URI))
				.andExpect(status().isBadRequest())
				.andExpect(header().doesNotExist("Location"));
	}
}
