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

package org.greenbuttonalliance.espi.authserver.service;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.backchannel.TokenIssuedBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2AccessTokenResponseAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Custom {@link AuthenticationSuccessHandler} for the {@code /oauth2/token} endpoint that surfaces
 * the canonical ESPI URIs ({@code resourceURI}, {@code authorizationURI},
 * {@code customerResourceURI}) in the token-response JSON as top-level additional parameters.
 *
 * <h2>Why a custom handler</h2>
 * Spring Authorization Server's default success handler ({@link
 * OAuth2AccessTokenResponseAuthenticationSuccessHandler}) builds the {@code OAuth2AccessTokenResponse}
 * from {@link OAuth2AccessTokenAuthenticationToken#getAdditionalParameters()} only &mdash; it
 * doesn't reach back into the persisted authorization or token claims. The URIs we need to surface
 * live on the access token's claim set ({@code OAuth2Authorization.getAccessToken().getClaims()}),
 * written there by {@link GrantBackchannelTokenCustomizer} (C4.3). This handler bridges the two
 * worlds: it looks up the authorization by access-token value, reads the URI claims, and writes
 * them into the response.
 *
 * <h2>Behavior</h2>
 * <ul>
 *   <li>If the access token has no ESPI URI claims (e.g. {@code client_credentials} grant for the
 *       admin client), the response matches the default handler's output verbatim.</li>
 *   <li>If the URI claims are present, they appear as top-level JSON fields alongside
 *       {@code access_token}, {@code token_type}, {@code expires_in}, and {@code scope}. ESPI
 *       1.1/4.0 third parties parse them from here.</li>
 * </ul>
 *
 * <p>Provisioning happened during token customization. This handler makes one back-channel call, for the code
 * exchange of a customer grant only: {@code token-issued} (#415), which makes the grant the customizer provisioned
 * PENDING ACTIVE, because only here is the authorization known to be saved.</p>
 */
@Slf4j
@RequiredArgsConstructor
public class EspiTokenResponseSuccessHandler implements AuthenticationSuccessHandler {

	private final OAuth2AuthorizationService authorizationService;
	private final DataCustodianBackchannelClient backchannelClient;
	private final OAuth2AccessTokenResponseHttpWriter responseWriter = new OAuth2AccessTokenResponseHttpWriter();

	// ESPI 4.0 (REQ.21) surfaces only the three canonical URIs in the token response; the bare *_id
	// claims were non-standard and were removed in #160 (consumers parse ids from the URIs).
	private static final List<String> ESPI_URI_CLAIMS = GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS;

	@Override
	public void onAuthenticationSuccess(HttpServletRequest request,
										HttpServletResponse response,
										Authentication authentication) throws IOException, ServletException {
		if (!(authentication instanceof OAuth2AccessTokenAuthenticationToken tokenAuth)) {
			throw new ServletException(
					"Unexpected authentication type: " + authentication.getClass().getName());
		}

		OAuth2AccessToken accessToken = tokenAuth.getAccessToken();
		OAuth2RefreshToken refreshToken = tokenAuth.getRefreshToken();
		Map<String, Object> additional = new LinkedHashMap<>(tokenAuth.getAdditionalParameters());

		// Look up the authorization by access-token value to read the persisted claims that
		// GrantBackchannelTokenCustomizer wrote (C4.3). The claims live on
		// OAuth2Authorization.AccessToken.claims; OAuth2AccessTokenAuthenticationToken itself
		// doesn't carry them through to the response handler.
		OAuth2Authorization authorization = authorizationService.findByToken(
				accessToken.getTokenValue(), OAuth2TokenType.ACCESS_TOKEN);
		if (authorization != null
				&& AuthorizationGrantType.AUTHORIZATION_CODE.getValue().equals(
						request.getParameter(OAuth2ParameterNames.GRANT_TYPE))) {
			activateCustomerGrant(authorization);
		}
		if (authorization != null) {
			OAuth2Authorization.Token<OAuth2AccessToken> persistedToken =
					authorization.getToken(OAuth2AccessToken.class);
			if (persistedToken != null && persistedToken.getClaims() != null) {
				for (String claimName : ESPI_URI_CLAIMS) {
					Object value = persistedToken.getClaims().get(claimName);
					if (value != null) {
						additional.put(claimName, value);
					}
				}
			}
		}

		OAuth2AccessTokenResponse.Builder builder = OAuth2AccessTokenResponse
				.withToken(accessToken.getTokenValue())
				.tokenType(accessToken.getTokenType())
				.scopes(accessToken.getScopes());
		if (accessToken.getIssuedAt() != null && accessToken.getExpiresAt() != null) {
			builder.expiresIn(java.time.Duration.between(
					accessToken.getIssuedAt(), accessToken.getExpiresAt()).getSeconds());
		}
		if (refreshToken != null) {
			builder.refreshToken(refreshToken.getTokenValue());
		}
		if (!additional.isEmpty()) {
			builder.additionalParameters(additional);
		}

		OAuth2AccessTokenResponse accessTokenResponse = builder.build();

		ServletServerHttpResponse httpResponse = new ServletServerHttpResponse(response);
		responseWriter.write(accessTokenResponse, httpResponse);

		log.debug("Token response augmented with espi keys: {}",
				additional.keySet().stream().filter(ESPI_URI_CLAIMS::contains).toList());
	}

	/**
	 * #415: the code exchange of a customer grant is complete. Spring Authorization Server calls this handler only
	 * after it has saved the authorization with its tokens, so the Data Custodian may now make the grant it provisioned
	 * PENDING (in {@link GrantBackchannelTokenCustomizer}, before the checks that can still refuse the token) ACTIVE.
	 * A grant the AS never completed is never live there.
	 *
	 * <p>Removing the AS authorization is the only step here that could leave a grant live at the DC with no token
	 * behind it, so it happens only when the DC certainly did not activate
	 * ({@link DataCustodianBackchannelException#isNotApplied()}: a {@code 4xx}, or no connection made). When the
	 * outcome is unknown (a read timeout or a reset after sending, a {@code 5xx}, an unexpected success status), the call
	 * is made once more: activation is idempotent, and an ACTIVE grant answers {@code 204}.</p>
	 *
	 * <ul>
	 *   <li>With a refresh token (every CMD-certified Third Party registers {@code refresh_token}), a failure never takes
	 *       back the token: if the DC did not activate, the Third Party's reads are refused (the grant is not live)
	 *       until its first refresh, which activates the grant ({@code token-refreshed}).</li>
	 *   <li>With no refresh token there is no such way back. A certain refusal fails closed: the AS authorization is
	 *       removed (its access token with it) and the exchange answers {@code server_error}; the DC's grant is not
	 *       live. An outcome still unknown after the second call keeps the token: if the DC activated, the grant is
	 *       live and backed by that token; if not, it stays PENDING and its reads are refused until the token
	 *       expires.</li>
	 * </ul>
	 *
	 * <p>Logged, with the DC's detail at DEBUG only.</p>
	 *
	 * @throws OAuth2AuthenticationException {@code server_error}, when the DC certainly did not activate the grant of an
	 *                                       authorization with no refresh token. Thrown from this handler, it reaches
	 *                                       Spring Authorization Server's token endpoint failure handler (the standard
	 *                                       OAuth2 error body).
	 */
	private void activateCustomerGrant(OAuth2Authorization authorization) {
		String grantedScope = authorization.getAttribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE);
		String correlationId = authorization.getAttribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID);
		if (grantedScope == null || grantedScope.isBlank() || correlationId == null || correlationId.isBlank()) {
			return; // no customer grant context: nothing was provisioned
		}
		TokenIssuedBackchannelRequest request = new TokenIssuedBackchannelRequest(correlationId);
		DataCustodianBackchannelException failure = tokenIssued(request, authorization);
		if (failure != null && !failure.isNotApplied()) {
			// Unknown outcome: the DC may have activated. Activation is idempotent, so ask once more
			failure = tokenIssued(request, authorization);
		}
		if (failure == null) {
			return;
		}
		boolean noRefreshToken = authorization.getRefreshToken() == null;
		if (noRefreshToken && failure.isNotApplied()) {
			// No refresh, so no later activation: never hand out a token whose grant can never become live
			log.error("The Data Custodian did not activate the grant of authorization id={}, which has no refresh token;"
					+ " removing it and refusing the exchange", authorization.getId());
			try {
				authorizationService.remove(authorization);
			} catch (RuntimeException removeFailure) {
				// The exchange is refused all the same: the token is never sent, and the DC's grant is not live
				log.error("Could not remove authorization id={} after the failed activation", authorization.getId(),
						removeFailure);
			}
			throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR,
					"The Data Custodian could not activate the grant", null), failure);
		}
		if (noRefreshToken) {
			log.error("DC back-channel token-issued outcome unknown for authorization id={}, which has no refresh token;"
					+ " the token is kept: the grant is live only if the Data Custodian activated it",
					authorization.getId());
		} else if (failure.isGrantEnded()) {
			log.warn("The Data Custodian has no grant to activate for authorization id={} (revoked meanwhile?)",
					authorization.getId());
		} else {
			log.error("DC back-channel token-issued failed for authorization id={}; unless the Data Custodian activated"
					+ " it, the grant stays PENDING until its first refresh", authorization.getId());
		}
	}

	/** One {@code token-issued} call: {@code null} on success, else the failure (its detail logged at DEBUG only). */
	private DataCustodianBackchannelException tokenIssued(TokenIssuedBackchannelRequest request,
			OAuth2Authorization authorization) {
		try {
			backchannelClient.tokenIssued(request);
			return null;
		} catch (DataCustodianBackchannelException e) {
			log.debug("DC back-channel token-issued failure detail for authorization id={}, correlation_id={}: {}",
					authorization.getId(), request.correlationId(), e.getMessage());
			return e;
		}
	}

	/**
	 * Thin wrapper exposing the package-default {@code OAuth2AccessTokenResponseHttpMessageConverter}.
	 * Spring Security ships the converter for client-side use (parsing token responses); we use it
	 * here on the server side to write the same wire format Spring AS's default handler produces.
	 */
	private static final class OAuth2AccessTokenResponseHttpWriter {
		private final org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter converter =
				new org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter();

		void write(OAuth2AccessTokenResponse response, ServletServerHttpResponse httpResponse)
				throws IOException {
			httpResponse.setStatusCode(HttpStatus.OK);
			httpResponse.getHeaders().setContentType(MediaType.APPLICATION_JSON);
			try {
				converter.write(response, MediaType.APPLICATION_JSON, httpResponse);
			} catch (HttpMessageNotWritableException e) {
				throw new IOException("Failed to write OAuth2 access-token response", e);
			}
		}
	}
}
