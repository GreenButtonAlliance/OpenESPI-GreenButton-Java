/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.authserver.grant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #429: a customer grant needs a client registered for the refresh_token grant type, so that the grant, which stays
 * live for its whole term, never outlives its only access token.
 */
@DisplayName("Refresh token required policy (#429)")
class RefreshTokenRequiredPolicyTest {

	private static RegisteredClient client(boolean withRefreshToken) {
		RegisteredClient.Builder builder = RegisteredClient.withId("id-1")
				.clientId("tp-1")
				.clientSecret("{noop}x")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri("https://tp.example/cb")
				.scope("FB=4_5_15");
		if (withRefreshToken) {
			builder.authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN);
		}
		return builder.build();
	}

	private static OAuth2AuthorizationCodeRequestAuthenticationContext request(RegisteredClient client) {
		return request(client, "https://tp.example/cb");
	}

	private static OAuth2AuthorizationCodeRequestAuthenticationContext request(RegisteredClient client,
			String redirectUri) {
		OAuth2AuthorizationCodeRequestAuthenticationToken request = new OAuth2AuthorizationCodeRequestAuthenticationToken(
				"https://as.example/oauth2/authorize", client.getClientId(),
				new TestingAuthenticationToken("customer", null), redirectUri, "state-1",
				Set.of("FB=4_5_15"), Map.of());
		return OAuth2AuthorizationCodeRequestAuthenticationContext.with(request).registeredClient(client).build();
	}

	@Test
	@DisplayName("a client registered for refresh_token passes")
	void allowsAClientWithRefreshToken() {
		assertThatCode(() -> RefreshTokenRequiredPolicy.authorizationCodeValidator().accept(request(client(true))))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a client not registered for refresh_token gets unauthorized_client, redirected to its redirect URI")
	void refusesAClientWithoutRefreshToken() {
		assertThatThrownBy(() -> RefreshTokenRequiredPolicy.authorizationCodeValidator().accept(request(client(false))))
				.isInstanceOfSatisfying(OAuth2AuthorizationCodeRequestAuthenticationException.class, e -> assertThat(e)
						.extracting(x -> x.getError().getErrorCode(),
								x -> x.getAuthorizationCodeRequestAuthentication().getRedirectUri(),
								x -> x.getAuthorizationCodeRequestAuthentication().getState())
						.containsExactly(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT, "https://tp.example/cb", "state-1"));
	}

	@Test
	@DisplayName("an absent or blank redirect_uri is answered at the client's single registered redirect URI")
	void fallsBackToTheRegisteredRedirectUri() {
		RegisteredClient client = client(false);

		assertThatThrownBy(() -> RefreshTokenRequiredPolicy.authorizationCodeValidator().accept(request(client, null)))
				.as("absent")
				.isInstanceOfSatisfying(OAuth2AuthorizationCodeRequestAuthenticationException.class, e -> assertThat(e)
						.extracting(x -> x.getError().getErrorCode(),
								x -> x.getAuthorizationCodeRequestAuthentication().getRedirectUri())
						.containsExactly(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT, "https://tp.example/cb"));
		assertThatThrownBy(() -> RefreshTokenRequiredPolicy.authorizationCodeValidator().accept(request(client, " ")))
				.as("blank")
				.isInstanceOfSatisfying(OAuth2AuthorizationCodeRequestAuthenticationException.class, e -> assertThat(e)
						.extracting(x -> x.getAuthorizationCodeRequestAuthentication().getRedirectUri())
						.isEqualTo("https://tp.example/cb"));
	}
}
