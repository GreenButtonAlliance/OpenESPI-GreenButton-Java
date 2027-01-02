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

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.authserver.backchannel.BackchannelRequest;
import org.greenbuttonalliance.espi.authserver.backchannel.BackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.ClientAuthorizationBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.backchannel.ClientAuthorizationBackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.backchannel.TokenRefreshedBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.grant.EspiGrantScopePolicy;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService;
import org.greenbuttonalliance.espi.authserver.grant.GrantTerm;
import org.greenbuttonalliance.espi.authserver.grant.RefreshTokenRequiredPolicy;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenClaimsContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenClaimsSet;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Opaque-token customizer that calls DC's back-channel at access-token mint time and stamps the
 * returned canonical URIs onto the token's claims set.
 *
 * <h2>When this fires</h2>
 * Spring Authorization Server invokes the customizer once per access token minted at
 * {@code /oauth2/token}. The {@code authorization_code} grant provisions a customer grant at the Data
 * Custodian; a {@code client_credentials} grant whose scope is a client access token scope
 * ({@code FB=34_35}, {@code FB=66_67}, {@code FB=34_35_66_67}) records a new DC Authorization and Bulk
 * Subscription(s) per token (#202), and any other {@code client_credentials} token is left untouched;
 * a {@code refresh_token} grant continues the same ESPI Authorization, so its new access token
 * inherits the URI claims of the token it replaces (no second provisioning call, #202), after a customer grant's
 * refresh has told the DC the new expiry ({@link DataCustodianBackchannelClient#tokenRefreshed}, #415). The {@link
 * OAuth2TokenClaimsContext} provides read access to the {@link OAuth2Authorization} that was
 * persisted at code-issue time &mdash; including the grant-context attributes
 * {@link GrantContextEnrichingAuthorizationService} wrote there (C4.1).
 *
 * <h2>What it does</h2>
 * <ol>
 *   <li>Reads the grant-context attributes (retail_customer_id, granted_scope, selected UPs,
 *       customer_resource_uri, correlation_id).</li>
 *   <li>If an {@code authorization_code} grant has no grant-context attributes, returns silently
 *       &mdash; it didn't go through the customer Authorization Screen, and shouldn't trigger
 *       back-channel provisioning.</li>
 *   <li>#415: reads the grant's term ({@link GrantTerm#from}); a grant with no term fails closed with
 *       {@code server_error} and no back-channel call. Caps the token's {@code exp} at the term end
 *       (unchanged for a term with no end), and sends the term as {@code authorized_period} and that
 *       expiry as {@code expires_at}. A refresh's access token is capped the same way, and a refresh of a
 *       grant with no term, or whose term is over, is {@code invalid_grant}.</li>
 *   <li>Calls {@link DataCustodianBackchannelClient#provision} synchronously.</li>
 *   <li>Writes the response URIs as claims on the {@link OAuth2TokenClaimsContext}. These flow
 *       into the persisted access token's claim set, so {@code /oauth2/introspect} returns them
 *       automatically.</li>
 * </ol>
 *
 * <h2>Claim names</h2>
 * Exactly the ESPI 4.0 (REQ.21) token-response wire format the third party expects:
 * {@code resourceURI}, {@code authorizationURI}, {@code customerResourceURI}. Consumers parse any
 * needed ids out of those canonical URIs (see {@code EspiBatchUri}); the previously-emitted bare
 * {@code *_id} claims were non-standard and were removed in #160.
 *
 * <h2>Failure handling</h2>
 * Any {@link DataCustodianBackchannelException}, and any other exception of a back-channel call (#439), is rethrown as
 * an {@link OAuth2AuthenticationException} with error code {@code server_error}. Spring AS's token endpoint converts
 * that into a standard OAuth2 error response, so the TP receives a clean failure and no token is issued.
 *
 * <h2>No half-issued customer grants (#415)</h2>
 * The DC stores the customer grant this customizer provisions as PENDING, never live: after this call the token can
 * still be refused (the FB_51 {@code customerResourceURI} check below, refresh-token generation, the AS's save of the
 * authorization). Only once Spring Authorization Server has saved the authorization does
 * {@link EspiTokenResponseSuccessHandler} tell the DC ({@code token-issued}) to make it ACTIVE; a refresh activates a
 * grant still PENDING too ({@code token-refreshed}). An exchange refused here leaves a PENDING grant that never
 * releases data; one whose {@code token-issued} fails is refused and revoked by the handler (#429).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GrantBackchannelTokenCustomizer implements OAuth2TokenCustomizer<OAuth2TokenClaimsContext> {

	public static final String CLAIM_RESOURCE_URI = "resourceURI";
	public static final String CLAIM_AUTHORIZATION_URI = "authorizationURI";
	public static final String CLAIM_CUSTOMER_RESOURCE_URI = "customerResourceURI";

	/** The ESPI 4.0 (REQ.21 6.1.2) token-response URI claims, in wire order. */
	public static final List<String> ESPI_URI_CLAIMS = List.of(
			CLAIM_RESOURCE_URI, CLAIM_AUTHORIZATION_URI, CLAIM_CUSTOMER_RESOURCE_URI);

	/** ESPI Function Block 51: the retail customer resources (customer.xsd). Requires customerResourceURI. */
	static final int CUSTOMER_FUNCTION_BLOCK = 51;

	private static final String NO_CLIENT_ACCESS_TOKEN_EXPIRY = "The client access token has no expiry";

	private static final String NO_TERM = "The grant has no term";

	private static final String TERM_ENDED = "The grant's term has ended";

	private static final String NO_ACCESS_TOKEN_EXPIRY = "The access token has no expiry";

	/** One fixed {@code invalid_grant} description for every refused refresh: no hint which check failed. */
	private static final String REFRESH_REFUSED = "The authorization has ended or was revoked";

	private static final String NOT_PROVISIONED = "Subscription provisioning failed at the Data Custodian";

	private static final String CLIENT_NOT_PROVISIONED = "Client access token provisioning failed at the Data Custodian";

	private static final String REFRESH_NOT_RECORDED = "The Data Custodian could not record the refreshed access token";

	private static final String INCOMPLETE_CLIENT_AUTHORIZATION =
			"The Data Custodian returned an incomplete client access token Authorization";

	private final DataCustodianBackchannelClient backchannelClient;

	/** #429: removes the authorization of a refresh the DC refused with its own {@code 404}. */
	private final GrantContextEnrichingAuthorizationService authorizationService;

	@Override
	public void customize(OAuth2TokenClaimsContext context) {
		if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
			return;
		}
		if (AuthorizationGrantType.CLIENT_CREDENTIALS.equals(context.getAuthorizationGrantType())) {
			// Before the authorization check: in Spring Authorization Server 7.2 a client_credentials token
			// context carries no OAuth2Authorization (its record is saved only after the token is generated).
			customizeClientAccessToken(context);
			return;
		}
		OAuth2Authorization authorization = context.getAuthorization();
		if (authorization == null) {
			return;
		}

		AuthorizationGrantType grantType = context.getAuthorizationGrantType();
		if (AuthorizationGrantType.REFRESH_TOKEN.equals(grantType)) {
			customizeRefresh(context, authorization);
			return;
		}
		if (!AuthorizationGrantType.AUTHORIZATION_CODE.equals(grantType)) {
			// Any other grant: no customer consent, nothing to provision here.
			return;
		}

		String grantedScope = authorization.getAttribute(
				GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE);
		if (grantedScope == null || grantedScope.isBlank()) {
			log.debug("No ESPI grant context on authorization id={}; skipping back-channel call",
					authorization.getId());
			return;
		}

		String retailCustomerId = authorization.getAttribute(
				GrantContextEnrichingAuthorizationService.ATTR_RETAIL_CUSTOMER_ID);
		String correlationId = authorization.getAttribute(
				GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID);
		String selectedUpsSerialized = authorization.getAttribute(
				GrantContextEnrichingAuthorizationService.ATTR_SELECTED_USAGE_POINT_IDS);

		String clientId = context.getRegisteredClient().getClientId();

		// #429: a customer grant needs a client that can refresh (also refused at the authorization request); an
		// older authorization or a client changed since then is stopped here, before anything reaches the DC.
		if (!RefreshTokenRequiredPolicy.isRegisteredForRefreshToken(context.getRegisteredClient())) {
			log.warn("Code exchange refused: client={} is not registered for refresh_token", clientId);
			throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT,
					"A customer grant requires a client registered for the refresh_token grant type", null));
		}

		// #415: a customer grant without a term fails closed, before the Data Custodian is called. "No end"
		// (duration 0) is a term; "no term" is not.
		Optional<GrantTerm> grantTerm = GrantTerm.from(authorization);
		if (grantTerm.isEmpty()) {
			log.error("Grant has no term at code exchange for client={}, authorization id={}; not provisioning",
					clientId, authorization.getId());
			throw serverError(NO_TERM);
		}
		GrantTerm term = grantTerm.get();
		Instant expiresAt = capAtTermEnd(context, term);

		List<UUID> selectedUps = GrantContextEnrichingAuthorizationService
				.parseUuids(selectedUpsSerialized);

		BackchannelRequest request = new BackchannelRequest(
				correlationId,
				clientId,
				grantedScope,
				retailCustomerId,
				selectedUps,
				new BackchannelRequest.AuthorizedPeriod(term.start().getEpochSecond(), term.durationSeconds()),
				expiresAt);

		BackchannelResponse response;
		try {
			response = backchannelClient.provision(request);
		} catch (DataCustodianBackchannelException e) {
			// The DC's status and body stay out of the OAuth2 error and out of every line above DEBUG.
			log.debug("DC back-channel provisioning failure detail for client={}, correlation_id={}: {}",
					clientId, correlationId, e.getMessage());
			log.error("DC back-channel failed at token mint for client={}", clientId);
			throw new OAuth2AuthenticationException(
					new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR, NOT_PROVISIONED, null), e);
		} catch (RuntimeException e) {
			throw unexpectedFailure("subscriptions", NOT_PROVISIONED, clientId, e);
		}

		if (grantsCustomerResources(grantedScope) && isBlank(response.customerResourceUri())) {
			// ESPI: every access token whose scope includes FB_51 carries customerResourceURI. Without it the
			// Third Party cannot locate the customer resources it was granted, so issue no token at all.
			log.error("DC back-channel returned no customerResourceURI for an FB_51 grant, client={}, authorization id={}",
					clientId, authorization.getId());
			throw new OAuth2AuthenticationException(
					new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR,
							"The Data Custodian returned no customerResourceURI for a scope that includes FB_51", null));
		}

		writeClaims(context, response);
	}

	/**
	 * A {@code refresh_token} grant (#202, #415). A refresh continues the SAME ESPI Authorization: it never
	 * re-provisions (that would create another Authorization/Subscription at the DC) but carries the URI claims over
	 * from the access token being replaced, so the refresh response and introspection stay consistent.
	 *
	 * <p>For a customer grant ({@code granted_scope} present) the checks run in this order, each failing closed
	 * before any claim is written: no term &rarr; {@code invalid_grant}; the term ended at or before now &rarr;
	 * {@code invalid_grant}; then {@code exp} is capped at the term end and the DC is told the new expiry
	 * ({@code token-refreshed}); the DC's own {@code 404} (it no longer has the grant) &rarr; {@code invalid_grant},
	 * and the AS authorization is removed (#429); any other failure of the call, the client's own exception or not
	 * (#439) &rarr; {@code server_error}, the authorization kept. Only then are the URI claims copied. A refresh with no
	 * customer grant context only copies the claims, capped when it has a term.</p>
	 */
	private void customizeRefresh(OAuth2TokenClaimsContext context, OAuth2Authorization authorization) {
		String grantedScope = authorization.getAttribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE);
		if (grantedScope == null || grantedScope.isBlank()) {
			copyClaimsFromPreviousAccessToken(context, authorization);
			GrantTerm.from(authorization).ifPresent(term -> capAtTermEnd(context, term));
			return;
		}

		String clientId = context.getRegisteredClient().getClientId();
		Optional<GrantTerm> grantTerm = GrantTerm.from(authorization);
		if (grantTerm.isEmpty()) {
			log.error("Refresh refused: the customer grant has no term, client={}", clientId);
			throw invalidGrant();
		}
		GrantTerm term = grantTerm.get();
		Instant issuedAt = context.getClaims().build().getIssuedAt();
		Instant now = issuedAt != null ? issuedAt : Instant.now();
		if (term.end().filter(end -> !now.isBefore(end)).isPresent()) {
			log.info("Refresh refused: the grant's term has ended, client={}", clientId);
			throw invalidGrant();
		}

		String correlationId = authorization.getAttribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID);
		if (isBlank(correlationId)) {
			log.error("Refresh refused: the customer grant has no correlation id, client={}", clientId);
			throw serverError(REFRESH_NOT_RECORDED);
		}

		Instant expiresAt = capAtTermEnd(context, term);
		try {
			backchannelClient.tokenRefreshed(new TokenRefreshedBackchannelRequest(correlationId, expiresAt));
		} catch (DataCustodianBackchannelException e) {
			// The DC's status and body stay out of the OAuth2 error and out of every line above DEBUG.
			log.debug("DC back-channel token-refreshed failure detail for client={}, correlation_id={}: {}",
					clientId, correlationId, e.getMessage());
			if (e.isGrantEnded()) {
				log.info("Refresh refused: the Data Custodian no longer has the grant, client={}", clientId);
				removeRefusedAuthorization(authorization.getId(), clientId);
				throw invalidGrant(e);
			}
			log.error("DC back-channel failed at refresh for client={}", clientId);
			throw new OAuth2AuthenticationException(
					new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR, REFRESH_NOT_RECORDED, null), e);
		} catch (RuntimeException e) {
			throw unexpectedFailure("token-refreshed", REFRESH_NOT_RECORDED, clientId, e);
		}
		copyClaimsFromPreviousAccessToken(context, authorization);
	}

	/**
	 * #439: a back-channel call failed with an exception the client did not wrap. The same {@code server_error} as the
	 * client's own exception, never a bare 500. The failure's message can quote the request (a correlation id or a grant
	 * key), so above DEBUG only its class is logged.
	 */
	private static OAuth2AuthenticationException unexpectedFailure(String call, String description, String clientId,
			RuntimeException failure) {
		log.debug("Unexpected DC back-channel {} failure detail for client={}", call, clientId, failure);
		log.warn("Token request refused: unexpected DC back-channel {} failure ({}), client={}", call,
				failure.getClass().getSimpleName(), clientId);
		return new OAuth2AuthenticationException(
				new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR, description, null), failure);
	}

	/**
	 * #429 §6: the DC refused a refresh with its own {@code 404}, so the AS ends its authorization too: the refused
	 * refresh token stops working, and its retries stop reaching the DC. The stored authorization is read back by id
	 * and removed with {@link GrantRevocationReason#REFRESH_REFUSED} (the row it queues is harmless: the DC answers its
	 * {@code 404} and the row is deleted). Already gone, nothing to do; a failed removal is logged and the refresh is
	 * refused all the same.
	 */
	private void removeRefusedAuthorization(String authorizationId, String clientId) {
		try {
			OAuth2Authorization stored = authorizationService.findById(authorizationId);
			if (stored != null) {
				authorizationService.remove(stored, GrantRevocationReason.REFRESH_REFUSED);
			}
		} catch (RuntimeException removeFailure) {
			// Its message (a database error can quote the correlation id) at DEBUG only
			log.debug("Removal failure detail for authorization id={}", authorizationId, removeFailure);
			log.error("Could not remove authorization id={} after the Data Custodian refused its refresh ({}), client={}",
					authorizationId, removeFailure.getClass().getSimpleName(), clientId);
		}
	}

	private static OAuth2AuthenticationException invalidGrant() {
		return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT, REFRESH_REFUSED, null));
	}

	private static OAuth2AuthenticationException invalidGrant(Throwable cause) {
		return new OAuth2AuthenticationException(
				new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT, REFRESH_REFUSED, null), cause);
	}

	/**
	 * A Third Party client access token (#202): when the token's authorized scopes hold exactly one of
	 * {@code FB=34_35}, {@code FB=66_67}, {@code FB=34_35_66_67}, record a new DC Authorization and Bulk
	 * Subscription(s) for it and write the URIs the scope calls for. Any other client_credentials token
	 * ({@code ThirdParty_Admin_Access}, {@code FB=36_40}, ...) gets no call and no ESPI claims.
	 */
	private void customizeClientAccessToken(OAuth2TokenClaimsContext context) {
		Optional<String> clientAccessTokenScope =
				EspiGrantScopePolicy.clientAccessTokenScope(context.getAuthorizedScopes());
		if (clientAccessTokenScope.isEmpty()) {
			return;
		}
		String scope = clientAccessTokenScope.get();
		String clientId = context.getRegisteredClient().getClientId();
		Instant expiresAt = context.getClaims().build().getExpiresAt();
		if (expiresAt == null) {
			log.error("Client access token for client={}, scope={} has no expiry; not provisioning", clientId, scope);
			throw serverError(NO_CLIENT_ACCESS_TOKEN_EXPIRY);
		}
		// The one random UUID in ESPI id handling, and not a resource id: the key of this token issuance, which
		// the DC turns into its v5 Authorization id (authorizationId(grantKey)), as the correlation id does for
		// authorization_code. Spring Authorization Server assigns its own record id only after the token is
		// generated, so a new key is made per issuance. Never logged above DEBUG, never in the token response.
		String grantKey = UUID.randomUUID().toString();
		log.debug("Client access token for client={}, scope={}: grant_key={}", clientId, scope, grantKey);

		ClientAuthorizationBackchannelResponse response;
		try {
			response = backchannelClient.provisionClient(
					new ClientAuthorizationBackchannelRequest(grantKey, clientId, scope, expiresAt));
		} catch (DataCustodianBackchannelException e) {
			// The DC's status and body stay out of the OAuth2 error and out of the ERROR line.
			log.error("DC back-channel failed at client access token mint for client={}, scope={}", clientId, scope);
			log.debug("DC back-channel failure detail for client={}: {}", clientId, e.getMessage());
			throw new OAuth2AuthenticationException(
					new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR, CLIENT_NOT_PROVISIONED, null), e);
		} catch (RuntimeException e) {
			throw unexpectedFailure("client-authorizations", CLIENT_NOT_PROVISIONED, clientId, e);
		}

		boolean energyBulk = EspiGrantScopePolicy.energyBulk(scope);
		boolean retailCustomerBulk = EspiGrantScopePolicy.retailCustomerBulk(scope);
		if (isBlank(response.authorizationUri())
				|| (energyBulk && isBlank(response.resourceUri()))
				|| (retailCustomerBulk && isBlank(response.customerResourceUri()))) {
			// The Third Party could not find its Authorization or Bulk data, so issue no token at all.
			log.error("DC back-channel returned an incomplete client authorization for client={}, scope={}",
					clientId, scope);
			throw serverError(INCOMPLETE_CLIENT_AUTHORIZATION);
		}

		// Only the URIs the scope calls for, even if the DC returned another.
		var claims = context.getClaims();
		claims.claim(CLAIM_AUTHORIZATION_URI, response.authorizationUri());
		if (energyBulk) {
			claims.claim(CLAIM_RESOURCE_URI, response.resourceUri());
		}
		if (retailCustomerBulk) {
			claims.claim(CLAIM_CUSTOMER_RESOURCE_URI, response.customerResourceUri());
		}
	}

	/**
	 * #415: sets the access token's {@code exp} to the earlier of its own expiry and the end of the term, and
	 * returns it. Fails closed with {@code server_error} when the token has no expiry, or when the term ended at
	 * or before the token's issue (Spring could not build such a token, and it would be useless).
	 */
	private static Instant capAtTermEnd(OAuth2TokenClaimsContext context, GrantTerm term) {
		var claims = context.getClaims();
		OAuth2TokenClaimsSet current = claims.build();
		Instant expiresAt = current.getExpiresAt();
		if (expiresAt == null) {
			log.error("Customer access token for client={} has no expiry", context.getRegisteredClient().getClientId());
			throw serverError(NO_ACCESS_TOKEN_EXPIRY);
		}
		Instant capped = term.cap(expiresAt);
		Instant issuedAt = current.getIssuedAt();
		if (issuedAt != null && !capped.isAfter(issuedAt)) {
			log.error("Grant term has ended before the access token for client={}",
					context.getRegisteredClient().getClientId());
			throw serverError(TERM_ENDED);
		}
		claims.expiresAt(capped);
		return capped;
	}

	private static OAuth2AuthenticationException serverError(String description) {
		return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR, description, null));
	}

	/** Function Block 51 (customer resources) is granted when any of the space-separated scopes names it. */
	static boolean grantsCustomerResources(String grantedScope) {
		return Arrays.stream(grantedScope.trim().split("\\s+"))
				.map(EspiGrantScopePolicy::functionBlocks)
				.anyMatch(fbs -> fbs.map(set -> set.contains(CUSTOMER_FUNCTION_BLOCK)).orElse(false));
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}

	private static void copyClaimsFromPreviousAccessToken(OAuth2TokenClaimsContext context,
														  OAuth2Authorization authorization) {
		OAuth2Authorization.Token<OAuth2AccessToken> previous = authorization.getAccessToken();
		Map<String, Object> previousClaims = previous != null ? previous.getClaims() : null;
		if (previousClaims == null) {
			log.debug("Refresh on authorization id={} has no prior access-token claims to carry over",
					authorization.getId());
			return;
		}
		var claims = context.getClaims();
		for (String name : ESPI_URI_CLAIMS) {
			Object value = previousClaims.get(name);
			if (value != null) {
				claims.claim(name, value);
			}
		}
	}

	private static void writeClaims(OAuth2TokenClaimsContext context, BackchannelResponse response) {
		// ESPI 4.0 (REQ.21) token-response / introspection augmentation carries ONLY the three canonical
		// URIs — resourceURI, authorizationURI, customerResourceURI. The bare *_id fields were
		// non-standard duplicates of the ids already embedded in those URIs (and customer_subscription_id
		// was mislabeled); consumers parse ids from the URIs via EspiBatchUri instead. Removed per #160.
		var claims = context.getClaims();
		if (response.resourceUri() != null) {
			claims.claim(CLAIM_RESOURCE_URI, response.resourceUri());
		}
		if (response.authorizationUri() != null) {
			claims.claim(CLAIM_AUTHORIZATION_URI, response.authorizationUri());
		}
		if (response.customerResourceUri() != null) {
			claims.claim(CLAIM_CUSTOMER_RESOURCE_URI, response.customerResourceUri());
		}
	}
}
