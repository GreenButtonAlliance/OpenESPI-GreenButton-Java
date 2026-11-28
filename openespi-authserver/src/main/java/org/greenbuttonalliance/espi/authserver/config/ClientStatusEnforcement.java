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

import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.authserver.service.ClientStatusService;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenIntrospection;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenIntrospectionAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.util.function.Consumer;

/**
 * Enforces a client's suspension, revocation or lock ({@link ClientStatusService}, #345) at the three places
 * Spring Authorization Server lets a client in:
 * <ul>
 *   <li><b>Client authentication</b> (token, introspection and revocation endpoints): a client that is not active
 *       fails authentication with {@code invalid_client}, as a wrong secret does, so it gets no token, refresh,
 *       introspection or revocation. The response does not say why.</li>
 *   <li><b>Introspection</b>: a token of a client that is not active is reported {@code active: false}, so the Data
 *       Custodian releases no data for it. The token is kept, so it works again if the client is reactivated before
 *       it expires.</li>
 *   <li><b>Authorization endpoint</b>: a client that is not active gets the same 400 as an unknown
 *       {@code client_id}, never redirected to it (RFC 6749 4.1.2.1), before the customer is sent to the Data
 *       Custodian and again on the replay that would mint the code.</li>
 * </ul>
 */
@Slf4j
public final class ClientStatusEnforcement {

	private final ClientStatusService clientStatus;

	public ClientStatusEnforcement(ClientStatusService clientStatus) {
		this.clientStatus = clientStatus;
	}

	/** Wraps a client authentication provider: an authenticated client that is not active is {@code invalid_client}. */
	public AuthenticationProvider clientAuthentication(AuthenticationProvider delegate) {
		return new DecoratingProvider(delegate) {
			@Override
			public Authentication authenticate(Authentication authentication) throws AuthenticationException {
				Authentication result = delegate.authenticate(authentication);
				if (result instanceof OAuth2ClientAuthenticationToken client && client.isAuthenticated()) {
					RegisteredClient registeredClient = client.getRegisteredClient();
					if (registeredClient == null || !clientStatus.isActiveId(registeredClient.getId())) {
						log.warn("Client authentication refused: client_id={} is suspended, revoked or locked (#345)",
								registeredClient == null ? null : registeredClient.getClientId());
						throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
					}
				}
				return result;
			}
		};
	}

	/** Wraps the token introspection provider: an active token of a client that is not active is reported inactive. */
	public AuthenticationProvider introspection(AuthenticationProvider delegate) {
		return new DecoratingProvider(delegate) {
			@Override
			public Authentication authenticate(Authentication authentication) throws AuthenticationException {
				Authentication result = delegate.authenticate(authentication);
				if (result instanceof OAuth2TokenIntrospectionAuthenticationToken introspection
						&& introspection.getTokenClaims().isActive()
						&& !clientStatus.isActiveClientId(introspection.getTokenClaims().getClientId())) {
					log.info("Introspection: token of client_id={} reported inactive, the client is suspended,"
							+ " revoked or locked (#345)", introspection.getTokenClaims().getClientId());
					return new OAuth2TokenIntrospectionAuthenticationToken(introspection.getToken(),
							(Authentication) introspection.getPrincipal(), OAuth2TokenIntrospection.builder().build());
				}
				return result;
			}
		};
	}

	/**
	 * Refuses an authorization request of a client that is not active, with the error Spring gives an unknown
	 * {@code client_id} and no redirect. Run first, before the redirect URI and scope checks.
	 */
	public Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> authorizationCodeRequest() {
		return context -> {
			RegisteredClient registeredClient = context.getRegisteredClient();
			if (!clientStatus.isActiveId(registeredClient.getId())) {
				log.warn("Authorization request refused: client_id={} is suspended, revoked or locked (#345)",
						registeredClient.getClientId());
				throw unknownClient(context.getAuthentication());
			}
		};
	}

	/** Mirrors {@code OAuth2AuthorizationEndpointFilter}'s response to an unknown client: redirect_uri null. */
	private static OAuth2AuthorizationCodeRequestAuthenticationException unknownClient(
			OAuth2AuthorizationCodeRequestAuthenticationToken request) {
		OAuth2AuthorizationCodeRequestAuthenticationToken result = new OAuth2AuthorizationCodeRequestAuthenticationToken(
				request.getAuthorizationUri(), request.getClientId(), (Authentication) request.getPrincipal(),
				null, request.getState(), request.getScopes(), request.getAdditionalParameters());
		OAuth2Error error = new OAuth2Error(OAuth2ErrorCodes.INVALID_REQUEST,
				"OAuth 2.0 Parameter: " + OAuth2ParameterNames.CLIENT_ID,
				"https://datatracker.ietf.org/doc/html/rfc6749#section-4.1.2.1");
		return new OAuth2AuthorizationCodeRequestAuthenticationException(error, result);
	}

	private abstract static class DecoratingProvider implements AuthenticationProvider {

		private final AuthenticationProvider delegate;

		DecoratingProvider(AuthenticationProvider delegate) {
			this.delegate = delegate;
		}

		@Override
		public boolean supports(Class<?> authentication) {
			return delegate.supports(authentication);
		}
	}
}
