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
import org.greenbuttonalliance.espi.authserver.grant.EspiGrantScopePolicy;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService;
import org.greenbuttonalliance.espi.authserver.registration.RegistrationTokenRenewal;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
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
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AccessTokenAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.web.authentication.OAuth2AccessTokenResponseAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
 * <p>Provisioning happened during token customization. This handler makes one back-channel call for the code exchange
 * of a customer grant: {@code token-issued} (#415), which makes the grant the customizer provisioned PENDING ACTIVE,
 * because only here is the authorization known to be saved. If it fails, the exchange is refused and the grant revoked
 * (#429). A new registration access token ({@code FB=36_40}, #251) replaces the client's former one here too
 * ({@link RegistrationTokenRenewal}): the DC needs its value, which does not exist during customization.</p>
 */
@Slf4j
@RequiredArgsConstructor
public class EspiTokenResponseSuccessHandler implements AuthenticationSuccessHandler {

	/** The one {@code server_error} description of a refused code exchange: never the DC's own text. */
	private static final String NOT_ACTIVATED = "The Data Custodian could not activate the grant";

	private final GrantContextEnrichingAuthorizationService authorizationService;
	private final DataCustodianBackchannelClient backchannelClient;
	private final RegistrationTokenRenewal registrationTokenRenewal;
	private final OAuth2AccessTokenResponseHttpWriter responseWriter = new OAuth2AccessTokenResponseHttpWriter();

	// ESPI 4.0 (REQ.21) surfaces only the three canonical URIs in the token response; the bare *_id
	// claims were non-standard and were removed in #160 (consumers parse ids from the URIs).
	private static final List<String> ESPI_URI_CLAIMS = GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS;

	private static final Set<String> REGISTRATION_ACCESS_TOKEN_SCOPES =
			Set.of(EspiGrantScopePolicy.REGISTRATION_RENEWAL_SCOPE);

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
		if (AuthorizationGrantType.AUTHORIZATION_CODE.getValue().equals(
				request.getParameter(OAuth2ParameterNames.GRANT_TYPE))) {
			if (authorization == null) {
				// #440: removed since it was saved (its code redeemed on another server too, or an admin revoke). The
				// token no longer works, and whoever removed it queued the grant's revocation: never send the token.
				log.info("Code exchange refused: its authorization was removed before the answer");
				throw GrantContextEnrichingAuthorizationService.authorizationRevoked();
			}
			activateCustomerGrant(authorization);
		}
		// By the token's own scopes: an overlapping renewal may have removed the authorization already
		if (REGISTRATION_ACCESS_TOKEN_SCOPES.equals(accessToken.getScopes())) {
			additional.putAll(registrationTokenRenewal.renew(
					tokenAuth.getRegisteredClient().getClientId(), authorization));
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
	 * #415, #429: the code exchange of a customer grant is complete. Spring Authorization Server calls this handler
	 * only after it has saved the authorization with its tokens, so the Data Custodian may now make the grant it
	 * provisioned PENDING (in {@link GrantBackchannelTokenCustomizer}, before the checks that can still refuse the
	 * token) ACTIVE.
	 *
	 * <p>Owner ruling "refuse and revoke" (#429): the Third Party receives the token only after the DC answered
	 * {@code 204} to one {@code token-issued} call. On any failure (an error status, the DC's {@code 404}, a transport
	 * failure or timeout, a success status other than {@code 204}) the AS authorization is removed with reason
	 * {@link GrantRevocationReason#EXCHANGE_REFUSED}, which queues the grant's {@code revoked} for the DC in the same
	 * transaction (if the DC did activate, the grant is revoked; if not, its PENDING grant is ended), and the exchange
	 * answers {@code server_error}. If the removal itself fails, the exchange is refused all the same (the token is
	 * never sent) and the failure is logged at ERROR: the AS authorization then survives with a token nobody holds.</p>
	 *
	 * <p>The DC's detail and the correlation id are logged at DEBUG only, and never reach the OAuth2 error.</p>
	 *
	 * @throws OAuth2AuthenticationException {@code server_error} on any {@code token-issued} failure. Thrown from this
	 *                                       handler, it reaches Spring Authorization Server's token endpoint failure
	 *                                       handler (the standard OAuth2 error body).
	 */
	private void activateCustomerGrant(OAuth2Authorization authorization) {
		String grantedScope = authorization.getAttribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE);
		String correlationId = authorization.getAttribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID);
		if (grantedScope == null || grantedScope.isBlank() || correlationId == null || correlationId.isBlank()) {
			return; // no customer grant context: nothing was provisioned
		}
		try {
			backchannelClient.tokenIssued(new TokenIssuedBackchannelRequest(correlationId));
			return;
		} catch (RuntimeException failure) {
			// Any failure, the client's own exception type or not: only a 204 hands out the token
			log.debug("DC back-channel token-issued failure detail for authorization id={}, correlation_id={}: {}",
					authorization.getId(), correlationId, failure.getMessage());
			log.error("DC back-channel token-issued failed ({}) for authorization id={}; removing it and refusing the"
					+ " exchange", failureCode(failure), authorization.getId());
			try {
				authorizationService.remove(authorization, GrantRevocationReason.EXCHANGE_REFUSED);
			} catch (RuntimeException removeFailure) {
				// Refused all the same: the token is never sent. The authorization survives with a token nobody holds.
				// The failure's own message (a database error can quote the correlation id) is at DEBUG only.
				log.debug("Removal failure detail for authorization id={}", authorization.getId(), removeFailure);
				log.error("Could not remove authorization id={} after the failed activation ({}); the Data Custodian's"
						+ " grant is not revoked", authorization.getId(), removeFailure.getClass().getSimpleName());
			}
			throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR,
					NOT_ACTIVATED, null), failure);
		}
	}

	/** A body-free code for the log: the client's own, or the failure's type for anything else. */
	private static String failureCode(RuntimeException failure) {
		return failure instanceof DataCustodianBackchannelException backchannel
				? backchannel.failureCode()
				: failure.getClass().getSimpleName();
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
