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

import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.authserver.backchannel.ApplicationInformationBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.repository.RegistrationMetadataDao;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2ClientMetadataClaimNames;
import org.springframework.security.oauth2.server.authorization.OAuth2ClientRegistration;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientRegistrationAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenSingleUseRegistry;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken;
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Registers a Third Party (#251) in one transaction: Spring's provider saves the client and spends the initial access
 * token, then this one stores the ESPI metadata, issues the registration access token (unless withheld) and has the
 * Data Custodian record the client. Any failure rolls all of it back, so the Third Party can try again with the same
 * initial token.
 *
 * <p>The transaction begins by locking the initial token's stored authorization, so that a second registration with
 * the same token is refused at any AS instance, not only at the one whose registry holds the claim.</p>
 *
 * <p>Accepted: a DC that recorded the client although its answer was lost, or the commit failed, keeps a record of a
 * client that does not exist.</p>
 */
@Slf4j
public class EspiClientRegistrationProvider implements AuthenticationProvider {

	private static final String NOT_REGISTERED = "The registration could not be completed. Try again later.";

	private final AuthenticationProvider spring;
	private final OAuth2TokenSingleUseRegistry singleUseRegistry;
	private final InitialTokenLock initialTokens;
	private final TransactionOperations transaction;
	private final RegisteredClientRepository clients;
	private final RegistrationMetadataDao metadataDao;
	private final RegistrationAccessTokenIssuer tokenIssuer;
	private final DataCustodianBackchannelClient dataCustodian;
	private final String issuer;
	private final boolean returnToken;

	/**
	 * @param spring            Spring's registration provider, which must use {@code singleUseRegistry}
	 * @param singleUseRegistry holds the claims on initial tokens in memory, where a rollback does not reach them
	 * @param transaction       on the {@code DataSource} of every store used here
	 * @param returnToken       whether a registration returns a registration access token
	 */
	public EspiClientRegistrationProvider(AuthenticationProvider spring,
			OAuth2TokenSingleUseRegistry singleUseRegistry, InitialTokenLock initialTokens,
			TransactionOperations transaction, RegisteredClientRepository clients, RegistrationMetadataDao metadataDao,
			RegistrationAccessTokenIssuer tokenIssuer, DataCustodianBackchannelClient dataCustodian, String issuer,
			boolean returnToken) {
		this.spring = spring;
		this.singleUseRegistry = singleUseRegistry;
		this.initialTokens = initialTokens;
		this.transaction = transaction;
		this.clients = clients;
		this.metadataDao = metadataDao;
		this.tokenIssuer = tokenIssuer;
		this.dataCustodian = dataCustodian;
		this.issuer = issuer;
		this.returnToken = returnToken;
	}

	@Override
	public Authentication authenticate(Authentication authentication) {
		var request = (OAuth2ClientRegistrationAuthenticationToken) authentication;
		OAuth2Token initial = initialToken(request);
		boolean[] claimed = {false};
		try {
			String authorizationId = Optional.ofNullable(initial).map(OAuth2Token::getTokenValue)
					.flatMap(initialTokens::authorizationId)
					.orElseThrow(EspiClientRegistrationProvider::invalidToken);
			return transaction.execute(status -> {
				try {
					if (!initialTokens.tryLock(authorizationId)) {
						throw invalidToken(); // another registration is using it, at this AS instance or another
					}
					var registered = (OAuth2ClientRegistrationAuthenticationToken) spring.authenticate(request);
					// Only now is the claim ours: if Spring refused, another request may hold it, and releasing
					// that claim would let the initial token be used twice.
					claimed[0] = true;
					return recordAndRespond(request.getClientRegistration(), registered);
				} catch (RuntimeException e) {
					// Here too, not only outside: if the rollback fails, Spring logs what caused it at ERROR
					throw withoutDetail(e);
				}
			});
		} catch (RuntimeException e) { // a failed commit included
			if (claimed[0]) {
				singleUseRegistry.release(initial); // after the rollback, which makes the token active again
			}
			throw withoutDetail(e);
		}
	}

	@Override
	public boolean supports(Class<?> authentication) {
		return OAuth2ClientRegistrationAuthenticationToken.class.isAssignableFrom(authentication);
	}

	private OAuth2ClientRegistrationAuthenticationToken recordAndRespond(OAuth2ClientRegistration request,
			OAuth2ClientRegistrationAuthenticationToken registered) {
		String clientSecret = registered.getClientRegistration().getClientSecret(); // readable only here
		RegisteredClient client = clients.findByClientId(registered.getClientRegistration().getClientId());
		// Spring's provider has already applied the https rule, in the request validator
		EspiRegistrationMetadata metadata = EspiRegistrationMetadata.from(request.getClaims(), false);
		metadataDao.insert(client.getClientId(), metadata);

		OAuth2Authorization registration = returnToken ? tokenIssuer.issue(client) : null;
		String resourceUri = recordAtTheDataCustodian(client, clientSecret, metadata, registration);

		Map<String, Object> members = ClientInformation.of(client, metadata, issuer, resourceUri);
		members.put(OAuth2ClientMetadataClaimNames.CLIENT_SECRET, clientSecret);
		if (registration != null) {
			tokenIssuer.saveResourceUri(registration, resourceUri);
			members.put("registration_access_token", registration.getAccessToken().getToken().getTokenValue());
		}
		var response = new OAuth2ClientRegistrationAuthenticationToken((Authentication) registered.getPrincipal(),
				registration(members, client));
		response.setDetails(registered.getDetails());
		return response;
	}

	private String recordAtTheDataCustodian(RegisteredClient client, String clientSecret,
			EspiRegistrationMetadata metadata, OAuth2Authorization registration) {
		try {
			return dataCustodian.registerApplication(request(client, clientSecret, metadata, registration))
					.applicationInformationUri();
		} catch (RuntimeException e) {
			log.debug("DC back-channel application-information failure detail for client={}: {}", client.getClientId(),
					e.getMessage());
			log.error("DC back-channel failed at registration of client={} ({})", client.getClientId(),
					e.getClass().getSimpleName());
			throw serverError();
		}
	}

	private static ApplicationInformationBackchannelRequest request(RegisteredClient client, String clientSecret,
			EspiRegistrationMetadata metadata, OAuth2Authorization registration) {
		return new ApplicationInformationBackchannelRequest(client.getClientId(), clientSecret,
				client.getClientIdIssuedAt().getEpochSecond(), metadata.clientName(),
				List.copyOf(client.getRedirectUris()),
				client.getAuthorizationGrantTypes().stream().map(AuthorizationGrantType::getValue).toList(),
				List.copyOf(client.getScopes()), metadata.softwareId(), metadata.softwareVersion(),
				metadata.thirdPartyNotifyUri(), metadata.clientUri(), metadata.logoUri(), metadata.tosUri(),
				metadata.policyUri(), metadata.contacts(), metadata.applicationDescription(),
				metadata.applicationStatus(), metadata.applicationType(), metadata.applicationUse(), metadata.phone(),
				metadata.userPortalScreenUri(), registration == null ? null : registration(registration));
	}

	private static ApplicationInformationBackchannelRequest.Registration registration(OAuth2Authorization registration) {
		OAuth2AccessToken token = registration.getAccessToken().getToken();
		// a new grant key per token, as GrantBackchannelTokenCustomizer makes it
		return new ApplicationInformationBackchannelRequest.Registration(UUID.randomUUID().toString(),
				token.getTokenValue(), token.getExpiresAt());
	}

	/** The response as Spring's endpoint filter takes it: it writes these three members as JSON values itself. */
	private static OAuth2ClientRegistration registration(Map<String, Object> members, RegisteredClient client) {
		members.put(OAuth2ClientMetadataClaimNames.CLIENT_ID_ISSUED_AT, client.getClientIdIssuedAt());
		members.put(OAuth2ClientMetadataClaimNames.SCOPE, List.copyOf(client.getScopes()));
		if (client.getClientSecretExpiresAt() != null) {
			members.put(OAuth2ClientMetadataClaimNames.CLIENT_SECRET_EXPIRES_AT, client.getClientSecretExpiresAt());
		} else {
			members.remove(OAuth2ClientMetadataClaimNames.CLIENT_SECRET_EXPIRES_AT); // written as 0
		}
		return OAuth2ClientRegistration.withClaims(members).build();
	}

	/** The initial access token the request presents, or {@code null}, which Spring's provider refuses. */
	private static OAuth2Token initialToken(OAuth2ClientRegistrationAuthenticationToken request) {
		return request.getPrincipal() instanceof AbstractOAuth2TokenAuthenticationToken<?> bearer
				? bearer.getToken() : null;
	}

	/**
	 * An OAuth2 error as it is; any other failure, whose text can quote a database row, as {@link #serverError()} with
	 * the detail at DEBUG only.
	 */
	private static OAuth2AuthenticationException withoutDetail(RuntimeException failure) {
		if (failure instanceof OAuth2AuthenticationException oauth) {
			return oauth;
		}
		log.debug("Client registration failure detail", failure);
		log.error("Client registration failed ({})", failure.getClass().getSimpleName());
		return serverError();
	}

	/** As Spring's provider refuses an initial token that is spent or claimed. */
	private static OAuth2AuthenticationException invalidToken() {
		return new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_TOKEN);
	}

	/** Without a cause, which Spring would log at ERROR if the rollback failed. */
	private static OAuth2AuthenticationException serverError() {
		return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR, NOT_REGISTERED, null));
	}
}
