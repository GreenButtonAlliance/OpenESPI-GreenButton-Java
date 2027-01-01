/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.registration;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.authserver.backchannel.ApplicationInformationBackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.RegistrationTokenBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.greenbuttonalliance.espi.authserver.service.GrantBackchannelTokenCustomizer;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.transaction.support.TransactionOperations;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Makes the registration access token the token endpoint has just issued ({@code FB=36_40}, #251) the client's only
 * one, at the Data Custodian and here.
 *
 * <p>Spring saves each new token before this runs, so two overlapping requests can both have one stored. The lock on
 * the client's row lets one renewal run at a time, at any AS instance: the first removes the other's token, and the
 * other then finds its own gone and is refused. Without that check each would remove the other's.</p>
 *
 * <p>After any other failure the new token is removed and the former one keeps working. Accepted: a DC that stored the
 * new token although its answer was lost, or the commit failed, shows a token that does not work until the next
 * renewal.</p>
 */
@Slf4j
@RequiredArgsConstructor
public class RegistrationTokenRenewal {

	private static final String NOT_RENEWED = "The registration access token could not be renewed. Try again later.";

	/** On the {@code DataSource} of {@link #clients} and {@link #authorizations}. */
	private final TransactionOperations transaction;
	private final RegisteredClientAdminDao clients;
	private final OAuth2AuthorizationService authorizations;
	private final DataCustodianBackchannelClient dataCustodian;

	/**
	 * Replaces the client's former registration access token. Must not run in a transaction.
	 *
	 * @param clientId      the OAuth2 {@code client_id} the token was issued to
	 * @param authorization the new token's, as stored; {@code null} if it is no longer stored
	 * @return {@code resourceURI} and {@code authorizationURI}, which are also saved as claims of the new token
	 * @throws OAuth2AuthenticationException {@code server_error} with a fixed description, on any failure
	 */
	public Map<String, Object> renew(String clientId, OAuth2Authorization authorization) {
		if (authorization == null) {
			throw noLongerStored(clientId);
		}
		Optional<Map<String, Object>> uris;
		try {
			uris = transaction.execute(status -> {
				try {
					return replaceFormerToken(clientId, authorization);
				} catch (RuntimeException e) {
					// Here too, not only outside: if the rollback fails, Spring logs what caused it at ERROR
					throw withoutDetail(clientId, authorization, e);
				}
			});
		} catch (RuntimeException e) { // a failed commit included
			OAuth2AuthenticationException refusal = withoutDetail(clientId, authorization, e);
			remove(authorization);
			throw refusal;
		}
		return uris.orElseThrow(() -> noLongerStored(clientId));
	}

	/** @return empty, with nothing changed, if the new token is no longer stored */
	private Optional<Map<String, Object>> replaceFormerToken(String clientId, OAuth2Authorization authorization) {
		Optional<String> registeredClientId = clients.lockByClientId(clientId);
		if (registeredClientId.isEmpty() || !clients.authorizationExists(authorization.getId())) {
			return Optional.empty();
		}
		OAuth2AccessToken token = authorization.getAccessToken().getToken();
		// a new grant key per token, as GrantBackchannelTokenCustomizer makes it
		ApplicationInformationBackchannelResponse recorded =
				dataCustodian.replaceRegistrationToken(new RegistrationTokenBackchannelRequest(clientId,
						UUID.randomUUID().toString(), token.getTokenValue(), token.getExpiresAt()));
		clients.deleteOtherRegistrationTokens(registeredClientId.get(), authorization.getId());

		Map<String, Object> uris = Map.of(
				GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI, recorded.applicationInformationUri(),
				GrantBackchannelTokenCustomizer.CLAIM_AUTHORIZATION_URI, recorded.authorizationUri());
		RegistrationAccessTokenIssuer.saveClaims(authorizations, authorization, uris);
		return Optional.of(uris);
	}

	private void remove(OAuth2Authorization authorization) {
		try {
			authorizations.remove(authorization);
		} catch (RuntimeException e) {
			// Refused all the same: the token is never sent, and the next renewal removes it
			log.debug("Removal failure detail for authorization id={}", authorization.getId(), e);
			log.error("Could not remove authorization id={} after the failed renewal", authorization.getId());
		}
	}

	/** {@link #serverError()}, with the detail, which can quote the DC or a database row, at DEBUG only. */
	private static OAuth2AuthenticationException withoutDetail(String clientId, OAuth2Authorization authorization,
			RuntimeException failure) {
		if (failure instanceof OAuth2AuthenticationException refusal) {
			return refusal; // made here, inside the transaction
		}
		log.debug("Renewal failure detail for authorization id={}", authorization.getId(), failure);
		log.warn("Registration access token of client={} not renewed, authorization id={} ({})", clientId,
				authorization.getId(), failure.getClass().getSimpleName());
		return serverError();
	}

	/** Another renewal, an administrator's revocation or the client's deletion has removed the new token. */
	private static OAuth2AuthenticationException noLongerStored(String clientId) {
		log.info("Registration access token of client={} not renewed: the new token is no longer stored", clientId);
		return serverError();
	}

	/** Without a cause, which Spring would log at ERROR if the rollback failed. */
	private static OAuth2AuthenticationException serverError() {
		return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR, NOT_RENEWED, null));
	}
}
