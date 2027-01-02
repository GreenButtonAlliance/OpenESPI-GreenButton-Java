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

import org.greenbuttonalliance.espi.authserver.AuthserverLogs;
import org.greenbuttonalliance.espi.authserver.backchannel.BackchannelRequest;
import org.greenbuttonalliance.espi.authserver.backchannel.BackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.ClientAuthorizationBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.backchannel.ClientAuthorizationBackchannelResponse;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelException;
import org.greenbuttonalliance.espi.authserver.backchannel.TokenRefreshedBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService;
import org.greenbuttonalliance.espi.authserver.grant.GrantTerm;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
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
import static org.mockito.Mockito.doThrow;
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

	/** When the access token is minted; the term below began a day earlier, at consent. */
	private static final Instant ISSUED_AT = Instant.parse("2027-02-01T10:00:00Z");
	private static final Instant TOKEN_EXPIRY = ISSUED_AT.plusSeconds(3600);
	private static final Instant TERM_START = ISSUED_AT.minusSeconds(86_400);
	private static final long ONE_YEAR = 31_536_000L;

	@RegisterExtension
	final AuthserverLogs authserverLogs = new AuthserverLogs();

	@Mock
	private DataCustodianBackchannelClient client;

	@Mock
	private GrantContextEnrichingAuthorizationService authorizationService;

	private GrantBackchannelTokenCustomizer customizer;

	@BeforeEach
	void setUp() {
		customizer = new GrantBackchannelTokenCustomizer(client, authorizationService);
	}

	private static BackchannelResponse fullResponse() {
		return new BackchannelResponse(AUTH_ID, RES_SUB_ID, null,
				"https://dc.example/Subscription/" + RES_SUB_ID,
				"https://dc.example/Authorization/" + AUTH_ID,
				null);
	}

	private BackchannelRequest sentRequest() {
		ArgumentCaptor<BackchannelRequest> cap = ArgumentCaptor.forClass(BackchannelRequest.class);
		verify(client).provision(cap.capture());
		return cap.getValue();
	}

	// --- #415: the term and the expiry -------------------------------------------------------------------

	@Test
	@DisplayName("#415: the request carries authorized_period {start, duration} and the token's expiry; a long term leaves exp alone")
	void requestCarriesTheTermAndTheExpiry() {
		when(client.provision(any())).thenReturn(fullResponse());
		OAuth2TokenClaimsContext ctx = buildContext(
				authorizationWithGrantContext("corr-term", CUSTOMER, "FB_1", UP_1.toString()));

		customizer.customize(ctx);

		assertThat(sentRequest())
				.extracting(BackchannelRequest::authorizedPeriod, BackchannelRequest::expiresAt)
				.containsExactly(new BackchannelRequest.AuthorizedPeriod(TERM_START.getEpochSecond(), ONE_YEAR),
						TOKEN_EXPIRY);
		assertThat(ctx.getClaims().build().getExpiresAt()).isEqualTo(TOKEN_EXPIRY);
	}

	@Test
	@DisplayName("#415: a term ending in 10 minutes caps exp at the term end, sends that expiry, and still issues the token")
	void termEndingSoonCapsTheExpiry() {
		when(client.provision(any())).thenReturn(fullResponse());
		Instant termEnd = ISSUED_AT.plusSeconds(600);
		long duration = termEnd.getEpochSecond() - TERM_START.getEpochSecond();
		OAuth2TokenClaimsContext ctx = buildContext(withTerm(
				authorizationWithGrantContextNoTerm("corr-soon", CUSTOMER, "FB_1", UP_1.toString()), TERM_START, duration));

		customizer.customize(ctx);

		assertThat(sentRequest())
				.extracting(BackchannelRequest::authorizedPeriod, BackchannelRequest::expiresAt)
				.containsExactly(new BackchannelRequest.AuthorizedPeriod(TERM_START.getEpochSecond(), duration), termEnd);
		assertThat(ctx.getClaims().build())
				.satisfies(claims -> assertThat(claims.getExpiresAt()).isEqualTo(termEnd))
				.satisfies(claims -> assertThat(claims.getClaims())
						.containsEntry(GrantBackchannelTokenCustomizer.CLAIM_AUTHORIZATION_URI,
								"https://dc.example/Authorization/" + AUTH_ID));
	}

	@Test
	@DisplayName("#415: a term with no end (duration 0) leaves exp unchanged and sends duration 0")
	void noEndLeavesTheExpiry() {
		when(client.provision(any())).thenReturn(fullResponse());
		OAuth2TokenClaimsContext ctx = buildContext(withTerm(
				authorizationWithGrantContextNoTerm("corr-no-end", CUSTOMER, "FB_1", UP_1.toString()), TERM_START, 0));

		customizer.customize(ctx);

		assertThat(sentRequest())
				.extracting(BackchannelRequest::authorizedPeriod, BackchannelRequest::expiresAt)
				.containsExactly(new BackchannelRequest.AuthorizedPeriod(TERM_START.getEpochSecond(), 0), TOKEN_EXPIRY);
		assertThat(ctx.getClaims().build().getExpiresAt()).isEqualTo(TOKEN_EXPIRY);
	}

	@Test
	@DisplayName("#429: the code exchange of a customer grant by a client not registered for refresh_token is unauthorized_client, nothing is provisioned")
	void clientWithoutRefreshTokenGrantTypeIsRefusedAtTheExchange() {
		OAuth2Authorization auth = authorizationWithGrantContext("corr-no-refresh", CUSTOMER, "FB_1", UP_1.toString());
		OAuth2TokenClaimsContext ctx = OAuth2TokenClaimsContext.with(OAuth2TokenClaimsSet.builder()
						.subject(CUSTOMER)
						.issuedAt(ISSUED_AT)
						.expiresAt(TOKEN_EXPIRY))
				.registeredClient(clientWithoutRefreshToken())
				.authorization(auth)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.tokenType(OAuth2TokenType.ACCESS_TOKEN)
				.build();

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.UNAUTHORIZED_CLIENT));
		verifyNoInteractions(client);
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
	}

	@Test
	@DisplayName("#415: a grant with no term fails closed: server_error, no back-channel call, no claims")
	void noTermFailsClosed() {
		OAuth2TokenClaimsContext ctx = buildContext(
				authorizationWithGrantContextNoTerm("corr-no-term", CUSTOMER, "FB_1", UP_1.toString()));

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
								.containsExactly(OAuth2ErrorCodes.SERVER_ERROR, "The grant has no term"));
		verifyNoInteractions(client);
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
	}

	@Test
	@DisplayName("#415: a term already over when the code is exchanged fails closed: server_error, no back-channel call")
	void termAlreadyOverFailsClosed() {
		OAuth2TokenClaimsContext ctx = buildContext(withTerm(
				authorizationWithGrantContextNoTerm("corr-over", CUSTOMER, "FB_1", UP_1.toString()), TERM_START, 3600));

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
								.containsExactly(OAuth2ErrorCodes.SERVER_ERROR, "The grant's term has ended"));
		verifyNoInteractions(client);
	}

	@Test
	@DisplayName("#415: an access token with no expiry is server_error, no back-channel call")
	void noExpiryFailsClosed() {
		OAuth2Authorization auth = authorizationWithGrantContext("corr-no-exp", CUSTOMER, "FB_1", UP_1.toString());
		OAuth2TokenClaimsContext ctx = OAuth2TokenClaimsContext.with(OAuth2TokenClaimsSet.builder()
						.subject(CUSTOMER)
						.issuedAt(ISSUED_AT))
				.registeredClient(registeredClient())
				.authorization(auth)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.tokenType(OAuth2TokenType.ACCESS_TOKEN)
				.build();

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.SERVER_ERROR));
		verifyNoInteractions(client);
	}

	// --- #415 Task 7: every refresh of a customer grant tells the DC the new access-token expiry -------------------

	private static final String REFRESH_REFUSED = "The authorization has ended or was revoked";

	@Test
	@DisplayName("#415 refresh: a customer grant with no term is invalid_grant, no DC call, no claims")
	void refreshWithNoTermIsInvalidGrant() {
		OAuth2TokenClaimsContext ctx = buildContext(withPriorAccessToken(
				authorizationWithGrantContextNoTerm("corr-r-none", CUSTOMER, "FB_1", "")),
				AuthorizationGrantType.REFRESH_TOKEN);

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
								.containsExactly(OAuth2ErrorCodes.INVALID_GRANT, REFRESH_REFUSED));
		verifyNoInteractions(client);
		assertNoUriClaimsAndExpiryUnchanged(ctx);
	}

	@Test
	@DisplayName("#415 refresh: a term ending at or before now is invalid_grant, no DC call, no claims")
	void refreshAfterTermEndIsInvalidGrant() {
		long endsNow = ISSUED_AT.getEpochSecond() - TERM_START.getEpochSecond();
		for (long duration : new long[] { endsNow, endsNow - 1 }) {
			OAuth2TokenClaimsContext ctx = buildContext(withPriorAccessToken(withTerm(
					authorizationWithGrantContextNoTerm("corr-r-over", CUSTOMER, "FB_1", ""), TERM_START, duration)),
					AuthorizationGrantType.REFRESH_TOKEN);

			assertThatThrownBy(() -> customizer.customize(ctx))
					.as("duration %d", duration)
					.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
							e -> assertThat(e.getError())
									.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
									.containsExactly(OAuth2ErrorCodes.INVALID_GRANT, REFRESH_REFUSED));
			assertNoUriClaimsAndExpiryUnchanged(ctx);
		}
		verifyNoInteractions(client);
	}

	@Test
	@DisplayName("#415 refresh: a term ending in 10 minutes caps exp, sends the capped expiry to the DC, then copies the URI claims")
	void refreshCapsAndRecordsTheExpiry() {
		Instant termEnd = ISSUED_AT.plusSeconds(600);
		long duration = termEnd.getEpochSecond() - TERM_START.getEpochSecond();
		OAuth2TokenClaimsContext ctx = buildContext(withPriorAccessToken(withTerm(
				authorizationWithGrantContextNoTerm("corr-r1", CUSTOMER, "FB_1", ""), TERM_START, duration)),
				AuthorizationGrantType.REFRESH_TOKEN);

		customizer.customize(ctx);

		assertThat(sentRefresh())
				.extracting(TokenRefreshedBackchannelRequest::correlationId, TokenRefreshedBackchannelRequest::expiresAt)
				.containsExactly("corr-r1", termEnd);
		verify(client, never()).provision(any());
		assertThat(ctx.getClaims().build())
				.satisfies(claims -> assertThat(claims.getExpiresAt()).isEqualTo(termEnd))
				.satisfies(claims -> assertThat(claims.getClaims()).containsAllEntriesOf(PRIOR_URI_CLAIMS));
	}

	@Test
	@DisplayName("#415 refresh: a term with no end leaves exp alone and sends that expiry")
	void refreshWithNoEndRecordsTheExpiry() {
		OAuth2TokenClaimsContext ctx = buildContext(withPriorAccessToken(withTerm(
				authorizationWithGrantContextNoTerm("corr-r2", CUSTOMER, "FB_1", ""), TERM_START, 0)),
				AuthorizationGrantType.REFRESH_TOKEN);

		customizer.customize(ctx);

		assertThat(sentRefresh())
				.extracting(TokenRefreshedBackchannelRequest::correlationId, TokenRefreshedBackchannelRequest::expiresAt)
				.containsExactly("corr-r2", TOKEN_EXPIRY);
		assertThat(ctx.getClaims().build())
				.satisfies(claims -> assertThat(claims.getExpiresAt()).isEqualTo(TOKEN_EXPIRY))
				.satisfies(claims -> assertThat(claims.getClaims()).containsAllEntriesOf(PRIOR_URI_CLAIMS));
	}

	@Test
	@DisplayName("#415, #429 refresh: the DC answering its 404 (grant ended there) is invalid_grant, no claims, and the"
			+ " stored authorization is removed as refresh_refused")
	void refreshDcGrantEndedIsInvalidGrant() {
		doThrow(new DataCustodianBackchannelException("DC back-channel 404 NOT_FOUND: detail", true, 404))
				.when(client).tokenRefreshed(any());
		Instant termEnd = ISSUED_AT.plusSeconds(600);
		OAuth2Authorization auth = withPriorAccessToken(withTerm(
				authorizationWithGrantContextNoTerm("corr-r-404", CUSTOMER, "FB_1", ""), TERM_START,
				termEnd.getEpochSecond() - TERM_START.getEpochSecond()));
		OAuth2Authorization stored = OAuth2Authorization.from(auth).build();
		when(authorizationService.findById("auth-corr-r-404")).thenReturn(stored);
		OAuth2TokenClaimsContext ctx = buildContext(auth, AuthorizationGrantType.REFRESH_TOKEN);

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
								.containsExactly(OAuth2ErrorCodes.INVALID_GRANT, REFRESH_REFUSED));
		assertThat(sentRefresh())
				.extracting(TokenRefreshedBackchannelRequest::correlationId, TokenRefreshedBackchannelRequest::expiresAt)
				.containsExactly("corr-r-404", termEnd);
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
		verify(authorizationService).remove(stored, GrantRevocationReason.REFRESH_REFUSED);
		verify(authorizationService, never()).remove(any());
	}

	@Test
	@DisplayName("#429 refresh: the DC's 404 is invalid_grant even when the authorization is already gone or its removal fails")
	void refreshDcGrantEndedIsInvalidGrantWhateverTheRemoval() {
		String correlationId = "corr-r-404b";
		String dcDetail = "dc-private-detail";
		doThrow(new DataCustodianBackchannelException("DC back-channel 404 NOT_FOUND: " + dcDetail, true, 404))
				.when(client).tokenRefreshed(any());
		// An authorization id unrelated to the correlation id, as Spring Authorization Server assigns it
		OAuth2Authorization auth = OAuth2Authorization.from(withPriorAccessToken(
				authorizationWithGrantContext(correlationId, CUSTOMER, "FB_1", "")))
				.id("7c1e9a52-3d4b-4f60-9a8e-2b5d6c7e8f90")
				.build();
		when(authorizationService.findById(auth.getId())).thenReturn(null, auth);
		// The removal failure quotes the correlation id, as a database error can
		doThrow(new IllegalStateException("duplicate key " + correlationId))
				.when(authorizationService).remove(auth, GrantRevocationReason.REFRESH_REFUSED);
		ListAppender<ILoggingEvent> logs = new ListAppender<>();
		Logger logger = (Logger) LoggerFactory.getLogger(GrantBackchannelTokenCustomizer.class);
		Level previousLevel = logger.getLevel();
		logger.setLevel(Level.DEBUG);
		logs.start();
		logger.addAppender(logs);
		try {
			for (int i = 0; i < 2; i++) {
				OAuth2TokenClaimsContext ctx = buildContext(auth, AuthorizationGrantType.REFRESH_TOKEN);
				assertThatThrownBy(() -> customizer.customize(ctx))
						.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
								e -> assertThat(e.getError())
										.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
										.containsExactly(OAuth2ErrorCodes.INVALID_GRANT, REFRESH_REFUSED));
			}
		} finally {
			logger.detachAppender(logs);
			logger.setLevel(previousLevel);
		}
		verify(authorizationService, times(1)).remove(auth, GrantRevocationReason.REFRESH_REFUSED);
		assertThat(logs.list).filteredOn(e -> e.getLevel() == Level.ERROR)
				.singleElement()
				.extracting(ILoggingEvent::getFormattedMessage).asString()
				.contains("Could not remove")
				.doesNotContain(correlationId, dcDetail);
		assertThat(logs.list).filteredOn(e -> e.getLevel().isGreaterOrEqual(Level.INFO))
				.allSatisfy(e -> assertThat(e.getFormattedMessage()).doesNotContain(correlationId, dcDetail));
	}

	@Test
	@DisplayName("#415 refresh: any other DC failure is server_error without the DC's message, no claims, the"
			+ " authorization kept")
	void refreshDcFailureIsServerError() {
		doThrow(new DataCustodianBackchannelException("DC back-channel 500 INTERNAL_SERVER_ERROR: secret detail"))
				.when(client).tokenRefreshed(any());
		Instant termEnd = ISSUED_AT.plusSeconds(600);
		OAuth2TokenClaimsContext ctx = buildContext(withPriorAccessToken(withTerm(
				authorizationWithGrantContextNoTerm("corr-r-500", CUSTOMER, "FB_1", ""), TERM_START,
				termEnd.getEpochSecond() - TERM_START.getEpochSecond())),
				AuthorizationGrantType.REFRESH_TOKEN);

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
								.containsExactly(OAuth2ErrorCodes.SERVER_ERROR,
										"The Data Custodian could not record the refreshed access token"));
		assertThat(sentRefresh())
				.extracting(TokenRefreshedBackchannelRequest::correlationId, TokenRefreshedBackchannelRequest::expiresAt)
				.containsExactly("corr-r-500", termEnd);
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
		verifyNoInteractions(authorizationService);
	}

	@Test
	@DisplayName("#439 refresh: a failure that is not the back-channel client's own is server_error too, not a bare 500;"
			+ " the authorization is kept and the correlation id stays out of the log")
	void refreshUnexpectedFailureIsServerError() {
		doThrow(new IllegalStateException("unexpected detail of corr-r-439")).when(client).tokenRefreshed(any());
		OAuth2TokenClaimsContext ctx = buildContext(withPriorAccessToken(
				authorizationWithGrantContext("corr-r-439", CUSTOMER, "FB_1", "")), AuthorizationGrantType.REFRESH_TOKEN);

		assertUnexpectedFailureIsServerError(ctx, "The Data Custodian could not record the refreshed access token",
				"corr-r-439");
	}

	@Test
	@DisplayName("#439 code exchange: a provisioning failure that is not the client's own is server_error, not a bare 500")
	void exchangeUnexpectedFailureIsServerError() {
		when(client.provision(any())).thenThrow(new IllegalStateException("unexpected detail of corr-x-439"));

		assertUnexpectedFailureIsServerError(
				buildContext(authorizationWithGrantContext("corr-x-439", CUSTOMER, "FB_1", UP_1.toString())),
				"Subscription provisioning failed at the Data Custodian", "corr-x-439");
	}

	@Test
	@DisplayName("#439 client access token: a provisioning failure that is not the client's own is server_error, not a"
			+ " bare 500, and the grant key stays out of the log")
	void clientAccessTokenUnexpectedFailureIsServerError() {
		when(client.provisionClient(any())).thenAnswer(call -> {
			throw new IllegalStateException("unexpected detail of "
					+ call.<ClientAuthorizationBackchannelRequest>getArgument(0).grantKey());
		});
		OAuth2TokenClaimsContext ctx = clientCredentialsContext("FB=34_35");

		assertUnexpectedFailureIsServerError(ctx, "Client access token provisioning failed at the Data Custodian", null);

		ArgumentCaptor<ClientAuthorizationBackchannelRequest> sent =
				ArgumentCaptor.forClass(ClientAuthorizationBackchannelRequest.class);
		verify(client).provisionClient(sent.capture());
		assertThat(authserverLogs.aboveDebug()).noneMatch(line -> line.contains(sent.getValue().grantKey()));
	}

	/** server_error with the fixed description, no claims, nothing removed, and only the failure's class above DEBUG. */
	private void assertUnexpectedFailureIsServerError(OAuth2TokenClaimsContext ctx, String description, String secret) {
		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(OAuth2Error::getErrorCode, OAuth2Error::getDescription)
								.containsExactly(OAuth2ErrorCodes.SERVER_ERROR, description));
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
		verifyNoInteractions(authorizationService);
		assertThat(authserverLogs.aboveDebug()).anyMatch(line -> line.contains("IllegalStateException"))
				.noneMatch(line -> line.contains("unexpected detail") || (secret != null && line.contains(secret)));
	}

	@Test
	@DisplayName("#415 refresh: a customer grant with no correlation id is server_error, no DC call, no claims")
	void refreshWithoutCorrelationIdIsServerError() {
		OAuth2Authorization auth = OAuth2Authorization.from(withPriorAccessToken(
						authorizationWithGrantContext("corr-r-cid", CUSTOMER, "FB_1", "")))
				.attributes(attributes -> attributes.remove(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID))
				.build();
		OAuth2TokenClaimsContext ctx = buildContext(auth, AuthorizationGrantType.REFRESH_TOKEN);

		assertThatThrownBy(() -> customizer.customize(ctx))
				.isInstanceOfSatisfying(OAuth2AuthenticationException.class,
						e -> assertThat(e.getError().getErrorCode()).isEqualTo(OAuth2ErrorCodes.SERVER_ERROR));
		verifyNoInteractions(client);
		assertThat(ctx.getClaims().build().getClaims())
				.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new));
	}

	@Test
	@DisplayName("#415 refresh: a refresh with no customer grant context keeps today's behaviour (no DC call, claims copied)")
	void refreshWithoutGrantContextIsUnchanged() {
		OAuth2TokenClaimsContext ctx = buildContext(withPriorAccessToken(blankAuthorization()),
				AuthorizationGrantType.REFRESH_TOKEN);

		customizer.customize(ctx);

		verifyNoInteractions(client);
		assertThat(ctx.getClaims().build())
				.satisfies(claims -> assertThat(claims.getExpiresAt()).isEqualTo(TOKEN_EXPIRY))
				.satisfies(claims -> assertThat(claims.getClaims()).containsAllEntriesOf(PRIOR_URI_CLAIMS));
	}

	private TokenRefreshedBackchannelRequest sentRefresh() {
		ArgumentCaptor<TokenRefreshedBackchannelRequest> cap =
				ArgumentCaptor.forClass(TokenRefreshedBackchannelRequest.class);
		verify(client).tokenRefreshed(cap.capture());
		return cap.getValue();
	}

	private static void assertNoUriClaimsAndExpiryUnchanged(OAuth2TokenClaimsContext ctx) {
		assertThat(ctx.getClaims().build())
				.satisfies(claims -> assertThat(claims.getExpiresAt()).isEqualTo(TOKEN_EXPIRY))
				.satisfies(claims -> assertThat(claims.getClaims())
						.doesNotContainKeys(GrantBackchannelTokenCustomizer.ESPI_URI_CLAIMS.toArray(String[]::new)));
	}

	private static final Map<String, Object> PRIOR_URI_CLAIMS = Map.of(
			GrantBackchannelTokenCustomizer.CLAIM_RESOURCE_URI, "https://dc.example/Batch/Subscription/" + RES_SUB_ID,
			GrantBackchannelTokenCustomizer.CLAIM_AUTHORIZATION_URI, "https://dc.example/Authorization/" + AUTH_ID,
			GrantBackchannelTokenCustomizer.CLAIM_CUSTOMER_RESOURCE_URI, "https://dc.example/Batch/RetailCustomer/" + CUSTOMER);

	/** The access token being replaced, carrying the URI claims a refresh copies over. */
	private static OAuth2Authorization withPriorAccessToken(OAuth2Authorization auth) {
		OAuth2AccessToken prior = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "old-token",
				ISSUED_AT.minusSeconds(3600), ISSUED_AT);
		return OAuth2Authorization.from(auth)
				.token(prior, metadata -> metadata.put(OAuth2Authorization.Token.CLAIMS_METADATA_NAME, PRIOR_URI_CLAIMS))
				.build();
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
	@DisplayName("#438: a refused code exchange is logged with the authorization id, never the grant's correlation id")
	void refusedExchangeLogsTheAuthorizationIdOnly() {
		// An authorization id unrelated to the correlation id, as Spring Authorization Server assigns it
		String id = "5b0d1f7e-8c3a-4e52-9f16-0a7c4d2e6b81";
		OAuth2Authorization noTerm = OAuth2Authorization.from(
				authorizationWithGrantContextNoTerm("corr-438-term", CUSTOMER, "FB_1", UP_1.toString())).id(id).build();
		OAuth2Authorization noCustomerUri = OAuth2Authorization.from(
				authorizationWithGrantContext("corr-438-fb51", CUSTOMER, "FB=1_51_53", UP_1.toString())).id(id).build();
		when(client.provision(any())).thenReturn(fullResponse());

		assertThatThrownBy(() -> customizer.customize(buildContext(noTerm)))
				.isInstanceOf(OAuth2AuthenticationException.class);
		assertThatThrownBy(() -> customizer.customize(buildContext(noCustomerUri)))
				.isInstanceOf(OAuth2AuthenticationException.class);

		assertThat(authserverLogs.aboveDebug()).hasSize(2)
				.allSatisfy(line -> assertThat(line).contains("client=tp-1", id).doesNotContain("corr-438"));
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
		verify(client).tokenRefreshed(any());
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
				.authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
				.redirectUri("https://tp.example/cb")
				.scope("FB_1")
				.build();
	}

	/** #429: registered for authorization_code but not refresh_token. */
	private static RegisteredClient clientWithoutRefreshToken() {
		return RegisteredClient.withId("internal-id-2")
				.clientId("tp-no-refresh")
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

	/** A grant context with the default one-year term that started at {@link #TERM_START}. */
	private static OAuth2Authorization authorizationWithGrantContext(String cid, String retailCustomerId,
																	 String scope, String selectedUps) {
		return withTerm(authorizationWithGrantContextNoTerm(cid, retailCustomerId, scope, selectedUps),
				TERM_START, ONE_YEAR);
	}

	/** The term attributes as enrichment stamps them (#415): decimal Strings. */
	private static OAuth2Authorization withTerm(OAuth2Authorization auth, Instant start, long durationSeconds) {
		return OAuth2Authorization.from(auth)
				.attribute(GrantTerm.ATTR_TERM_START, Long.toString(start.getEpochSecond()))
				.attribute(GrantTerm.ATTR_TERM_DURATION, Long.toString(durationSeconds))
				.build();
	}

	private static OAuth2Authorization authorizationWithGrantContextNoTerm(String cid, String retailCustomerId,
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

	/** As OAuth2AccessTokenGenerator builds it: issued at {@link #ISSUED_AT}, one hour to live. */
	private static OAuth2TokenClaimsContext buildContext(OAuth2Authorization auth, AuthorizationGrantType grantType) {
		OAuth2TokenClaimsSet.Builder claimsBuilder = OAuth2TokenClaimsSet.builder()
				.subject(auth.getPrincipalName())
				.issuedAt(ISSUED_AT)
				.expiresAt(TOKEN_EXPIRY);
		return OAuth2TokenClaimsContext.with(claimsBuilder)
				.registeredClient(registeredClient())
				.authorization(auth)
				.authorizationGrantType(grantType)
				.tokenType(OAuth2TokenType.ACCESS_TOKEN)
				.build();
	}
}
