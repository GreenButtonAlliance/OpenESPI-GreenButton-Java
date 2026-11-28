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

package org.greenbuttonalliance.espi.authserver.config;

import org.greenbuttonalliance.espi.authserver.service.ClientStatusService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;

import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #345: the AS's own bearer-token check (admin API, actuator, registration) refuses a token of a client that is not
 * active, as {@code /oauth2/introspect} reports it inactive. The endpoints themselves are covered end to end by the
 * {@code ClientSuspension*IntegrationTest}s.
 */
@DisplayName("#345 client status at the AS's own bearer-token check")
class AuthorizationServiceOpaqueTokenIntrospectorTest {

	private static final String TOKEN = "admin-token";

	private final OAuth2AuthorizationService authorizationService = mock(OAuth2AuthorizationService.class);
	private final ClientStatusService clientStatus = mock(ClientStatusService.class);
	private final AuthorizationServiceOpaqueTokenIntrospector introspector =
			new AuthorizationServiceOpaqueTokenIntrospector(authorizationService, clientStatus);

	private void storeToken() {
		RegisteredClient client = RegisteredClient.withId("admin-id").clientId("espi_admin")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS).scope("authserver.admin").build();
		Instant now = Instant.now();
		OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(client)
				.principalName("espi_admin")
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.accessToken(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, TOKEN, now, now.plusSeconds(600),
						Set.of("authserver.admin")))
				.build();
		when(authorizationService.findByToken(TOKEN, OAuth2TokenType.ACCESS_TOKEN)).thenReturn(authorization);
	}

	@Test
	@DisplayName("an active client's token is accepted")
	void activeClientsTokenIsAccepted() {
		storeToken();
		when(clientStatus.isActiveId("admin-id")).thenReturn(true);

		assertThat(introspector.introspect(TOKEN).getAuthorities())
				.extracting(Object::toString).containsExactly("SCOPE_authserver.admin");
	}

	@Test
	@DisplayName("a token of a suspended, revoked or locked client is refused as not active")
	void inactiveClientsTokenIsRefused() {
		storeToken();
		when(clientStatus.isActiveId("admin-id")).thenReturn(false);

		assertThatThrownBy(() -> introspector.introspect(TOKEN)).isInstanceOf(BadOpaqueTokenException.class)
				.hasMessage("Access token is not active");
	}
}
