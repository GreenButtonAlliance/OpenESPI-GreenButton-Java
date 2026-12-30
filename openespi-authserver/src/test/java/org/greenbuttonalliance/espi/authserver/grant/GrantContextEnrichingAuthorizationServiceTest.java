/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.grant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * Verifies that the wrapper stamps the grant context the replay of its delegation took onto the
 * OAuth2Authorization carrying the code, is transparent otherwise, never saves a code with another
 * client's or customer's context, and is idempotent across multiple saves of the same authorization
 * (Spring AS calls save() at code issue and again at token exchange).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("GrantContextEnrichingAuthorizationService")
class GrantContextEnrichingAuthorizationServiceTest {

	private static final UUID UP_1 = UUID.fromString("00000000-0000-5000-8000-000000000001");
	private static final UUID UP_2 = UUID.fromString("00000000-0000-5000-8000-000000000002");
	private static final String REGISTERED_CLIENT_ID = "registered-client-id";

	@Mock
	private OAuth2AuthorizationService delegate;

	private GrantContextEnrichingAuthorizationService service;
	private MockHttpServletRequest request;

	@BeforeEach
	void setUp() {
		service = new GrantContextEnrichingAuthorizationService(delegate);
		request = new MockHttpServletRequest();
		// Spring AS calls save() inside an HTTP request thread; emulate that here so the wrapper
		// can resolve the current request via RequestContextHolder.
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
	}

	@AfterEach
	void tearDown() {
		RequestContextHolder.resetRequestAttributes();
	}

	/** This request is the replay of a delegation: the filter took {@code ctx} from the session. */
	private void replayOf(GrantContext ctx) {
		request.setAttribute(GrantContextSessionStore.DELEGATED_CONTEXT_ATTRIBUTE, ctx);
	}

	private static GrantContext context(String correlationId, String principal, String scope, List<UUID> ups) {
		return GrantContexts.of(correlationId, "tp-1", REGISTERED_CLIENT_ID, principal, scope, ups,
				Instant.now().plusSeconds(300));
	}

	@Test
	@DisplayName("enriches the code's authorization with the replay's grant context, then delegates save")
	void enrichesFromTheReplaysContext() {
		replayOf(context("corr-1", GrantContexts.CUSTOMER, "FB_1;FB_4_5", List.of(UP_1, UP_2)));

		service.save(codeAuthorization("auth-1"));

		ArgumentCaptor<OAuth2Authorization> cap = ArgumentCaptor.forClass(OAuth2Authorization.class);
		verify(delegate).save(cap.capture());
		assertThat(cap.getValue())
				.satisfies(saved -> assertThat(saved.<String>getAttribute(
						GrantContextEnrichingAuthorizationService.ATTR_RETAIL_CUSTOMER_ID)).isEqualTo(GrantContexts.CUSTOMER))
				.satisfies(saved -> assertThat(saved.<String>getAttribute(
						GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE)).isEqualTo("FB_1;FB_4_5"))
				.satisfies(saved -> assertThat(saved.<String>getAttribute(
						GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID)).isEqualTo("corr-1"))
				// Selected UPs round-trip via parseUuids
				.satisfies(saved -> assertThat(GrantContextEnrichingAuthorizationService.parseUuids(saved.getAttribute(
						GrantContextEnrichingAuthorizationService.ATTR_SELECTED_USAGE_POINT_IDS)))
						.containsExactly(UP_1, UP_2));
	}

	@Test
	@DisplayName("#415: the term starts at the consent time, not at code issue, and GrantTerm.from reads it back")
	void stampsTheTerm() {
		Instant now = Instant.parse("2027-01-31T10:00:00Z");
		// Code issue is 4 minutes after the consent.
		service = new GrantContextEnrichingAuthorizationService(delegate,
				java.time.Clock.fixed(now.plusSeconds(240), java.time.ZoneOffset.UTC));
		GrantContext c = context("corr-t1", GrantContexts.CUSTOMER, "FB_1", List.of());
		replayOf(new GrantContext(c.correlationId(), c.clientId(), c.registeredClientId(), c.principal(), c.replay(),
				c.retailCustomerId(), c.approvedScope(), c.selectedUsagePointIds(), "P1Y", now, c.expiresAt()));

		service.save(codeAuthorization("auth-t1"));

		ArgumentCaptor<OAuth2Authorization> cap = ArgumentCaptor.forClass(OAuth2Authorization.class);
		verify(delegate).save(cap.capture());
		assertThat(GrantTerm.from(cap.getValue()))
				.hasValueSatisfying(t -> assertThat(t).isEqualTo(new GrantTerm(now,
						Instant.parse("2028-01-31T10:00:00Z").getEpochSecond() - now.getEpochSecond())));
	}

	@Test
	@DisplayName("#415: an allowed no-end term is stamped as duration 0, a term that cannot apply never mints a code")
	void noEndIsStampedAndABadTermFailsTheRequest() {
		replayOf(withTerm(context("corr-t2", GrantContexts.CUSTOMER, "FB_1", List.of()), "no-end"));
		service.save(codeAuthorization("auth-t2"));
		ArgumentCaptor<OAuth2Authorization> cap = ArgumentCaptor.forClass(OAuth2Authorization.class);
		verify(delegate).save(cap.capture());
		assertThat(GrantTerm.from(cap.getValue())).hasValueSatisfying(t -> assertThat(t.durationSeconds()).isZero());

		replayOf(withTerm(context("corr-t3", GrantContexts.CUSTOMER, "FB_1", List.of()), "until:1"));
		assertThatThrownBy(() -> service.save(codeAuthorization("auth-t3")))
				.isInstanceOf(org.springframework.security.oauth2.server.authorization.authentication
						.OAuth2AuthorizationCodeRequestAuthenticationException.class);
		verifyNoMoreInteractions(delegate);
	}

	private static GrantContext withTerm(GrantContext c, String term) {
		return new GrantContext(c.correlationId(), c.clientId(), c.registeredClientId(), c.principal(), c.replay(),
				c.retailCustomerId(), c.approvedScope(), c.selectedUsagePointIds(), term, c.consentTime(), c.expiresAt());
	}

	@Test
	@DisplayName("already-enriched authorization passes through unchanged")
	void alreadyEnrichedNotDoubled() {
		replayOf(context("corr-3", GrantContexts.CUSTOMER, "FB_1", List.of()));

		// The incoming authorization already has the marker attribute, so the wrapper must leave it alone.
		OAuth2Authorization pre = OAuth2Authorization.from(codeAuthorization("auth-3"))
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB_99")
				.build();
		service.save(pre);

		ArgumentCaptor<OAuth2Authorization> cap = ArgumentCaptor.forClass(OAuth2Authorization.class);
		verify(delegate).save(cap.capture());
		assertThat(cap.getValue().<String>getAttribute(
				GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE))
				.isEqualTo("FB_99");
	}

	@Test
	@DisplayName("#305: a request that is not a delegation's replay is not enriched")
	void requestWithoutADelegatedContextIsNotEnriched() {
		service.save(codeAuthorization("auth-4"));

		assertNotEnriched();
	}

	@Test
	@DisplayName("#305: a state-only authorization (consent-page redirect) is not enriched")
	void authorizationWithoutCodeIsNotEnriched() {
		replayOf(context("corr-5", GrantContexts.CUSTOMER, "FB_1", List.of()));

		service.save(authorization("auth-5").build());

		assertNotEnriched();
	}

	@Test
	@DisplayName("#305 review: a code is never saved with another customer's or client's context")
	void anotherCustomersContextFailsTheRequest() {
		replayOf(context("corr-6", "77", "FB_1", List.of()));

		// The code-request exception Spring's own provider throws, so either error response handler answers 400
		// server_error (#305 review), not a bare 500.
		assertThatThrownBy(() -> service.save(codeAuthorization("auth-6")))
				.isInstanceOfSatisfying(org.springframework.security.oauth2.server.authorization.authentication
								.OAuth2AuthorizationCodeRequestAuthenticationException.class,
						e -> assertThat(e.getError().getErrorCode()).isEqualTo("server_error"));
		verifyNoInteractions(delegate);
	}

	@Test
	@DisplayName("no current HTTP request (M2M call) leaves authorization unchanged")
	void noRequestPassesThrough() {
		RequestContextHolder.resetRequestAttributes();

		service.save(codeAuthorization("auth-7"));

		assertNotEnriched();
	}

	@Test
	@DisplayName("parseUuids handles null/empty/blank inputs")
	void parseUuidsBoundaryInputs() {
		assertThat(GrantContextEnrichingAuthorizationService.parseUuids(null)).isEmpty();
		assertThat(GrantContextEnrichingAuthorizationService.parseUuids("")).isEmpty();
		assertThat(GrantContextEnrichingAuthorizationService.parseUuids("   ")).isEmpty();
	}

	// --- #415: the refresh token never outlives the term ----------------------------------------------------

	private static final Instant REFRESH_ISSUED = Instant.parse("2027-02-01T10:00:00Z");
	private static final Instant REFRESH_EXPIRY = REFRESH_ISSUED.plusSeconds(400L * 86_400);
	private static final Instant TERM_START = REFRESH_ISSUED.minusSeconds(86_400);

	/** A token exchange's save: the stamped customer authorization now carrying a refresh token (with metadata). */
	private static OAuth2Authorization withRefreshToken(OAuth2Authorization.Builder builder, Instant expiresAt) {
		return builder
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB_1")
				.token(new OAuth2RefreshToken("refresh-value", REFRESH_ISSUED, expiresAt),
						metadata -> metadata.put("custom", "kept"))
				.build();
	}

	private static OAuth2Authorization.Builder termed(String id, Instant start, long duration) {
		return authorization(id)
				.attribute(GrantTerm.ATTR_TERM_START, Long.toString(start.getEpochSecond()))
				.attribute(GrantTerm.ATTR_TERM_DURATION, Long.toString(duration));
	}

	private OAuth2Authorization savedOnce() {
		ArgumentCaptor<OAuth2Authorization> cap = ArgumentCaptor.forClass(OAuth2Authorization.class);
		verify(delegate).save(cap.capture());
		return cap.getValue();
	}

	@Test
	@DisplayName("#415: a refresh token expiring after the term end is saved expiring at the end (value, issuedAt, metadata kept)")
	void refreshTokenIsCappedAtTheTermEnd() {
		long duration = 31_536_000L;
		Instant termEnd = TERM_START.plusSeconds(duration);
		OAuth2Authorization auth = withRefreshToken(termed("auth-r1", TERM_START, duration),
				termEnd.plusSeconds(86_400));

		service.save(auth);

		assertThat(savedOnce().getRefreshToken())
				.satisfies(token -> assertThat(token.getToken())
						.extracting(OAuth2RefreshToken::getTokenValue, OAuth2RefreshToken::getIssuedAt,
								OAuth2RefreshToken::getExpiresAt)
						.containsExactly("refresh-value", REFRESH_ISSUED, termEnd))
				.satisfies(token -> assertThat(token.getMetadata()).containsEntry("custom", "kept"));
	}

	@Test
	@DisplayName("#415: a refresh token that never expires (null expiresAt) is saved expiring at the term end")
	void refreshTokenWithNoExpiryIsCappedAtTheTermEnd() {
		long duration = 31_536_000L;
		Instant termEnd = TERM_START.plusSeconds(duration);
		OAuth2Authorization auth = withRefreshToken(termed("auth-r8", TERM_START, duration), null);

		service.save(auth);

		assertThat(savedOnce().getRefreshToken())
				.satisfies(token -> assertThat(token.getToken())
						.extracting(OAuth2RefreshToken::getTokenValue, OAuth2RefreshToken::getIssuedAt,
								OAuth2RefreshToken::getExpiresAt)
						.containsExactly("refresh-value", REFRESH_ISSUED, termEnd))
				.satisfies(token -> assertThat(token.getMetadata()).containsEntry("custom", "kept"));
	}

	@Test
	@DisplayName("#415 A′: a refresh token ending before the term end (the client's TTL) is extended to the term end")
	void refreshTokenEndingBeforeTheTermIsExtendedToTheTermEnd() {
		long longTerm = 500L * 86_400;
		Instant termEnd = TERM_START.plusSeconds(longTerm);
		OAuth2Authorization auth = withRefreshToken(termed("auth-r5", TERM_START, longTerm), REFRESH_EXPIRY);

		service.save(auth);

		assertThat(savedOnce().getRefreshToken())
				.satisfies(token -> assertThat(token.getToken())
						.extracting(OAuth2RefreshToken::getTokenValue, OAuth2RefreshToken::getIssuedAt,
								OAuth2RefreshToken::getExpiresAt)
						.containsExactly("refresh-value", REFRESH_ISSUED, termEnd))
				.satisfies(token -> assertThat(token.getMetadata()).containsEntry("custom", "kept"));
	}

	@Test
	@DisplayName("#415 A′: a no-end term (duration 0) saves its refresh token with no expiry (value, issuedAt, metadata kept)")
	void noEndTermRefreshTokenNeverExpires() {
		OAuth2Authorization auth = withRefreshToken(termed("auth-r2", TERM_START, 0), REFRESH_EXPIRY);

		service.save(auth);

		assertThat(savedOnce().getRefreshToken())
				.satisfies(token -> assertThat(token.getToken())
						.extracting(OAuth2RefreshToken::getTokenValue, OAuth2RefreshToken::getIssuedAt,
								OAuth2RefreshToken::getExpiresAt)
						.containsExactly("refresh-value", REFRESH_ISSUED, null))
				.satisfies(token -> assertThat(token.getMetadata()).containsEntry("custom", "kept"))
				.returns(true, OAuth2Authorization.Token::isActive);
	}

	@Test
	@DisplayName("#415 A′: rotation (reuseRefreshTokens false) saves each newly generated refresh token for the term")
	void rotatedRefreshTokenIsSavedForTheTerm() {
		long duration = 3L * 31_536_000L;
		Instant termEnd = TERM_START.plusSeconds(duration);
		service.save(withRefreshToken(termed("auth-r9", TERM_START, duration), REFRESH_EXPIRY));
		OAuth2Authorization first = savedOnce();
		org.mockito.Mockito.clearInvocations(delegate);
		// the refresh_token grant with rotation: a new value from the generator, with the client's TTL
		Instant rotatedIssued = REFRESH_ISSUED.plusSeconds(86_400);
		OAuth2Authorization rotated = OAuth2Authorization.from(first)
				.token(new OAuth2RefreshToken("rotated-value", rotatedIssued, rotatedIssued.plusSeconds(3_600)))
				.build();

		service.save(rotated);

		assertThat(savedOnce().getRefreshToken().getToken())
				.extracting(OAuth2RefreshToken::getTokenValue, OAuth2RefreshToken::getIssuedAt,
						OAuth2RefreshToken::getExpiresAt)
				.containsExactly("rotated-value", rotatedIssued, termEnd);
	}

	@Test
	@DisplayName("#415: no term or a non-customer authorization: untouched")
	void refreshTokenOtherwiseUntouched() {
		java.util.Map<String, OAuth2Authorization> cases = java.util.Map.of(
				"no term", withRefreshToken(authorization("auth-r3"), REFRESH_EXPIRY),
				"non-customer", authorization("auth-r4")
						.token(new OAuth2RefreshToken("refresh-value", REFRESH_ISSUED, REFRESH_EXPIRY)).build());

		assertThat(cases).allSatisfy((name, auth) -> {
			org.mockito.Mockito.clearInvocations(delegate);
			service.save(auth);
			assertThat(savedOnce()).as(name).isSameAs(auth);
		});
	}

	@Test
	@DisplayName("#415: a term that ended before the refresh token was issued is refused, nothing saved")
	void termEndedBeforeTheRefreshTokenIsRefused() {
		OAuth2Authorization auth = withRefreshToken(termed("auth-r7", TERM_START, 3600), REFRESH_EXPIRY);

		assertThatThrownBy(() -> service.save(auth))
				.isInstanceOfSatisfying(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class,
						e -> assertThat(e.getError().getErrorCode()).isEqualTo("server_error"));
		verifyNoInteractions(delegate);
	}

	@Test
	@DisplayName("#415: idempotent, as with reuseRefreshTokens(true): a second save of the termed authorization changes nothing")
	void cappingIsIdempotent() {
		java.util.Map<String, OAuth2Authorization> cases = java.util.Map.of(
				"with an end", withRefreshToken(termed("auth-r6", TERM_START, 31_536_000L), REFRESH_EXPIRY),
				"no end", withRefreshToken(termed("auth-r10", TERM_START, 0), REFRESH_EXPIRY));

		assertThat(cases).allSatisfy((name, auth) -> {
			org.mockito.Mockito.clearInvocations(delegate);
			service.save(auth);
			OAuth2Authorization first = savedOnce();
			org.mockito.Mockito.clearInvocations(delegate);
			service.save(first);
			assertThat(savedOnce()).as(name).isSameAs(first);
		});
	}

	private void assertNotEnriched() {
		ArgumentCaptor<OAuth2Authorization> cap = ArgumentCaptor.forClass(OAuth2Authorization.class);
		verify(delegate).save(cap.capture());
		assertThat(cap.getValue().<String>getAttribute(
				GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE)).isNull();
	}

	private static OAuth2Authorization codeAuthorization(String id) {
		Instant now = Instant.now();
		return authorization(id)
				.token(new OAuth2AuthorizationCode("code-" + id, now, now.plusSeconds(300)))
				.build();
	}

	private static OAuth2Authorization.Builder authorization(String id) {
		RegisteredClient client = RegisteredClient.withId(REGISTERED_CLIENT_ID)
				.clientId("tp-1")
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri("https://tp.example/cb")
				.scope("FB_1")
				.build();
		return OAuth2Authorization.withRegisteredClient(client)
				.id(id)
				.principalName(GrantContexts.CUSTOMER)
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE);
	}
}
