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

import org.greenbuttonalliance.espi.authserver.grant.EspiGrantScopePolicy;
import org.greenbuttonalliance.espi.authserver.service.GrantBackchannelTokenCustomizer;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.context.AuthorizationServerContext;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Issues a new client's registration access token (#251): the token, and the stored authorization, that the token
 * endpoint would issue for {@code client_credentials} with scope {@code FB=36_40}.
 */
public class RegistrationAccessTokenIssuer {

	private final OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator;
	private final OAuth2AuthorizationService authorizationService;
	private final AuthorizationServerContext serverContext;

	public RegistrationAccessTokenIssuer(OAuth2TokenGenerator<? extends OAuth2Token> tokenGenerator,
			OAuth2AuthorizationService authorizationService, AuthorizationServerSettings settings) {
		this.tokenGenerator = tokenGenerator;
		this.authorizationService = authorizationService;
		this.serverContext = new SettingsContext(settings);
	}

	/** Issues the token and saves its authorization, in the caller's transaction. */
	public OAuth2Authorization issue(RegisteredClient client) {
		OAuth2ClientAuthenticationToken principal = new OAuth2ClientAuthenticationToken(client,
				ClientAuthenticationMethod.CLIENT_SECRET_BASIC, null);
		Set<String> scopes = new LinkedHashSet<>(List.of(EspiGrantScopePolicy.REGISTRATION_RENEWAL_SCOPE));
		OAuth2Token generated = tokenGenerator.generate(DefaultOAuth2TokenContext.builder()
				.registeredClient(client)
				.principal(principal)
				.authorizationServerContext(serverContext)
				.authorizedScopes(scopes)
				.tokenType(OAuth2TokenType.ACCESS_TOKEN)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.build());
		if (!(generated instanceof ClaimAccessor claims)) {
			throw new IllegalStateException("No registration access token was generated");
		}
		OAuth2AccessToken token = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, generated.getTokenValue(),
				generated.getIssuedAt(), generated.getExpiresAt(), scopes);
		OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(client)
				.principalName(principal.getName())
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.authorizedScopes(scopes)
				.token(token, metadata -> {
					// what Spring's client credentials provider stores; introspection reads the claims
					metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claims.getClaims());
					metadata.put(OAuth2Authorization.Token.INVALIDATED_METADATA_NAME, false);
					metadata.put(OAuth2TokenFormat.class.getName(),
							client.getTokenSettings().getAccessTokenFormat().getValue());
				})
				.build();
		authorizationService.save(authorization);
		return authorization;
	}

	/** Saves the ApplicationInformation URI as the token's {@code resourceURI} claim. */
	void saveResourceUri(OAuth2Authorization authorization, String resourceUri) {
		saveClaims(authorizationService, authorization,
				Map.of(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI, resourceUri));
	}

	/** Saves the authorization with these claims added to its access token's. */
	static void saveClaims(OAuth2AuthorizationService authorizations, OAuth2Authorization authorization,
			Map<String, Object> added) {
		OAuth2Authorization.Token<OAuth2AccessToken> token = authorization.getAccessToken();
		Map<String, Object> claims = new LinkedHashMap<>(token.getClaims());
		claims.putAll(added);
		authorizations.save(OAuth2Authorization.from(authorization)
				.token(token.getToken(),
						metadata -> metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, claims))
				.build());
	}

	/** Spring sets a context only on its own endpoints' filter chain; the registration has a chain of its own. */
	private record SettingsContext(AuthorizationServerSettings settings) implements AuthorizationServerContext {

		@Override
		public String getIssuer() {
			return settings.getIssuer();
		}

		@Override
		public AuthorizationServerSettings getAuthorizationServerSettings() {
			return settings;
		}
	}
}
