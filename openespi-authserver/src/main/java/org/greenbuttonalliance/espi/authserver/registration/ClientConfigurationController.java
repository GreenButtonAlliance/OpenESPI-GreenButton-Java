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

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.authserver.grant.EspiGrantScopePolicy;
import org.greenbuttonalliance.espi.authserver.repository.RegistrationMetadataDao;
import org.greenbuttonalliance.espi.authserver.service.GrantBackchannelTokenCustomizer;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@code GET /oauth2/register/{client_id}} (RFC 7592 section 2.1, #251): a client reads its own registration with its
 * registration access token. {@code PUT} and {@code DELETE} are issue #451, so every other method is 405.
 *
 * <p>The answer omits {@code client_secret}, of which the AS keeps only a hash. A refusal for another client's id,
 * an unknown id or a token of another kind is one fixed answer, which tells nothing about which ids exist.</p>
 */
@Slf4j
@RestController
@RequestMapping(ClientInformation.REGISTRATION_ENDPOINT + "/{clientId}")
public class ClientConfigurationController {

	private static final String NOT_ALLOWED_FOR_THIS_TOKEN =
			"{\"error\":\"access_denied\",\"error_description\":\"This token does not give access to this client.\"}";
	private static final String INVALID_TOKEN_CHALLENGE = "Bearer error=\"invalid_token\"";

	private final OAuth2AuthorizationService authorizations;
	private final RegisteredClientRepository clients;
	private final RegistrationMetadataDao metadata;
	private final String issuer;

	public ClientConfigurationController(OAuth2AuthorizationService authorizations, RegisteredClientRepository clients,
			RegistrationMetadataDao metadata, AuthorizationServerSettings settings) {
		this.authorizations = authorizations;
		this.clients = clients;
		this.metadata = metadata;
		this.issuer = settings.getIssuer();
	}

	/** Every method, so that Spring answers none of them (HEAD and OPTIONS) on its own. */
	@RequestMapping(method = { RequestMethod.GET, RequestMethod.HEAD, RequestMethod.POST, RequestMethod.PUT,
			RequestMethod.PATCH, RequestMethod.DELETE, RequestMethod.OPTIONS, RequestMethod.TRACE })
	public ResponseEntity<?> handle(HttpServletRequest request, @PathVariable String clientId,
			BearerTokenAuthentication authentication) {
		if (!HttpMethod.GET.matches(request.getMethod())) {
			return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "GET").build();
		}
		String presented = authentication.getToken().getTokenValue();
		OAuth2Authorization authorization = authorizations.findByToken(presented, OAuth2TokenType.ACCESS_TOKEN);
		RegisteredClient tokenClient = authorization == null ? null
				: clients.findById(authorization.getRegisteredClientId());
		if (tokenClient == null) {
			return invalidToken();
		}
		if (!isRegistrationToken(authorization) || !tokenClient.getClientId().equals(clientId)) {
			return ResponseEntity.status(HttpStatus.FORBIDDEN).cacheControl(CacheControl.noStore())
					.contentType(MediaType.APPLICATION_JSON).body(NOT_ALLOWED_FOR_THIS_TOKEN);
		}
		OAuth2AccessToken token = authorization.getAccessToken().getToken();
		Object resourceUri = authorization.getAccessToken().getClaims() == null ? null
				: authorization.getAccessToken().getClaims().get(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI);
		Optional<EspiRegistrationMetadata> stored = metadata.find(tokenClient.getClientId());
		if (stored.isEmpty() || resourceUri == null) {
			log.warn("Registration read refused: client {} has no stored registration or its token has no resourceURI",
					tokenClient.getClientId());
			return invalidToken();
		}
		Map<String, Object> information = new LinkedHashMap<>(
				ClientInformation.of(tokenClient, stored.get(), issuer, resourceUri.toString()));
		information.put("registration_access_token", token.getTokenValue());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
				.body(information);
	}

	private static boolean isRegistrationToken(OAuth2Authorization authorization) {
		return authorization.getAuthorizedScopes().equals(Set.of(EspiGrantScopePolicy.REGISTRATION_RENEWAL_SCOPE));
	}

	/** The client or its record is gone, or the token was revoked after it was accepted. */
	private static ResponseEntity<Void> invalidToken() {
		return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header(HttpHeaders.WWW_AUTHENTICATE, INVALID_TOKEN_CHALLENGE)
				.build();
	}
}
