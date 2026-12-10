/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.service;

import org.greenbuttonalliance.espi.authserver.backchannel.BackchannelRequest;
import org.greenbuttonalliance.espi.authserver.backchannel.BackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.ClientAuthorizationBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.backchannel.ClientAuthorizationBackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenClaimsContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenClaimsSet;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit-level coverage of {@link GrantBackchannelTokenCustomizer}: skips correctly when there's no
 * ESPI grant context (e.g. {@code client_credentials} flow), forwards request fields verbatim to
 * the back-channel client, writes the response URIs as claims, and translates back-channel
 * failures into OAuth2 {@code server_error}.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("GrantBackchannelTokenCustomizer")
class GrantBackchannelTokenCustomizerTest {

	private static final UUID UP_1 = UUID.fromString("00000000-0000-5000-8000-000000000001");
	/** The retail customer of the grant context: a lowercase UUID v5 string (#368). */
	private static final String CUSTOMER = "89b48a80-4453-5af4-beec-f80e151886f9";
	private static final UUID UP_2 = UUID.fromString("00000000-0000-5000-8000-000000000002");
	private static final UUID AUTH_ID = UUID.fromString("11111111-1111-5111-8111-111111111111");
	private static final UUID RES_SUB_ID = UUID.fromString("22222222-2222-5222-8222-222222222222");
	private static final UUID CUST_SUB_ID = UUID.fromString("33333333-3333-5333-8333-333333333333");

	@Mock
	private DataCustodianBackchannelClient client;

	private GrantBackchannelTokenCustomizer customizer;

	@BeforeEach
	void setUp() {
		customizer = new GrantBackchannelTokenCustomizer(client);
	}

	@Test
	@DisplayName("with grant context: forwards to back-channel and writes URI claims")
	void withGrantContextWritesClaims() {
		OAuth2Authorization auth = authorizationWithGrantContext(
				"corr-9", CUSTOMER, "FB_1;FB_4_5",
				UP_1 + ";" + UP_2);

		when(client.provision(any())).thenReturn(new BackchannelResponse(
				AUTH_ID, RES_SUB_ID, CUST_SUB_ID,
				"https://dc.example/Subscription/" + RES_SUB_ID,
				"https://dc.example/Authorization/" + AUTH_ID,
				"https://dc.example/RetailCustomer/" + CUSTOMER + "/Customer/" + CUST_SUB_ID));

		OAuth2TokenClaimsContext ctx = buildContext(auth);
		customizer.customize(ctx);

		ArgumentCaptor<BackchannelRequest> cap = ArgumentCaptor.forClass(BackchannelRequest.class);
		verify(client).provision(cap.capture());
		BackchannelRequest sent = cap.getValue();
		assertThat(sent)
				.extracting(BackchannelRequest::correlationId,
						BackchannelRequest::clientId,
						BackchannelRequest::grantedScope,
						BackchannelRequest::retailCustomerId)
				.containsExactly("corr-9", "tp-1", "FB_1;FB_4_5", CUSTOMER);
		assertThat(sent.selectedUsagePointIds()).containsExactly(UP_1, UP_2);

		Map<String, Object> claims = ctx.getClaims().build().getClaims();
		assertThat(claims)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI,
						"https://dc.example/Subscription/" + RES_SUB_ID)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_AUTHORIZATION_URI,
						"https://dc.example/Authorization/" + AUTH_ID)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI,
						"https://dc.example/RetailCustomer/" + CUSTOMER + "/Customer/" + CUST_SUB_ID);
		// *_id claims removed in #160 — consumers parse ids from the canonical URIs (EspiBatchUri).
	}

	@Test
	@DisplayName("no grant context (e.g. client_credentials): no back-channel call, no claims added")
	void noGrantContextSkipsBackchannel() {
		OAuth2Authorization auth = blankAuthorization();

		OAuth2TokenClaimsContext ctx = buildContext(auth);
		customizer.customize(ctx);

		verify(client, never()).provision(any());
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKey(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI);
	}

	@Test
	@DisplayName("back-channel failure surfaces as OAuth2AuthenticationException(server_error)")
	void backchannelFailureSurfacesAsOAuth2Error() {
		OAuth2Authorization auth = authorizationWithGrantContext(
				"corr-fail", CUSTOMER, "FB_1", "");
		when(client.provision(any())).thenThrow(new DataCustodianBackchannelException("DC 503"));

		OAuth2TokenClaimsContext ctx = buildContext(auth);

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOf(OAuth2AuthenticationException.class)
				.satisfies(e -> {
					OAuth2AuthenticationException oauth = (OAuth2AuthenticationException) e;
					assertThat(oauth.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.SERVER_ERROR);
				});
	}

	@Test
	@DisplayName("response with only resource URI (PII-less grant): customer claim omitted")
	void piiLessGrantOmitsCustomerClaim() {
		OAuth2Authorization auth = authorizationWithGrantContext(
				"corr-pii-less", CUSTOMER, "FB_1", UP_1.toString());
		when(client.provision(any())).thenReturn(new BackchannelResponse(
				AUTH_ID, RES_SUB_ID, null,
				"https://dc.example/Subscription/" + RES_SUB_ID,
				"https://dc.example/Authorization/" + AUTH_ID,
				null));

		OAuth2TokenClaimsContext ctx = buildContext(auth);
		customizer.customize(ctx);

		Map<String, Object> claims = ctx.getClaims().build().getClaims();
		assertThat(claims)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI,
						"https://dc.example/Subscription/" + RES_SUB_ID)
				.doesNotContainKey(GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI);
	}

	@Test
	@DisplayName("FB_51 granted but no customerResourceURI from the DC: server_error, no token")
	void customerScopeWithoutCustomerResourceUriFails() {
		OAuth2Authorization auth = authorizationWithGrantContext(
				"corr-fb51", CUSTOMER, "FB=1_3_4_5_13_51_53;IntervalDuration=900", UP_1.toString());
		when(client.provision(any())).thenReturn(new BackchannelResponse(
				AUTH_ID, RES_SUB_ID, null,
				"https://dc.example/Subscription/" + RES_SUB_ID,
				"https://dc.example/Authorization/" + AUTH_ID,
				null));

		OAuth2TokenClaimsContext ctx = buildContext(auth);

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.SERVER_ERROR));
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
	}

	@Test
	@DisplayName("FB_51 granted with a customerResourceURI: all three URI claims are written")
	void customerScopeWithCustomerResourceUriWritesIt() {
		OAuth2Authorization auth = authorizationWithGrantContext(
				"corr-fb51-ok", CUSTOMER, "FB=1_3_4_5_13_51_53", UP_1.toString());
		when(client.provision(any())).thenReturn(new BackchannelResponse(
				AUTH_ID, RES_SUB_ID, CUST_SUB_ID,
				"https://dc.example/Subscription/" + RES_SUB_ID,
				"https://dc.example/Authorization/" + AUTH_ID,
				"https://dc.example/RetailCustomer/c64a54b8-6a8f-5cd1-b9f7-85cf4f24ed79/Customer/" + CUST_SUB_ID));

		OAuth2TokenClaimsContext ctx = buildContext(auth);
		customizer.customize(ctx);

		assertThat(ctx.getClaims().build().getClaims())
				.containsKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new))
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI,
						"https://dc.example/RetailCustomer/c64a54b8-6a8f-5cd1-b9f7-85cf4f24ed79/Customer/" + CUST_SUB_ID);
	}

	@Test
	@DisplayName("FB_51 detection: any space-separated ESPI scope naming Function Block 51")
	void detectsCustomerFunctionBlock() {
		assertThat(Map.of(
						"FB=1_3_51", true,
						"FB=4_5_15;IntervalDuration=900 FB=51_53", true,
						" fb=51 ", true,
						"FB=4_5_15;IntervalDuration=900", false,
						"FB=1_3_510", false,
						"FB_1;FB_51", false))
				.allSatisfy((scope, expected) -> assertThat(GrantBackchannelTokenCustomizer.grantsCustomerResources(scope))
						.as(scope).isEqualTo(expected));
	}

	@Test
	@DisplayName("refresh-token customization: skipped")
	void refreshTokenSkipped() {
		OAuth2Authorization auth = authorizationWithGrantContext(
				"corr-ref", CUSTOMER, "FB_1", "");

		OAuth2TokenClaimsContext ctx = OAuth2TokenClaimsContext
				.with(OAuth2TokenClaimsSet.builder())
				.registeredClient(registeredClient())
				.authorization(auth)
				.tokenType(OAuth2TokenType.REFRESH_TOKEN)
				.build();

		customizer.customize(ctx);
		verify(client, never()).provision(any());
	}

	@Test
	@DisplayName("refresh_token grant (#202): no back-channel call, URI claims copied from the prior access token")
	void refreshGrantCopiesPriorClaimsWithoutProvisioning() {
		Map<String, Object> priorClaims = Map.of(
				GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI, "https://dc.example/Batch/Subscription/" + RES_SUB_ID,
				GrantBackchannelTokenCustomizer.CLAIM_AUTHORIZATION_URI, "https://dc.example/Authorization/" + AUTH_ID,
				GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI, "https://dc.example/Batch/RetailCustomer/" + CUSTOMER,
				"unrelated", "not-copied");
		OAuth2AccessToken prior = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "old-token",
				Instant.now().minusSeconds(60), Instant.now().plusSeconds(60));
		OAuth2Authorization auth = OAuth2Authorization.from(
						authorizationWithGrantContext("corr-refresh", CUSTOMER, "FB_1", UP_1.toString()))
				.token(prior, metadata -> metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, priorClaims))
				.build();

		OAuth2TokenClaimsContext ctx = buildContext(auth, AuthorizationGrantType.REFRESH_TOKEN);
		customizer.customize(ctx);

		verify(client, never()).provision(any());
		assertThat(ctx.getClaims().build().getClaims())
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI,
						"https://dc.example/Batch/Subscription/" + RES_SUB_ID)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_AUTHORIZATION_URI,
						"https://dc.example/Authorization/" + AUTH_ID)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI,
						"https://dc.example/Batch/RetailCustomer/" + CUSTOMER)
				.doesNotContainKey("unrelated");
	}

	@Test
	@DisplayName("client_credentials grant: no back-channel call even if grant-context attributes exist")
	void clientCredentialsGrantSkipsBackchannel() {
		OAuth2Authorization auth = authorizationWithGrantContext("corr-cc", CUSTOMER, "FB_1", "");

		OAuth2TokenClaimsContext ctx = buildContext(auth, AuthorizationGrantType.CLIENT_CREDENTIALS);
		customizer.customize(ctx);

		verify(client, never()).provision(any());
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
	}

	// --- client access tokens: client_credentials with FB=34_35, FB=66_67 or FB=34_35_66_67 (#202) ---

	private static final Instant EXPIRES_AT = Instant.parse("2030-01-01T00:00:00Z");
	private static final String AUTHORIZATION_URI = "https://dc.example/Authorization/" + AUTH_ID;
	private static final String ENERGY_BULK_URI = "https://dc.example/Batch/Bulk/" + RES_SUB_ID;
	private static final String CUSTOMER_BULK_URI = "https://dc.example/Batch/Bulk/" + CUST_SUB_ID;

	@Test
	@DisplayName("client access token FB=34_35: provisions with a UUID grant key, the client id, the scope and expiry; writes resourceURI and authorizationURI")
	void clientAccessTokenEnergyBulk() {
		when(client.provisionClient(any())).thenReturn(new ClientAuthorizationBackchannelResponse(
				AUTH_ID, AUTHORIZATION_URI, ENERGY_BULK_URI, null));

		OAuth2TokenClaimsContext ctx = clientCredentialsContext("FB=34_35");
		customizer.customize(ctx);

		ArgumentCaptor<ClientAuthorizationBackchannelRequest> cap =
				ArgumentCaptor.forClass(ClientAuthorizationBackchannelRequest.class);
		verify(client).provisionClient(cap.capture());
		assertThat(cap.getValue())
				.satisfies(sent -> assertThat(UUID.fromString(sent.grantKey()).toString()).isEqualTo(sent.grantKey()))
				.extracting(ClientAuthorizationBackchannelRequest::clientId,
						ClientAuthorizationBackchannelRequest::scope,
						ClientAuthorizationBackchannelRequest::expiresAt)
				.containsExactly("tp-1", "FB=34_35", EXPIRES_AT);
		assertThat(ctx.getClaims().build().getClaims())
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI, ENERGY_BULK_URI)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_AUTHORIZATION_URI, AUTHORIZATION_URI)
				.doesNotContainKey(GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI);
		verify(client, never()).provision(any());
	}

	@Test
	@DisplayName("client access token FB=66_67: writes customerResourceURI and authorizationURI, no resourceURI")
	void clientAccessTokenRetailCustomerBulk() {
		when(client.provisionClient(any())).thenReturn(new ClientAuthorizationBackchannelResponse(
				AUTH_ID, AUTHORIZATION_URI, null, CUSTOMER_BULK_URI));

		OAuth2TokenClaimsContext ctx = clientCredentialsContext("FB=66_67");
		customizer.customize(ctx);

		ArgumentCaptor<ClientAuthorizationBackchannelRequest> cap =
				ArgumentCaptor.forClass(ClientAuthorizationBackchannelRequest.class);
		verify(client).provisionClient(cap.capture());
		assertThat(cap.getValue())
				.satisfies(sent -> assertThat(UUID.fromString(sent.grantKey()).toString()).isEqualTo(sent.grantKey()))
				.extracting(ClientAuthorizationBackchannelRequest::clientId,
						ClientAuthorizationBackchannelRequest::scope,
						ClientAuthorizationBackchannelRequest::expiresAt)
				.containsExactly("tp-1", "FB=66_67", EXPIRES_AT);
		assertThat(ctx.getClaims().build().getClaims())
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI, CUSTOMER_BULK_URI)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_AUTHORIZATION_URI, AUTHORIZATION_URI)
				.doesNotContainKey(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI);
	}

	@Test
	@DisplayName("client access token FB=34_35_66_67: writes all three URI claims")
	void clientAccessTokenBothBulks() {
		when(client.provisionClient(any())).thenReturn(new ClientAuthorizationBackchannelResponse(
				AUTH_ID, AUTHORIZATION_URI, ENERGY_BULK_URI, CUSTOMER_BULK_URI));

		OAuth2TokenClaimsContext ctx = clientCredentialsContext("FB=34_35_66_67");
		customizer.customize(ctx);

		assertThat(ctx.getClaims().build().getClaims())
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI, ENERGY_BULK_URI)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_AUTHORIZATION_URI, AUTHORIZATION_URI)
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI, CUSTOMER_BULK_URI);
	}

	@Test
	@DisplayName("client access token: a URI the scope does not call for is not written, even if the DC returns it")
	void clientAccessTokenIgnoresUnrequestedUri() {
		when(client.provisionClient(any())).thenReturn(new ClientAuthorizationBackchannelResponse(
				AUTH_ID, AUTHORIZATION_URI, ENERGY_BULK_URI, CUSTOMER_BULK_URI));

		OAuth2TokenClaimsContext ctx = clientCredentialsContext("FB=34_35");
		customizer.customize(ctx);

		assertThat(ctx.getClaims().build().getClaims())
				.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI, ENERGY_BULK_URI)
				.doesNotContainKey(GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI);
	}

	@Test
	@DisplayName("client access token: every issuance sends a new grant key")
	void clientAccessTokenNewGrantKeyPerToken() {
		when(client.provisionClient(any())).thenReturn(new ClientAuthorizationBackchannelResponse(
				AUTH_ID, AUTHORIZATION_URI, ENERGY_BULK_URI, null));

		customizer.customize(clientCredentialsContext("FB=34_35"));
		customizer.customize(clientCredentialsContext("FB=34_35"));

		ArgumentCaptor<ClientAuthorizationBackchannelRequest> cap =
				ArgumentCaptor.forClass(ClientAuthorizationBackchannelRequest.class);
		verify(client, times(2)).provisionClient(cap.capture());
		assertThat(cap.getAllValues())
				.extracting(ClientAuthorizationBackchannelRequest::grantKey)
				.doesNotHaveDuplicates()
				.hasSize(2);
	}

	@Test
	@DisplayName("client access token: a missing required URI is server_error and writes no claims")
	void clientAccessTokenMissingRequiredUriFails() {
		Map<String, ClientAuthorizationBackchannelResponse> incomplete = Map.of(
				"FB=34_35", new ClientAuthorizationBackchannelResponse(AUTH_ID, AUTHORIZATION_URI, null, null),
				"FB=66_67", new ClientAuthorizationBackchannelResponse(AUTH_ID, AUTHORIZATION_URI, ENERGY_BULK_URI, " "),
				"FB=34_35_66_67", new ClientAuthorizationBackchannelResponse(AUTH_ID, null, ENERGY_BULK_URI, CUSTOMER_BULK_URI));

		assertThat(incomplete).allSatisfy((scope, response) -> {
			when(client.provisionClient(any())).thenReturn(response);
			OAuth2TokenClaimsContext ctx = clientCredentialsContext(scope);

			assertThatThrownBy(() -> customizer.customize(ctx))
					.as(scope)
					.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
							e -> assertThat(e.getError())
									.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
									.containsExactly(OAuth2ErrorCodes.SERVER_ERROR,
											"The Data Custodian returned an incomplete client access token Authorization"));
			assertThat(ctx.getClaims().build().getClaims())
					.as(scope)
					.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
		});
	}

	@Test
	@DisplayName("client access token: a back-channel failure is server_error without the DC's message, no claims")
	void clientAccessTokenBackchannelFailure() {
		when(client.provisionClient(any())).thenThrow(
				new DataCustodianBackchannelException("DC back-channel 409 CONFLICT: secret detail"));

		OAuth2TokenClaimsContext ctx = clientCredentialsContext("FB=34_35");

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
								.containsExactly(OAuth2ErrorCodes.SERVER_ERROR,
										"Client access token provisioning failed at the Data Custodian"));
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
	}

	@Test
	@DisplayName("client access token with no expiry: server_error of its own, no back-channel call, no claims")
	void clientAccessTokenWithoutExpiryFails() {
		OAuth2TokenClaimsContext ctx = OAuth2TokenClaimsContext.with(OAuth2TokenClaimsSet.builder()
						.subject("tp-1")
						.issuedAt(EXPIRES_AT.minusSeconds(3600)))
				.registeredClient(registeredClient())
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.authorizedScopes(Set.of("FB=34_35"))
				.tokenType(OAuth2TokenType.ACCESS_TOKEN)
				.build();

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
								.containsExactly(OAuth2ErrorCodes.SERVER_ERROR, "The client access token has no expiry"));
		verifyNoInteractions(client);
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
	}

	@Test
	@DisplayName("client_credentials with ThirdParty_Admin_Access only: no back-channel call, no claims")
	void adminScopeOnlyIsNotProvisioned() {
		OAuth2TokenClaimsContext ctx = clientCredentialsContext("ThirdParty_Admin_Access");
		customizer.customize(ctx);

		verifyNoInteractions(client);
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
	}

	@Test
	@DisplayName("client_credentials with FB=36_40 (registration renewal): no back-channel call")
	void registrationRenewalIsNotProvisioned() {
		customizer.customize(clientCredentialsContext("FB=36_40"));

		verifyNoInteractions(client);
	}

	// --- helpers ---

	/** A client_credentials access token context as Spring Authorization Server 7.2 builds it: no OAuth2Authorization. */
	private static OAuth2TokenClaimsContext clientCredentialsContext(String... scopes) {
		OAuth2TokenClaimsSet.Builder claimsBuilder = OAuth2TokenClaimsSet.builder()
				.subject("tp-1")
				.issuedAt(EXPIRES_AT.minusSeconds(3600))
				.expiresAt(EXPIRES_AT);
		return OAuth2TokenClaimsContext.with(claimsBuilder)
				.registeredClient(registeredClient())
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.authorizedScopes(Set.of(scopes))
				.tokenType(OAuth2TokenType.ACCESS_TOKEN)
				.build();
	}

	private static RegisteredClient registeredClient() {
		return RegisteredClient.withId("internal-id-1")
				.clientId("tp-1")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri("https://tp.example/cb")
				.scope("FB_1")
				.build();
	}

	private static OAuth2Authorization blankAuthorization() {
		return OAuth2Authorization.withRegisteredClient(registeredClient())
				.id("auth-blank")
				.principalName(CUSTOMER)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.build();
	}

	private static OAuth2Authorization authorizationWithGrantContext(String cid, String retailCustomerId,
																	 String scope, String selectedUps) {
		OAuth2Authorization.Builder b = OAuth2Authorization.withRegisteredClient(registeredClient())
				.id("auth-" + cid)
				.principalName(retailCustomerId)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID, cid)
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_RETAIL_CUSTOMER_ID, retailCustomerId)
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, scope)
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_SELECTED_USAGE_POINT_IDS,
						selectedUps == null ? "" : selectedUps);
		return b.build();
	}

	private static OAuth2TokenClaimsContext buildContext(OAuth2Authorization auth) {
		// OAuth2TokenClaimsContext requires a fresh claims-set builder; subject + iat are placeholder.
		return buildContext(auth, AuthorizationGrantType.AUTHORIZATION_CODE);
	}

	private static OAuth2TokenClaimsContext buildContext(OAuth2Authorization auth, AuthorizationGrantType grantType) {
		OAuth2TokenClaimsSet.Builder claimsBuilder = OAuth2TokenClaimsSet.builder()
				.subject(auth.getPrincipalName())
				.issuedAt(Instant.now());
		return OAuth2TokenClaimsContext.with(claimsBuilder)
				.registeredClient(registeredClient())
				.authorization(auth)
				.authorizationGrantType(grantType)
				.tokenType(OAuth2TokenType.ACCESS_TOKEN)
				.build();
	}
}
