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
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #202 end to end: a Third Party's {@code client_credentials} token with {@code FB=34_35}, {@code FB=66_67} or
 * {@code FB=34_35_66_67} calls the DC back-channel (mocked) and carries {@code resourceURI},
 * {@code authorizationURI} and {@code customerResourceURI} in the token response and in introspection.
 */
@DisplayName("#202 client access token URIs (AS-side, DC back-channel mocked)")
class ClientAccessTokenUrisIntegrationTest extends AbstractAuthserverIntegrationTest {

	private static final UUID AUTHORIZATION_ID = UUID.fromString("33333333-3333-5333-8333-333333333333");
	private static final String AUTHORIZATION_URI =
			"https://dc.example/DataCustodian/espi/1_1/resource/Authorization/" + AUTHORIZATION_ID;
	private static final String ENERGY_BULK_URI =
			"https://dc.example/DataCustodian/espi/1_1/resource/Batch/Bulk/44444444-4444-5444-8444-444444444444";
	private static final String CUSTOMER_BULK_URI =
			"https://dc.example/DataCustodian/espi/1_1/resource/Batch/Bulk/55555555-5555-5555-8555-555555555555";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private RegisteredClientRepository registeredClientRepository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private DataCustodianBackchannelClient backchannelClient;

	/** A client registered with the given scopes; its id is returned (its secret is {@code id + "-secret"}). */
	private RegisteredClient registerClient(String... scopes) {
		String clientId = "cat-uris-" + UUID.randomUUID().toString().substring(0, 8);
		RegisteredClient client = RegisteredClient.withId(UUID.randomUUID().toString())
				.clientId(clientId)
				.clientName(clientId)
				.clientSecret("{noop}" + secret(clientId))
				.clientIdIssuedAt(Instant.now())
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.scopes(set -> set.addAll(List.of(scopes)))
				.clientSettings(ClientSettings.builder().requireAuthorizationConsent(false).build())
				.tokenSettings(TokenSettings.builder().accessTokenFormat(OAuth2TokenFormat.REFERENCE).build())
				.build();
		registeredClientRepository.save(client);
		return client;
	}

	/** Each client's own secret, derived from its id. */
	private static String secret(String clientId) {
		return clientId + "-secret";
	}

	private ResultActions requestToken(RegisteredClient client, String scope) throws Exception {
		return mockMvc.perform(post("/oauth2/token")
				.with(httpBasic(client.getClientId(), secret(client.getClientId())))
				.param("grant_type", "client_credentials").param("scope", scope));
	}

	private int storedAuthorizations(RegisteredClient client) {
		return jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_authorization WHERE registered_client_id = ?", Integer.class, client.getId());
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"FB=34_35", "FB=66_67", "FB=34_35_66_67"})
	@DisplayName("the token response and introspection carry the URIs the scope calls for")
	void tokenAndIntrospectionCarryTheUris(String scope) throws Exception {
		boolean energy = scope.startsWith("FB=34_35");
		boolean customer = scope.endsWith("66_67");
		when(backchannelClient.provisionClient(any())).thenReturn(new ClientAuthorizationBackchannelResponse(
				AUTHORIZATION_ID, AUTHORIZATION_URI, energy ? ENERGY_BULK_URI : null, customer ? CUSTOMER_BULK_URI : null));
		RegisteredClient client = registerClient("FB=34_35", "FB=66_67", "FB=34_35_66_67");

		String body = requestToken(client, scope).andExpect(status().isOk())
				.andExpect(jsonPath("$.access_token").isNotEmpty())
				.andExpect(jsonPath("$.authorizationURI").value(AUTHORIZATION_URI))
				.andExpect(energy ? jsonPath("$.resourceURI").value(ENERGY_BULK_URI) : jsonPath("$.resourceURI").doesNotExist())
				.andExpect(customer ? jsonPath("$.customerResourceURI").value(CUSTOMER_BULK_URI)
						: jsonPath("$.customerResourceURI").doesNotExist())
				.andReturn().getResponse().getContentAsString();
		String token = new ObjectMapper().readTree(body).get("access_token").asString();

		mockMvc.perform(post("/oauth2/introspect")
						.with(httpBasic(client.getClientId(), secret(client.getClientId())))
						.param("token", token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.active").value(true))
				.andExpect(jsonPath("$.scope").value(scope))
				.andExpect(jsonPath("$.authorizationURI").value(AUTHORIZATION_URI))
				.andExpect(energy ? jsonPath("$.resourceURI").value(ENERGY_BULK_URI) : jsonPath("$.resourceURI").doesNotExist())
				.andExpect(customer ? jsonPath("$.customerResourceURI").value(CUSTOMER_BULK_URI)
						: jsonPath("$.customerResourceURI").doesNotExist());
	}

	@Test
	@DisplayName("two FB= terms in one client_credentials request: 400 invalid_scope, no DC call")
	void twoFbTermsAreInvalidScope() throws Exception {
		RegisteredClient client = registerClient("FB=34_35", "FB=66_67", "FB=34_35_66_67");

		requestToken(client, "FB=34_35 FB=66_67").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error").value("invalid_scope"));

		verify(backchannelClient, never()).provisionClient(any());
	}

	@Test
	@DisplayName("a scope the client is not registered for: 400 invalid_scope, no DC call")
	void unregisteredScopeIsInvalidScope() throws Exception {
		RegisteredClient client = registerClient("FB=34_35");

		requestToken(client, "FB=66_67").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error").value("invalid_scope"));

		verify(backchannelClient, never()).provisionClient(any());
	}

	@Test
	@DisplayName("the DC back-channel fails: server_error and no authorization is stored for the client")
	void backchannelFailureIssuesNoToken() throws Exception {
		when(backchannelClient.provisionClient(any())).thenThrow(new DataCustodianBackchannelException("DC down"));
		RegisteredClient client = registerClient("FB=34_35");

		// 400, not 5xx: Spring Authorization Server's token endpoint answers an OAuth2 server_error with 400.
		requestToken(client, "FB=34_35").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error").value("server_error"))
				.andExpect(jsonPath("$.access_token").doesNotExist());

		verify(backchannelClient).provisionClient(any());
		assertThat(storedAuthorizations(client)).isZero();
	}
}
