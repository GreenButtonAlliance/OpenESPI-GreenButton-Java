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

import org.greenbuttonalliance.espi.authserver.AuthserverLogs;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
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

	@RegisterExtension
	final AuthserverLogs logs = new AuthserverLogs();

	@Mock
	private OAuth2AuthorizationService delegate;

	@Mock
	private GrantRevocations revocations;

	/** How many transactions are open: a fake {@code TransactionTemplate} that runs the callback in place. */
	private int openTransactions;
	private int transactionsRun;
	/** Transactions whose callback returned (committed), and those it threw out of (rolled back). */
	private int commits;
	private int rollbacks;
	private final TransactionOperations transactions = new TransactionOperations() {
		@Override
		public <T> T execute(TransactionCallback<T> action) {
			openTransactions++;
			transactionsRun++;
			try {
				T result = action.doInTransaction(new SimpleTransactionStatus());
				commits++;
				return result;
			}
			catch (RuntimeException | Error e) {
				rollbacks++;
				throw e;
			}
			finally {
				openTransactions--;
			}
		}
	};

	/** Whether the stored row is there when the save locks it, and how many transactions were open at each lock. */
	private boolean storedRowPresent = true;
	private final List<Integer> transactionsOpenAtLock = new java.util.ArrayList<>();
	private final GrantContextEnrichingAuthorizationService.StoredAuthorizationLock lock = id -> {
		transactionsOpenAtLock.add(openTransactions);
		return storedRowPresent;
	};

	private GrantContextEnrichingAuthorizationService service;
	private MockHttpServletRequest request;

	@BeforeEach
	void setUp() {
		service = new GrantContextEnrichingAuthorizationService(delegate, revocations, transactions, lock);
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
		service = new GrantContextEnrichingAuthorizationService(delegate, revocations, transactions, lock,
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
	@DisplayName("#438: a stamped and a refused code are logged with the authorization id; the correlation id is DEBUG only")
	void logsTheCorrelationIdAtDebugOnly() {
		replayOf(context("corr-438-ok", GrantContexts.CUSTOMER, "FB_1", List.of()));
		service.save(codeAuthorization("auth-stamped"));
		replayOf(context("corr-438-other", "77", "FB_1", List.of()));
		assertThatThrownBy(() -> service.save(codeAuthorization("auth-other-customer")));
		replayOf(withTerm(context("corr-438-term", GrantContexts.CUSTOMER, "FB_1", List.of()), "until:1"));
		assertThatThrownBy(() -> service.save(codeAuthorization("auth-bad-term")));

		assertThat(logs.aboveDebug()).noneMatch(line -> line.contains("corr-438"))
				.anyMatch(line -> line.startsWith("Stamping") && line.contains("auth-stamped"))
				.anyMatch(line -> line.startsWith("Code refused") && line.contains("auth-other-customer"))
				.anyMatch(line -> line.startsWith("Code refused") && line.contains("auth-bad-term"));
		// DEBUG still joins the two ids, so a grant can be followed from the AS to the DC.
		assertThat(logs.debug())
				.anyMatch(line -> line.contains("auth-stamped") && line.contains("corr-438-ok"))
				.anyMatch(line -> line.contains("auth-other-customer") && line.contains("corr-438-other"))
				.anyMatch(line -> line.contains("auth-bad-term") && line.contains("corr-438-term"));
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
		clearInvocations(delegate);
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
			clearInvocations(delegate);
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
			clearInvocations(delegate);
			service.save(auth);
			OAuth2Authorization first = savedOnce();
			clearInvocations(delegate);
			service.save(first);
			assertThat(savedOnce()).as(name).isSameAs(first);
		});
	}

	// --- #429: ending a customer grant queues its revocation at the DC, in the write's transaction ---------------

	private static final String CORRELATION_ID = "corr-429-0f3a7c91";

	/** A customer grant after its code exchange: stamped, with an access token and a refresh token. */
	private static OAuth2Authorization customerGrant(String id) {
		return withTokens(authorization(id)
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB_1")
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID, CORRELATION_ID), "refresh-value");
	}

	private static OAuth2Authorization withTokens(OAuth2Authorization.Builder builder, String refreshValue) {
		Instant issued = Instant.now();
		return builder
				.token(new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-value", issued,
						issued.plusSeconds(3600)))
				.token(new OAuth2RefreshToken(refreshValue, issued, issued.plusSeconds(86_400)))
				.build();
	}

	private static OAuth2Authorization refreshTokenInvalidated(OAuth2Authorization authorization) {
		return OAuth2Authorization.from(authorization).invalidate(authorization.getRefreshToken().getToken()).build();
	}

	/** Records whether {@code revoke} ran inside the fake transaction. */
	private final List<Integer> transactionsOpenAtRevoke = new java.util.ArrayList<>();

	private void recordTransactionAtRevoke() {
		doAnswer(invocation -> transactionsOpenAtRevoke.add(openTransactions))
				.when(revocations).revoke(anyString(), any());
	}

	@Test
	@DisplayName("#429: the refresh token going from valid to invalidated (/oauth2/revoke) queues refresh_token_revoked"
			+ " with the save, in one transaction")
	void refreshTokenRevokedQueuesTheRevocation() {
		OAuth2Authorization stored = customerGrant("auth-429-1");
		when(delegate.findById("auth-429-1")).thenReturn(stored);
		recordTransactionAtRevoke();
		OAuth2Authorization revoked = refreshTokenInvalidated(stored);

		service.save(revoked);

		InOrder order = inOrder(delegate, revocations);
		order.verify(delegate).findById("auth-429-1");
		order.verify(delegate).save(revoked);
		order.verify(revocations).revoke(CORRELATION_ID, GrantRevocationReason.REFRESH_TOKEN_REVOKED);
		assertThat(transactionsOpenAtRevoke).containsExactly(1);
	}

	@Test
	@DisplayName("#429 security review: a revocation of A saved over a rotated, valid B (a refresh committed meanwhile)"
			+ " ends the grant and queues refresh_token_revoked")
	void invalidatingSaveOverARotatedTokenQueuesTheRevocation() {
		OAuth2Authorization tokenA = customerGrant("auth-429-11");
		OAuth2Authorization storedB = withTokens(OAuth2Authorization.from(tokenA), "rotated-value-b");
		when(delegate.findById("auth-429-11")).thenReturn(storedB);
		OAuth2Authorization revokedA = refreshTokenInvalidated(tokenA);

		service.save(revokedA);

		InOrder order = inOrder(delegate, revocations);
		order.verify(delegate).save(revokedA);
		order.verify(revocations).revoke(CORRELATION_ID, GrantRevocationReason.REFRESH_TOKEN_REVOKED);
		verifyNoMoreInteractions(revocations);
	}

	@Test
	@DisplayName("#429: a save that ends no refresh token queues nothing (access token only revoked; normal refresh,"
			+ " kept or rotated; refresh token already invalidated)")
	void savesThatEndNoRefreshTokenQueueNothing() {
		OAuth2Authorization stored = customerGrant("auth-429-2");
		OAuth2Authorization rotated = withTokens(OAuth2Authorization.from(stored), "rotated-value");
		java.util.Map<String, OAuth2Authorization[]> cases = java.util.Map.of(
				// stored, saved
				"access token only", new OAuth2Authorization[] {stored,
						OAuth2Authorization.from(stored).invalidate(stored.getAccessToken().getToken()).build()},
				"refresh, token kept", new OAuth2Authorization[] {stored, OAuth2Authorization.from(stored).build()},
				"refresh, token rotated", new OAuth2Authorization[] {stored, rotated},
				"already invalidated", new OAuth2Authorization[] {refreshTokenInvalidated(stored),
						refreshTokenInvalidated(stored)},
				"not stored", new OAuth2Authorization[] {null, refreshTokenInvalidated(stored)});

		assertThat(cases).allSatisfy((name, pair) -> {
			reset(delegate);
			lenient().when(delegate.findById("auth-429-2")).thenReturn(pair[0]);
			service.save(pair[1]);
			verify(delegate).save(pair[1]);
		});
		verifyNoInteractions(revocations);
	}

	@Test
	@DisplayName("#429: an authorization that is not a customer grant never queues a revocation and is not read back")
	void nonCustomerAuthorizationQueuesNothing() {
		java.util.Map<String, OAuth2Authorization> cases = java.util.Map.of(
				"client credentials", withTokens(authorization("auth-429-3"), "refresh-3"),
				"no correlation id", withTokens(authorization("auth-429-4")
						.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB_1"), "refresh-4"),
				"blank correlation id", withTokens(authorization("auth-429-5")
						.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB_1")
						.attribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID, " "), "refresh-5"),
				"blank granted scope", withTokens(authorization("auth-429-6")
						.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, " ")
						.attribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID, CORRELATION_ID),
						"refresh-6"));

		assertThat(cases).allSatisfy((name, auth) -> {
			service.save(refreshTokenInvalidated(auth));
			service.remove(auth);
		});
		verify(delegate, never()).findById(anyString());
		verifyNoInteractions(revocations);
	}

	@Test
	@DisplayName("#429: a failing save queues nothing")
	void failingSaveQueuesNothing() {
		OAuth2Authorization stored = customerGrant("auth-429-7");
		when(delegate.findById("auth-429-7")).thenReturn(stored);
		OAuth2Authorization revoked = refreshTokenInvalidated(stored);
		doThrow(new IllegalStateException("database down")).when(delegate).save(revoked);

		assertThatThrownBy(() -> service.save(revoked)).isInstanceOf(IllegalStateException.class);
		verifyNoInteractions(revocations);
	}

	@Test
	@DisplayName("#429: removing a customer grant queues admin_token_revoked by default, or the reason given, with the"
			+ " delete, in one transaction")
	void removeQueuesTheRevocation() {
		recordTransactionAtRevoke();
		OAuth2Authorization grant = customerGrant("auth-429-8");

		service.remove(grant);
		service.remove(grant, GrantRevocationReason.EXCHANGE_REFUSED);

		InOrder order = inOrder(delegate, revocations);
		order.verify(delegate).remove(grant);
		order.verify(revocations).revoke(CORRELATION_ID, GrantRevocationReason.ADMIN_TOKEN_REVOKED);
		order.verify(delegate).remove(grant);
		order.verify(revocations).revoke(CORRELATION_ID, GrantRevocationReason.EXCHANGE_REFUSED);
		assertThat(transactionsOpenAtRevoke).containsExactly(1, 1);
	}

	@Test
	@DisplayName("#429: a failing remove queues nothing")
	void failingRemoveQueuesNothing() {
		OAuth2Authorization grant = customerGrant("auth-429-9");
		doThrow(new IllegalStateException("database down")).when(delegate).remove(grant);

		assertThatThrownBy(() -> service.remove(grant, GrantRevocationReason.ADMIN_TOKEN_REVOKED))
				.isInstanceOf(IllegalStateException.class);
		verifyNoInteractions(revocations);
	}

	@Test
	@DisplayName("#429: a client credentials save and a customer grant's first save (its code) open no transaction"
			+ " and lock nothing")
	void savesWithoutACustomerGrantsTokenOpenNoTransaction() {
		OAuth2Authorization clientCredentials = withTokens(authorization("auth-429-10"), "refresh-10");
		OAuth2Authorization codeOnly = OAuth2Authorization.from(codeAuthorization("auth-429-12"))
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE, "FB_1")
				.attribute(GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID, CORRELATION_ID)
				.build();
		storedRowPresent = false; // a lock would refuse them: these must never take it

		service.save(clientCredentials);
		service.save(codeOnly);

		verify(delegate).save(clientCredentials);
		verify(delegate).save(codeOnly);
		assertThat(List.of(transactionsRun, transactionsOpenAtLock.size())).containsExactly(0, 0);
		verifyNoInteractions(revocations);
	}

	// --- #429, PR #435 round 2 (owner 2026-12-30): an authorization removed during its exchange or refresh ---------

	/** The code exchange's save: the customer grant's new tokens, its code invalidated, on a grant_type=authorization_code request. */
	private OAuth2Authorization codeExchangeSave(String id) {
		request.setParameter("grant_type", "authorization_code");
		OAuth2Authorization grant = customerGrant(id);
		Instant now = Instant.now();
		return OAuth2Authorization.from(grant)
				.token(new OAuth2AuthorizationCode("code-" + id, now, now.plusSeconds(300)),
						metadata -> metadata.put(OAuth2Authorization.Token.INVALIDATED_METADATA_NAME, true))
				.build();
	}

	@Test
	@DisplayName("#429 round 2: a code exchange's save locks the stored row in its transaction, then saves as before")
	void codeExchangeLocksTheRowThenSaves() {
		OAuth2Authorization exchange = codeExchangeSave("auth-429-20");

		service.save(exchange);

		verify(delegate).save(exchange);
		assertThat(transactionsOpenAtLock).containsExactly(1);
		assertThat(List.of(commits, rollbacks)).containsExactly(1, 0);
		verifyNoInteractions(revocations);
	}

	@Test
	@DisplayName("#429 round 2: a code exchange whose authorization was removed is not saved again, queues"
			+ " exchange_refused in a committed transaction and is then refused with invalid_grant")
	void codeExchangeOfARemovedAuthorizationIsRefused() {
		OAuth2Authorization exchange = codeExchangeSave("auth-429-21");
		storedRowPresent = false;
		recordTransactionAtRevoke();

		assertThatThrownBy(() -> service.save(exchange))
				.isInstanceOfSatisfying(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(org.springframework.security.oauth2.core.OAuth2Error::getErrorCode,
										org.springframework.security.oauth2.core.OAuth2Error::getDescription)
								.containsExactly("invalid_grant", "The authorization was revoked"));

		verify(delegate, never()).save(any());
		verify(revocations).revoke(CORRELATION_ID, GrantRevocationReason.EXCHANGE_REFUSED);
		// queued inside the transaction, which committed: the exception came after it
		assertThat(transactionsOpenAtRevoke).containsExactly(1);
		assertThat(List.of(commits, rollbacks, openTransactions)).containsExactly(1, 0, 0);
	}

	@Test
	@DisplayName("#440: a code exchange whose stored code was already used is not saved: the stored authorization is"
			+ " removed and exchange_refused queued in one committed transaction, then invalid_grant")
	void codeExchangeOfAUsedCodeIsRefusedAndEndsTheGrant() {
		OAuth2Authorization exchange = codeExchangeSave("auth-440-1");
		OAuth2Authorization storedByAnotherServer = codeExchangeSave("auth-440-1");
		when(delegate.findById("auth-440-1")).thenReturn(storedByAnotherServer);
		recordTransactionAtRevoke();

		assertThatThrownBy(() -> service.save(exchange))
				.isInstanceOfSatisfying(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class,
						e -> assertThat(e.getError())
								.extracting(org.springframework.security.oauth2.core.OAuth2Error::getErrorCode,
										org.springframework.security.oauth2.core.OAuth2Error::getDescription)
								.containsExactly("invalid_grant", "The authorization was revoked"));

		verify(delegate, never()).save(any());
		verify(delegate).remove(storedByAnotherServer);
		verify(revocations).revoke(CORRELATION_ID, GrantRevocationReason.EXCHANGE_REFUSED);
		assertThat(transactionsOpenAtRevoke).containsExactly(1);
		assertThat(List.of(commits, rollbacks, openTransactions)).containsExactly(1, 0, 0);
		assertThat(logs.aboveDebug()).anyMatch(line -> line.contains("auth-440-1"))
				.noneMatch(line -> line.contains(CORRELATION_ID) || line.contains("code-auth-440-1"));
	}

	@Test
	@DisplayName("#440: a refresh, and a replay's invalidating save, still save over a row whose code was used")
	void onlyACodeExchangeIsRefusedForAUsedCode() {
		OAuth2Authorization stored = codeExchangeSave("auth-440-2");
		lenient().when(delegate.findById("auth-440-2")).thenReturn(stored);

		service.save(refreshTokenInvalidated(stored)); // Spring's replay handling, on the exchange's own request
		request.setParameter("grant_type", "refresh_token");
		request.setParameter("refresh_token", "refresh-value");
		service.save(stored);

		verify(delegate, times(2)).save(any());
		verify(delegate, never()).remove(any());
	}

	@Test
	@DisplayName("PR #473: a refresh is not saved over a stored refresh token that was revoked, or replaced by another"
			+ " refresh, meanwhile: invalid_grant, nothing saved, removed or queued")
	void refreshOfARevokedOrReplacedTokenIsRefused() {
		request.setParameter("grant_type", "refresh_token");
		request.setParameter("refresh_token", "refresh-value");
		OAuth2Authorization loaded = customerGrant("auth-473-1");
		java.util.Map<String, OAuth2Authorization> storedMeanwhile = java.util.Map.of(
				"revoked", refreshTokenInvalidated(loaded),
				"replaced", withTokens(OAuth2Authorization.from(loaded), "another-refresh-value"));

		assertThat(storedMeanwhile).allSatisfy((name, stored) -> {
			when(delegate.findById("auth-473-1")).thenReturn(stored);
			assertThatThrownBy(() -> service.save(withTokens(OAuth2Authorization.from(loaded), "my-new-refresh-value")))
					.isInstanceOfSatisfying(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class,
							e -> assertThat(e.getError())
									.extracting(org.springframework.security.oauth2.core.OAuth2Error::getErrorCode,
											org.springframework.security.oauth2.core.OAuth2Error::getDescription)
									.containsExactly("invalid_grant", "The refresh token is no longer valid"));
		});

		verify(delegate, never()).save(any());
		verify(delegate, never()).remove(any());
		verifyNoInteractions(revocations);
		assertThat(logs.aboveDebug()).anyMatch(line -> line.contains("auth-473-1"))
				.noneMatch(line -> line.contains(CORRELATION_ID) || line.contains("refresh-value"));
	}

	@Test
	@DisplayName("PR #473: a refresh that presents the stored, valid refresh token is saved, kept or rotated")
	void refreshOfTheStoredTokenIsSaved() {
		request.setParameter("grant_type", "refresh_token");
		request.setParameter("refresh_token", "refresh-value");
		OAuth2Authorization stored = customerGrant("auth-473-2");
		when(delegate.findById("auth-473-2")).thenReturn(stored);

		service.save(OAuth2Authorization.from(stored).build());
		service.save(withTokens(OAuth2Authorization.from(stored), "rotated-value"));

		verify(delegate, times(2)).save(any());
		verifyNoInteractions(revocations);
	}

	@Test
	@DisplayName("#429 round 2: a refresh whose authorization was removed is not saved again, queues nothing and is"
			+ " refused with invalid_grant")
	void refreshOfARemovedAuthorizationIsRefused() {
		request.setParameter("grant_type", "refresh_token");
		OAuth2Authorization refreshed = withTokens(OAuth2Authorization.from(customerGrant("auth-429-22")),
				"rotated-value");
		storedRowPresent = false;

		assertThatThrownBy(() -> service.save(refreshed))
				.isInstanceOfSatisfying(org.springframework.security.oauth2.core.OAuth2AuthenticationException.class,
						e -> assertThat(e.getError().getErrorCode()).isEqualTo("invalid_grant"));

		verify(delegate, never()).save(any());
		verifyNoInteractions(revocations);
		assertThat(List.of(commits, rollbacks)).containsExactly(1, 0);
	}

	@Test
	@DisplayName("#429 round 2: a save that only invalidates a token of a removed authorization (/oauth2/revoke, a code"
			+ " replay) saves nothing, queues nothing and does not fail")
	void invalidatingSaveOfARemovedAuthorizationDoesNothing() {
		request.setParameter("grant_type", "authorization_code"); // a code replay's invalidation runs on the exchange
		OAuth2Authorization grant = customerGrant("auth-429-23");
		storedRowPresent = false;

		service.save(refreshTokenInvalidated(grant));
		service.save(OAuth2Authorization.from(grant).invalidate(grant.getAccessToken().getToken()).build());

		verify(delegate, never()).save(any());
		verify(delegate, never()).findById(anyString());
		verifyNoInteractions(revocations);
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
