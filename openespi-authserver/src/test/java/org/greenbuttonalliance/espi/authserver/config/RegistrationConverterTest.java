/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.config;

import org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.server.authorization.OAuth2ClientRegistration;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import static org.assertj.core.api.Assertions.assertThat;

/** #251: what the registration endpoint turns a request into. */
@DisplayName("Registered client converter (#251)")
class RegistrationConverterTest {

	private static final String THIRD_PARTY_SCOPE = ClientMetadataValidator.THIRD_PARTY_SCOPES.getFirst();

	private static OAuth2ClientRegistration.Builder request() {
		return OAuth2ClientRegistration.builder()
				.clientName("Example Third Party")
				.redirectUri("https://tp.example/cb")
				.grantType("authorization_code").grantType("refresh_token").grantType("client_credentials")
				.responseType("code")
				.tokenEndpointAuthenticationMethod("client_secret_basic")
				.scope(THIRD_PARTY_SCOPE);
	}

	@Test
	@DisplayName("a registered client has the three grant types and, besides its own scope, both server-assigned scopes")
	void clientGetsTheServerAssignedScopes() {
		RegisteredClient client = AuthorizationServerConfig.espiRegisteredClientConverter().convert(request().build());

		assertThat(client).isNotNull();
		assertThat(client.getScopes()).containsExactlyInAnyOrder(THIRD_PARTY_SCOPE, "FB=34_35", "FB=36_40");
		assertThat(client.getAuthorizationGrantTypes()).containsExactlyInAnyOrder(AuthorizationGrantType.AUTHORIZATION_CODE,
				AuthorizationGrantType.REFRESH_TOKEN, AuthorizationGrantType.CLIENT_CREDENTIALS);
	}

	@Test
	@DisplayName("a redirect URI named twice is read back once")
	void duplicateRedirectUriIsStoredOnce() {
		RegisteredClient client = AuthorizationServerConfig.espiRegisteredClientConverter()
				.convert(request().redirectUri("https://tp.example/cb").build());

		assertThat(client).isNotNull();
		assertThat(client.getRedirectUris()).containsExactly("https://tp.example/cb");
	}

	@Test
	@DisplayName("a request that already names the server-assigned scopes gets each once")
	void namedServerAssignedScopesAreNotDoubled() {
		RegisteredClient client = AuthorizationServerConfig.espiRegisteredClientConverter()
				.convert(request().scope("FB=34_35").scope("FB=36_40").build());

		assertThat(client).isNotNull();
		assertThat(client.getScopes()).containsExactlyInAnyOrder(THIRD_PARTY_SCOPE, "FB=34_35", "FB=36_40");
	}
}
