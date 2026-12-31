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

import org.greenbuttonalliance.espi.authserver.service.GrantBackchannelTokenCustomizer;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.OAuth2ClientMetadataClaimNames;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The client information response of RFC 7591 §3.2.1 (#251), as JSON values. */
public final class ClientInformation {

	/** The registration endpoint; a client's own URL is below it. */
	public static final String REGISTRATION_ENDPOINT = "/oauth2/register";

	private ClientInformation() {
	}

	/**
	 * Every member but {@code client_secret} and {@code registration_access_token}, which the caller adds when it has
	 * them.
	 *
	 * @param client      the client as stored, so that every response has the same {@code client_id_issued_at}
	 * @param resourceUri the URI of the client's ApplicationInformation at the Data Custodian
	 */
	public static Map<String, Object> of(RegisteredClient client, EspiRegistrationMetadata metadata, String issuer,
										 String resourceUri) {
		Map<String, Object> members = new LinkedHashMap<>();
		members.put(OAuth2ClientMetadataClaimNames.CLIENT_ID, client.getClientId());
		members.put(OAuth2ClientMetadataClaimNames.CLIENT_ID_ISSUED_AT, client.getClientIdIssuedAt().getEpochSecond());
		members.put(OAuth2ClientMetadataClaimNames.CLIENT_SECRET_EXPIRES_AT,
				client.getClientSecretExpiresAt() == null ? 0L : client.getClientSecretExpiresAt().getEpochSecond());
		members.putAll(metadata.toClaims());
		members.put(OAuth2ClientMetadataClaimNames.REDIRECT_URIS, List.copyOf(client.getRedirectUris()));
		members.put(OAuth2ClientMetadataClaimNames.GRANT_TYPES,
				client.getAuthorizationGrantTypes().stream().map(AuthorizationGrantType::getValue).toList());
		members.put(OAuth2ClientMetadataClaimNames.RESPONSE_TYPES, List.of("code"));
		members.put(OAuth2ClientMetadataClaimNames.TOKEN_ENDPOINT_AUTH_METHOD,
				ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue());
		members.put(OAuth2ClientMetadataClaimNames.SCOPE, String.join(" ", client.getScopes()));
		if (client.getClientSettings().getJwkSetUrl() != null) {
			members.put(OAuth2ClientMetadataClaimNames.JWKS_URI, client.getClientSettings().getJwkSetUrl());
		}
		members.put("registration_client_uri", UriComponentsBuilder.fromUriString(issuer).path(REGISTRATION_ENDPOINT)
				.pathSegment(client.getClientId()).build().toUriString());
		members.put(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI, resourceUri);
		return members;
	}
}
