/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.thirdparty.oauth;

import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.ids.EspiIdProperties;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #372: the Third Party's own Authorization rows (one per registration and principal) take their ids from its own
 * custodian generator (its domain and secret), with no timestamp.
 */
class EspiAuthorizationOAuth2AuthorizedClientServiceIdTest {

	private final CustodianIdGenerator ids = new CustodianIdGenerator(
			new EspiIdProperties("thirdparty.dev.invalid", EspiIdProperties.DEV_NAME_SECRET));

	private final EspiAuthorizationOAuth2AuthorizedClientService service =
			new EspiAuthorizationOAuth2AuthorizedClientService(null, null, null, ids, null);

	@Test
	void theRowIdIsTheThirdPartysCustodianId() {
		ClientRegistration authorizationCode = ClientRegistration.withRegistrationId("datacustodian-authorization-code")
				.clientId("third_party")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri("https://thirdparty.example.com/callback")
				.authorizationUri("https://as.example.com/oauth2/authorize")
				.tokenUri("https://as.example.com/oauth2/token")
				.build();
		ClientRegistration clientCredentials = ClientRegistration.withRegistrationId("datacustodian-client-credentials")
				.clientId("third_party")
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.tokenUri("https://as.example.com/oauth2/token")
				.build();

		assertThat(java.util.List.of(service.authorizationId(authorizationCode, "alice"),
				service.authorizationId(clientCredentials, "alice")))
				.containsExactly(ids.clientAuthorizationId("datacustodian-authorization-code", "alice"),
						ids.clientAuthorizationId("datacustodian-client-credentials", null));
	}
}
