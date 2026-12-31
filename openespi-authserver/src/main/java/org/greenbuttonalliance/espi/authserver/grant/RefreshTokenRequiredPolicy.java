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

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.util.StringUtils;

import java.util.function.Consumer;

/**
 * #429: every customer grant needs a client registered for the {@code refresh_token} grant type. Under the grant
 * liveness rule a customer grant at the Data Custodian stays live for its whole term, so a grant whose client could
 * not refresh would outlive its only access token at the Authorization Server. The grant is refused at its source:
 * here, at the authorization request, and again at the code exchange ({@code GrantBackchannelTokenCustomizer}).
 * A {@code client_credentials}-only client never starts a customer grant and is untouched.
 *
 * <p>This policy enforces the rule when a token is issued only. Refusing such clients at registration (RFC 7591
 * self-registration and the admin API, including an admin update that removes {@code refresh_token} from a client
 * already holding customer grants) is #434, by owner decision (2026-12-30); #429 queues no revocation for that update.
 * It is not a gap in this class.</p>
 */
public final class RefreshTokenRequiredPolicy {

	private RefreshTokenRequiredPolicy() {
	}

	/** Whether the client may refresh: registered for the {@code refresh_token} grant type. */
	public static boolean isRegisteredForRefreshToken(RegisteredClient client) {
		return client.getAuthorizationGrantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN);
	}

	/**
	 * Appended after the default redirect URI and scope validators, so the redirect URI is already validated and the
	 * error is returned to the client's redirect URI.
	 */
	public static Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> authorizationCodeValidator() {
		return RefreshTokenRequiredPolicy::requireRefreshToken;
	}

	static void requireRefreshToken(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
		RegisteredClient client = context.getRegisteredClient();
		if (isRegisteredForRefreshToken(client)) {
			return;
		}
		OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
		String redirectUri = StringUtils.hasText(request.getRedirectUri())
				? request.getRedirectUri()
				: client.getRedirectUris().iterator().next();
		OAuth2AuthorizationCodeRequestAuthenticationToken result = new OAuth2AuthorizationCodeRequestAuthenticationToken(
				request.getAuthorizationUri(), request.getClientId(), (Authentication) request.getPrincipal(),
				redirectUri, request.getState(), request.getScopes(), request.getAdditionalParameters());
		result.setAuthenticated(true);
		throw new OAuth2AuthorizationCodeRequestAuthenticationException(
				new OAuth2Error(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT,
						"OAuth 2.0 Parameter: client_id (a customer grant requires the refresh_token grant type)", null),
				result);
	}
}
