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

package org.greenbuttonalliance.espi.authserver.grant;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocations;
import org.greenbuttonalliance.espi.handoff.HandoffTerm;
import org.greenbuttonalliance.espi.handoff.InvalidHandoffException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationCode;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Wraps the standard {@code JdbcOAuth2AuthorizationService} to stamp ESPI grant context onto each
 * new {@code OAuth2Authorization}'s attribute map at code-issue time.
 *
 * <h2>Flow</h2>
 * <ol>
 *   <li>Customer returns from DC's Authorization Screen; {@code AuthorizeContinueController}
 *       writes a {@link GrantContext} into the HTTP session via
 *       {@link GrantContextSessionStore} and redirects to {@code /oauth2/authorize}.</li>
 *   <li>Spring AS's {@code OAuth2AuthorizationCodeRequestAuthenticationProvider} runs inside that
 *       request, builds an {@link OAuth2Authorization} carrying the freshly-minted authorization
 *       code, and calls {@link #save(OAuth2Authorization)}.</li>
 *   <li>This wrapper sees the save of the authorization carrying the code, takes the {@link GrantContext}
 *       the replay of its delegation took from the session
 *       ({@link GrantContextSessionStore#DELEGATED_CONTEXT_ATTRIBUTE}, #305), checks it is this client's and
 *       customer's (or fails the request), and rebuilds the authorization with the grant context as attributes
 *       before delegating to the underlying JDBC service.</li>
 * </ol>
 *
 * <h2>Why attributes?</h2>
 * {@code OAuth2Authorization.attributes} is Spring AS's designed extension point for
 * "auxiliary state attached to the authorization aggregate." The {@code JdbcOAuth2Authorization
 * Service} persists the map to the JSON {@code attributes} column automatically, so the values
 * survive JVM restart and are accessible at {@code /oauth2/token} time without any additional
 * infrastructure.
 *
 * <h2>Serialization</h2>
 * All values stored as {@code String} (the term's epoch seconds and duration too, as decimal Strings: a JSON
 * number comes back as an Integer or a Long as Jackson picks). The JDBC store uses Jackson with a curated allow-list of
 * types; sticking to {@code String} avoids needing custom mixins. Collections become
 * {@code ;}-delimited; consumers split at read time.
 *
 * <h2>Idempotency</h2>
 * Spring AS calls {@code save()} repeatedly across the authorization lifecycle (code issue, token
 * exchange, token use). Only the replay request carries the context, and an authorization already stamped is
 * left alone; later saves (token exchange, token use) see no context and pass through.
 *
 * <h2>An authorization removed during its exchange or refresh (#429, PR #435 rounds 1-2, owner 2026-12-30)</h2>
 * An admin can remove a customer grant's authorization (revoke one token, revoke all of a client's tokens, delete the
 * client) while a code exchange of that grant is waiting on the Data Custodian's {@code subscriptions} provisioning.
 * The admin's revocation then reaches the DC before the DC has saved the grant, the DC answers its own {@code 404}
 * and the outbox row ends. Spring Authorization Server's {@code JdbcOAuth2AuthorizationService.save} would then find
 * no row and insert the authorization again, and {@code token-issued} would activate the grant: live on both sides,
 * nothing pending. So every save of a customer grant that carries an access token (the code exchange, a refresh, a
 * token revocation; not the first save at the authorization request) first locks the stored row
 * ({@code SELECT ... FOR UPDATE}, {@link StoredAuthorizationLock}) in this decorator's transaction:
 * <ul>
 *   <li>the row is there: the save goes on as before, holding the lock, so an admin delete that arrives now waits
 *       and runs after this commit; its revocation then reaches a DC that knows the grant;</li>
 *   <li>the row is gone: it is never inserted again. A code exchange queues {@code exchange_refused} in that
 *       transaction (provisioning precedes the save, so the DC knows the grant by now and ends the PENDING grant),
 *       a refresh queues nothing (the admin's revocation already reached a DC that knew the grant); after the
 *       commit the token request is refused with {@code invalid_grant} "The authorization was revoked". A save that
 *       only invalidates a token (a {@code /oauth2/revoke}, a code replay) has nothing left to end and returns.</li>
 * </ul>
 * There is deliberately no time window on the DC's {@code 404} (the earlier fix, commit 0f257b78, removed): it
 * depended on guessing how long an exchange takes, and still let the AS re-insert the revoked authorization. The
 * DC's own fixed {@code 404} ends an outbox row at once. Settled; do not re-raise without a new failure case.
 *
 * <h2>One code redeemed on two servers at once (#440)</h2>
 * Spring Authorization Server claims a code before it issues tokens, but in memory: two Authorization Servers that
 * share this database can each claim it. Under the row lock, a code exchange therefore reads the stored authorization
 * again: when its code is already used, the other exchange saved first. RFC 6749 §4.1.2 wants the tokens issued for
 * that code revoked, so the authorization is removed, {@code exchange_refused} is queued in the same transaction, and
 * this request is refused with the same {@code invalid_grant}. A refresh, and a save that only invalidates a token
 * (Spring's own replay handling), are not checked for it: their stored code is rightly used. When the two exchanges
 * reach the Data Custodian at the same instant, one fails there and never gets here: only the other has tokens, and
 * those stay until the code is presented again (#474).
 *
 * <h2>A refresh token revoked or replaced during its refresh (PR #473)</h2>
 * A refresh saves the authorization it loaded before it called the Data Custodian. Under the row lock it therefore
 * checks that the stored refresh token is still the one it presented, and not invalidated. Otherwise it would write a
 * token the customer or Third Party has revoked ({@code /oauth2/revoke}) back as valid, or, for a client whose refresh
 * token rotates, overwrite the tokens another server issued for the same refresh token. It is refused with
 * {@code invalid_grant}; what is stored stays and nothing is queued: a revocation queued its own, and a second use of
 * a rotated token does not end the grant, because a Third Party can send two refreshes at once by accident (#404).
 */
@Slf4j
public class GrantContextEnrichingAuthorizationService implements OAuth2AuthorizationService {

	public static final String ATTR_RETAIL_CUSTOMER_ID = "espi.retail_customer_id";
	public static final String ATTR_GRANTED_SCOPE = "espi.granted_scope";
	public static final String ATTR_SELECTED_USAGE_POINT_IDS = "espi.selected_usage_point_ids";
	public static final String ATTR_CORRELATION_ID = "espi.correlation_id";

	/** The error of a token request whose authorization was removed while it ran (see the class). */
	static final String AUTHORIZATION_REVOKED = "The authorization was revoked";

	/** The error of a refresh whose refresh token was revoked or replaced while it ran: no hint which. */
	static final String REFRESH_TOKEN_ENDED = "The refresh token is no longer valid";

	/**
	 * Locks the stored row of an authorization for the rest of the caller's transaction (see the class).
	 */
	@FunctionalInterface
	public interface StoredAuthorizationLock {

		/** The lock on Spring Authorization Server's {@code oauth2_authorization} table (H2, MySQL, PostgreSQL). */
		String LOCK_SQL = "SELECT id FROM oauth2_authorization WHERE id = ? FOR UPDATE";

		/** @return false when there is no stored row with this id */
		boolean lock(String authorizationId);

		/** The lock through the {@code JdbcTemplate} of the delegate {@code JdbcOAuth2AuthorizationService}. */
		static StoredAuthorizationLock jdbc(JdbcOperations jdbc) {
			return id -> !jdbc.queryForList(LOCK_SQL, String.class, id).isEmpty();
		}
	}

	private final OAuth2AuthorizationService delegate;
	private final GrantRevocations revocations;
	private final TransactionOperations transactions;
	private final StoredAuthorizationLock storedAuthorizations;
	private final Clock clock;

	/**
	 * @param revocations          queues a grant's revocation at the Data Custodian (#429)
	 * @param transactions         runs a write that ends a customer grant and the queueing of its revocation as one
	 *                             transaction (joining the caller's, if one is open), and a customer grant's token save
	 *                             with the lock on its stored row; on the delegate's {@code DataSource}
	 * @param storedAuthorizations locks the stored row, in {@code transactions}
	 */
	public GrantContextEnrichingAuthorizationService(OAuth2AuthorizationService delegate,
			GrantRevocations revocations, TransactionOperations transactions,
			StoredAuthorizationLock storedAuthorizations) {
		this(delegate, revocations, transactions, storedAuthorizations, Clock.systemUTC());
	}

	GrantContextEnrichingAuthorizationService(OAuth2AuthorizationService delegate, GrantRevocations revocations,
			TransactionOperations transactions, StoredAuthorizationLock storedAuthorizations, Clock clock) {
		this.delegate = delegate;
		this.revocations = revocations;
		this.transactions = transactions;
		this.storedAuthorizations = storedAuthorizations;
		this.clock = clock;
	}

	/**
	 * The correlation id of a customer grant: an authorization whose {@link #ATTR_GRANTED_SCOPE} and
	 * {@link #ATTR_CORRELATION_ID} are both present and non-blank. Anything else (a client access token, an
	 * authorization not yet stamped) is not one.
	 */
	public static Optional<String> customerGrantCorrelationId(String grantedScope, String correlationId) {
		if (grantedScope == null || grantedScope.isBlank() || correlationId == null || correlationId.isBlank()) {
			return Optional.empty();
		}
		return Optional.of(correlationId);
	}

	/** {@link #customerGrantCorrelationId(String, String)} of an authorization's attributes. */
	public static Optional<String> customerGrantCorrelationId(OAuth2Authorization authorization) {
		return customerGrantCorrelationId(authorization.getAttribute(ATTR_GRANTED_SCOPE),
				authorization.getAttribute(ATTR_CORRELATION_ID));
	}

	/**
	 * Saves the authorization. #429: when the save ends a customer grant's refresh token (the saved refresh token is
	 * invalidated and the stored one is present and valid, whatever its value: {@code /oauth2/revoke} of the refresh
	 * token, or an authorization-code replay), its revocation is queued for the Data Custodian in the same
	 * transaction as the save. A refresh, whether it keeps the refresh token or rotates it, saves a valid refresh
	 * token, and a revocation of the access token alone leaves it valid: both end nothing and queue nothing.
	 *
	 * <p>A customer grant's save that carries an access token locks its stored row first, and is refused when the
	 * row is gone (an authorization removed during its exchange or refresh), when it is a code exchange and the
	 * stored code is already used (#440), or when it is a refresh and the stored refresh token was revoked or replaced:
	 * see the class.</p>
	 *
	 * @throws OAuth2AuthenticationException {@code invalid_grant}, after the transaction committed, when a code
	 *                                        exchange's or a refresh's authorization was removed meanwhile, the code
	 *                                        was redeemed by another exchange, or the refresh token was revoked or
	 *                                        replaced meanwhile
	 */
	@Override
	public void save(OAuth2Authorization authorization) {
		OAuth2Authorization toSave = refreshTokenForTerm(maybeEnrich(authorization));
		Optional<String> correlationId = customerGrantCorrelationId(toSave);
		OAuth2Authorization.Token<OAuth2AccessToken> accessToken = toSave.getAccessToken();
		if (correlationId.isEmpty() || accessToken == null) {
			// not a customer grant, or its first save at the authorization request: no lock, no transaction of its own
			delegate.save(toSave);
			return;
		}
		OAuth2Authorization.Token<OAuth2RefreshToken> refreshToken = toSave.getRefreshToken();
		boolean endsARefreshToken = refreshToken != null && refreshToken.isInvalidated();
		boolean invalidatesOnly = endsARefreshToken || accessToken.isInvalidated();
		boolean codeExchange = !invalidatesOnly && isGrantType(AuthorizationGrantType.AUTHORIZATION_CODE);
		boolean refresh = !invalidatesOnly && isGrantType(AuthorizationGrantType.REFRESH_TOKEN);
		// null when saved, else why not
		String refusal = transactions.execute(status -> {
			if (!storedAuthorizations.lock(toSave.getId())) {
				// removed meanwhile (see the class): never insert it again
				if (codeExchange) {
					log.debug("Authorization of correlation_id={} removed during its code exchange; queueing"
							+ " exchange_refused", correlationId.get());
					revocations.revoke(correlationId.get(), GrantRevocationReason.EXCHANGE_REFUSED);
				}
				return AUTHORIZATION_REVOKED;
			}
			OAuth2Authorization stored = codeExchange || refresh || endsARefreshToken
					? delegate.findById(toSave.getId()) : null;
			if (codeExchange && holdsAUsedCode(stored)) {
				// another exchange of this code saved first (see the class): its tokens end too
				log.warn("Authorization code redeemed twice; removing authorization id={}", toSave.getId());
				delegate.remove(stored);
				revocations.revoke(correlationId.get(), GrantRevocationReason.EXCHANGE_REFUSED);
				return AUTHORIZATION_REVOKED;
			}
			if (refresh && !holdsThePresentedRefreshToken(stored)) {
				// revoked, or replaced by another refresh, meanwhile (see the class): what is stored stays
				return REFRESH_TOKEN_ENDED;
			}
			boolean endsTheGrant = endsARefreshToken && holdsAValidRefreshToken(stored);
			delegate.save(toSave);
			if (endsTheGrant) {
				log.debug("Refresh token of correlation_id={} revoked; queueing the grant's revocation",
						correlationId.get());
				revocations.revoke(correlationId.get(), GrantRevocationReason.REFRESH_TOKEN_REVOKED);
			}
			return null;
		});
		if (refusal != null && !invalidatesOnly) {
			// after the commit, so the queued exchange_refused stays
			log.info("Token request refused, authorization id={} changed while it ran: {}", toSave.getId(), refusal);
			throw invalidGrant(refusal);
		}
	}

	/** {@code invalid_grant} for a token request whose authorization was removed while it ran (see the class). */
	public static OAuth2AuthenticationException authorizationRevoked() {
		return invalidGrant(AUTHORIZATION_REVOKED);
	}

	private static OAuth2AuthenticationException invalidGrant(String description) {
		return new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_GRANT, description, null));
	}

	/** Whether the stored refresh token is the one this refresh presented, and was not revoked meanwhile. */
	private static boolean holdsThePresentedRefreshToken(OAuth2Authorization stored) {
		HttpServletRequest request = GrantContextSessionStore.currentRequest();
		return request != null && holdsAValidRefreshToken(stored) && stored.getRefreshToken().getToken().getTokenValue()
				.equals(request.getParameter(OAuth2ParameterNames.REFRESH_TOKEN));
	}

	/** Whether the stored authorization's code was already exchanged (or otherwise invalidated). */
	private static boolean holdsAUsedCode(OAuth2Authorization stored) {
		if (stored == null) {
			return false;
		}
		OAuth2Authorization.Token<OAuth2AuthorizationCode> code = stored.getToken(OAuth2AuthorizationCode.class);
		return code != null && code.isInvalidated();
	}

	/**
	 * Whether this save runs in a token request of this {@code grant_type}, the check
	 * {@code EspiTokenResponseSuccessHandler} makes. The authorization itself cannot tell a code exchange: it keeps its
	 * (invalidated) code token on every later save, a refresh's included.
	 */
	private static boolean isGrantType(AuthorizationGrantType grantType) {
		HttpServletRequest request = GrantContextSessionStore.currentRequest();
		return request != null && grantType.getValue().equals(request.getParameter(OAuth2ParameterNames.GRANT_TYPE));
	}

	/**
	 * Whether the stored authorization still holds a usable refresh token: present and not invalidated, whatever its
	 * value. Saving an invalidated refresh token over it ends the grant. The value is deliberately not compared: a
	 * rotating client's refresh can commit a new token B while a revocation of A is in flight, and the revocation's
	 * save then writes A invalidated over B, which ends the grant just the same (#429 security review).
	 */
	private static boolean holdsAValidRefreshToken(OAuth2Authorization stored) {
		if (stored == null) {
			return false;
		}
		OAuth2Authorization.Token<OAuth2RefreshToken> storedToken = stored.getRefreshToken();
		return storedToken != null && !storedToken.isInvalidated();
	}

	/**
	 * #415, owner ruling A′ (2026-12-29): a customer grant's refresh token lives for exactly the grant's term, with
	 * no inactivity expiry. RFC 6749 §1.5 and OAuth 2.1 §4.3: an expired access token with a valid refresh token is
	 * still a live grant, so the grant (and its refresh token) ends only with its term or a revoke.
	 *
	 * <p>When the authorization has a term (a customer grant) and a refresh token, the refresh token is saved
	 * expiring at the term's end, whether the client's {@code refreshTokenTimeToLive} would end it earlier (extended)
	 * or later or never (capped); for a no-end term (duration 0) it is saved with no expiry ({@code null}, which
	 * Spring Authorization Server reads as never expired: {@code OAuth2Authorization.Token#isExpired}, and which
	 * {@code JdbcOAuth2AuthorizationService} stores as a NULL {@code refresh_token_expires_at}). Same value, issue
	 * time and metadata (an invalidated token stays invalidated). This applies on every save, so it holds for the
	 * code exchange, for {@code reuseRefreshTokens(true)} (the kept token is already at the term's end: saved as it
	 * is) and for rotation (each newly generated token is reset to the term). Done here rather than in a token
	 * generator so every Spring Authorization Server default generator and customizer (DPoP {@code cnf} binding
	 * included) stays in place. An authorization with no term (a non-customer one, or one a refresh is refused on
	 * elsewhere) is saved as it is, as is a refresh token that already expires as the term does.</p>
	 */
	static OAuth2Authorization refreshTokenForTerm(OAuth2Authorization authorization) {
		OAuth2Authorization.Token<OAuth2RefreshToken> refreshToken = authorization.getRefreshToken();
		if (refreshToken == null) {
			return authorization;
		}
		Optional<GrantTerm> term = GrantTerm.from(authorization);
		if (term.isEmpty()) {
			return authorization;
		}
		Instant end = term.get().end().orElse(null); // null: no end, a refresh token that never expires
		OAuth2RefreshToken token = refreshToken.getToken();
		if (Objects.equals(token.getExpiresAt(), end)) {
			return authorization;
		}
		if (end != null && token.getIssuedAt() != null && !end.isAfter(token.getIssuedAt())) {
			// The term ended before the refresh token was issued; the access token customizer refuses this exchange
			// first, so this is only a guard. Refuse rather than save a refresh token that outlives the term.
			throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR,
					"The grant's term has ended", null));
		}
		Map<String, Object> metadata = refreshToken.getMetadata();
		return OAuth2Authorization.from(authorization)
				.token(new OAuth2RefreshToken(token.getTokenValue(), token.getIssuedAt(), end),
						m -> m.putAll(metadata))
				.build();
	}

	/** Removes the authorization: {@link #remove(OAuth2Authorization, GrantRevocationReason)} as an admin revoke. */
	@Override
	public void remove(OAuth2Authorization authorization) {
		remove(authorization, GrantRevocationReason.ADMIN_TOKEN_REVOKED);
	}

	/**
	 * Removes the authorization. #429: for a customer grant, its revocation is queued for the Data Custodian with
	 * {@code reason}, in the same transaction as the delete; if the delete fails, nothing is queued.
	 */
	public void remove(OAuth2Authorization authorization, GrantRevocationReason reason) {
		Optional<String> correlationId = customerGrantCorrelationId(authorization);
		if (correlationId.isEmpty()) {
			delegate.remove(authorization);
			return;
		}
		transactions.executeWithoutResult(status -> {
			delegate.remove(authorization);
			log.debug("Customer grant of correlation_id={} removed ({}); queueing its revocation",
					correlationId.get(), reason.code());
			revocations.revoke(correlationId.get(), reason);
		});
	}

	@Override
	public OAuth2Authorization findById(String id) {
		return delegate.findById(id);
	}

	@Override
	public OAuth2Authorization findByToken(String token, OAuth2TokenType tokenType) {
		return delegate.findByToken(token, tokenType);
	}

	private OAuth2Authorization maybeEnrich(OAuth2Authorization authorization) {
		// Idempotency: don't re-enrich an authorization we've already stamped.
		if (authorization.getAttribute(ATTR_GRANTED_SCOPE) != null) {
			return authorization;
		}

		// Only the authorization that carries the code: Spring AS also saves a state-only one before a
		// consent-page redirect, which must not take the context.
		if (authorization.getToken(OAuth2AuthorizationCode.class) == null) {
			return authorization;
		}

		// #305: the context the replay of its delegation took (DelegatedCustomerAuthenticationFilter), on this
		// request only. A customer is signed in only on such a replay, so a customer's code always has one.
		GrantContext ctx = GrantContextSessionStore.delegated(GrantContextSessionStore.currentRequest());
		if (ctx == null) {
			return authorization;
		}
		// #438: the correlation id at DEBUG only; the lines above DEBUG name the authorization id this one joins to it.
		log.debug("Grant context of correlation_id={} for OAuth2Authorization id={}", ctx.correlationId(),
				authorization.getId());
		if (!ctx.registeredClientId().equals(authorization.getRegisteredClientId())
				|| !ctx.principal().equals(authorization.getPrincipalName())) {
			// Never mint a code without its delegation's grant context. The authorization endpoint's error response
			// handler (ours, and Spring's default alike) answers an OAuth2AuthorizationCodeRequestAuthenticationException
			// without an authorization request with 400 server_error, as Spring's own provider does; it cannot redirect
			// to the Third Party without that request. Not a bare 500.
			log.warn("Code refused: the grant context is another client's or customer's, authorization id={}",
					authorization.getId());
			throw new OAuth2AuthorizationCodeRequestAuthenticationException(
					new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR), null);
		}

		log.info("Stamping grant context on OAuth2Authorization id={}", authorization.getId());

		// #415: the customer's term starts when the customer consented, the same conversion the continue
		// controller validated. An end that has passed by code issue (an "until" the customer outwaited) never
		// mints a code: same refusal as above.
		GrantTerm term;
		try {
			term = GrantTerm.of(HandoffTerm.parse(ctx.term()), ctx.consentTime());
			if (term.end().isPresent() && !term.end().get().isAfter(clock.instant())) {
				throw new InvalidHandoffException(HandoffTerm.INVALID_MESSAGE);
			}
		}
		catch (InvalidHandoffException e) {
			log.warn("Code refused: the grant's term cannot be applied, authorization id={}", authorization.getId());
			throw new OAuth2AuthorizationCodeRequestAuthenticationException(
					new OAuth2Error(OAuth2ErrorCodes.SERVER_ERROR), null);
		}

		OAuth2Authorization.Builder b = OAuth2Authorization.from(authorization)
				.attribute(GrantTerm.ATTR_TERM_START, Long.toString(term.start().getEpochSecond()))
				.attribute(GrantTerm.ATTR_TERM_DURATION, Long.toString(term.durationSeconds()))
				.attribute(ATTR_RETAIL_CUSTOMER_ID, String.valueOf(ctx.retailCustomerId()))
				.attribute(ATTR_GRANTED_SCOPE, ctx.approvedScope())
				.attribute(ATTR_SELECTED_USAGE_POINT_IDS, serializeUuids(ctx.selectedUsagePointIds()))
				.attribute(ATTR_CORRELATION_ID, ctx.correlationId());
		return b.build();
	}

	static String serializeUuids(List<UUID> ids) {
		if (ids == null || ids.isEmpty()) {
			return "";
		}
		return ids.stream().map(UUID::toString).collect(Collectors.joining(";"));
	}

	/**
	 * Parse the {@code ;}-delimited form back into a {@link UUID} list.
	 * Inverse of {@link #serializeUuids}. Returned for use by C4.3 consumers.
	 */
	public static List<UUID> parseUuids(String serialized) {
		if (serialized == null || serialized.isBlank()) {
			return List.of();
		}
		return java.util.Arrays.stream(serialized.split(";"))
				.filter(s -> !s.isBlank())
				.map(UUID::fromString)
				.toList();
	}

}
