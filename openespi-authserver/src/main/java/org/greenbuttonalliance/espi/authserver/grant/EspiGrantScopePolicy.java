/*
 *
 *        Copyright (c) 2026 Green Button Alliance, Inc.
 *
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.authserver.grant;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationCodeRequestAuthenticationValidator;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientCredentialsAuthenticationContext;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientCredentialsAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientCredentialsAuthenticationValidator;
import org.springframework.util.StringUtils;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Which grant may yield which scopes (#251). Spring Authorization Server only checks that a requested
 * scope is registered for the client, whatever the grant, so a client registered for both
 * {@code client_credentials} and a customer Function Block scope could otherwise mint a customer-data
 * token with no customer consent. ESPI keeps the token kinds apart, and both rules are allowlists that
 * fail closed:
 * <ul>
 *   <li><b>client_credentials</b> (client access token, registration-token renewal, infrastructure
 *       clients) may yield only the exact {@link #ADMINISTRATIVE_SCOPES} strings.</li>
 *   <li><b>authorization_code</b> (customer consent) may yield only {@code openid} / {@code profile}
 *       and ESPI customer data scopes: scopes that, parsed the way the Data Custodian parses them
 *       ({@code EspiScope}: {@code ;}-separated, trimmed, case-insensitive {@code FB} key, {@code _}-separated
 *       integers), name at least one Function Block and only {@link #CUSTOMER_DATA_FUNCTION_BLOCKS}.</li>
 * </ul>
 * In ESPI practice {@code FB=34_35}, {@code FB=66_67} and {@code FB=34_35_66_67} are the unique Function Block
 * combinations that mean "client access token" and {@code FB=36_40} means "registration access token"; every other
 * {@code FB=} scope is a customer scope. None of the four can pass the customer rule, because FB 34, 36 and 66 are
 * not customer data Function Blocks. A client_credentials request carries at most one {@code FB=} term,
 * and {@code FB=36_40} only alone.
 * Refresh tokens can only narrow the scopes of the grant they came from, so they need no rule here.
 */
public final class EspiGrantScopePolicy {

    private static final String ENERGY_BULK = "FB=34_35";
    private static final String RETAIL_CUSTOMER_BULK = "FB=66_67";
    private static final String ENERGY_AND_RETAIL_CUSTOMER_BULK = "FB=34_35_66_67";

    /**
     * The Third Party's client access token scopes ({@code client_credentials}, #202): energy Bulk
     * ({@code FB=34_35}), Retail Customer Bulk ({@code FB=66_67}) or both. A request carries at most one
     * {@code FB=} term. The AS keeps its own copy of these strings: it does not depend on openespi-common.
     */
    public static final Set<String> CLIENT_ACCESS_TOKEN_SCOPES =
            Set.of(ENERGY_BULK, RETAIL_CUSTOMER_BULK, ENERGY_AND_RETAIL_CUSTOMER_BULK);

    /** Scope that renews an expired registration access token (ESPI {@code FB=36_40}). */
    public static final String REGISTRATION_RENEWAL_SCOPE = "FB=36_40";

    /** The only scopes {@code client_credentials} may yield. Never granted through a customer's consent. */
    public static final Set<String> ADMINISTRATIVE_SCOPES = Set.of(
            ENERGY_BULK,
            RETAIL_CUSTOMER_BULK,
            ENERGY_AND_RETAIL_CUSTOMER_BULK,
            REGISTRATION_RENEWAL_SCOPE,
            "ThirdParty_Admin_Access",
            "DataCustodian_Admin_Access",
            "authserver.admin",
            "client.create");

    /**
     * The customer data Function Blocks a Data Custodian can currently be certified for, per the GBA Green Button
     * Data Custodian Connect My Data (CMD) Certification Application v2.14: Energy Usage FB 1-13, 15-17, 26-29,
     * 31, 35, 37, 39, 40 and Retail Customer FB 51, 53-62, 64, 65, 67, 69-71 (FB 68 is reserved for future use).
     * FB 34 (SFTP bulk) and FB 36 (registration) are absent, so a customer can never grant {@code FB=34_35} or
     * {@code FB=36_40}, whatever the spelling or extra parameters.
     */
    public static final Set<Integer> CUSTOMER_DATA_FUNCTION_BLOCKS = Set.of(
            1, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 15, 16, 17, 26, 27, 28, 29, 31, 35, 37, 39, 40,
            51, 53, 54, 55, 56, 57, 58, 59, 60, 61, 62, 64, 65, 67, 69, 70, 71);

    /** Non-ESPI scopes a customer authorization request may carry. */
    private static final Set<String> CUSTOMER_IDENTITY_SCOPES = Set.of("openid", "profile");

    /** Lowercased keys of the scope's date terms, ignored when comparing the other parameters of a narrowing. */
    private static final Set<String> DATE_TERMS = Set.of("preferredauthenddate", "minauthenddate");

    /** The last second of year 9999: the latest date term the Data Custodian accepts (its EspiScope bound). */
    static final long MAX_AUTH_END_EPOCH_SECOND = 253_402_300_799L;

    private EspiGrantScopePolicy() {
    }

    /** True when {@code client_credentials} may yield the scope. */
    public static boolean isClientCredentialsScope(String scope) {
        return ADMINISTRATIVE_SCOPES.contains(scope);
    }

    /**
     * The one client access token scope among {@code scopes}, or empty when there is none or more than one
     * (#202). Callers pass the token's authorized scopes, never the registered client's scopes, which may
     * hold all three.
     */
    public static Optional<String> clientAccessTokenScope(Set<String> scopes) {
        List<String> found = scopes.stream().filter(CLIENT_ACCESS_TOKEN_SCOPES::contains).toList();
        return found.size() == 1 ? Optional.of(found.get(0)) : Optional.empty();
    }

    /** True when the client access token scope grants energy Bulk (FB_34, FB_35). */
    public static boolean energyBulk(String scope) {
        return ENERGY_BULK.equals(scope) || ENERGY_AND_RETAIL_CUSTOMER_BULK.equals(scope);
    }

    /** True when the client access token scope grants Retail Customer Bulk (FB_66, FB_67). */
    public static boolean retailCustomerBulk(String scope) {
        return RETAIL_CUSTOMER_BULK.equals(scope) || ENERGY_AND_RETAIL_CUSTOMER_BULK.equals(scope);
    }

    /** True when customer authorization ({@code authorization_code}) may yield the scope. */
    public static boolean isAuthorizationCodeScope(String scope) {
        if (CUSTOMER_IDENTITY_SCOPES.contains(scope)) {
            return true;
        }
        return functionBlocks(scope)
                .filter(fbs -> !fbs.isEmpty() && CUSTOMER_DATA_FUNCTION_BLOCKS.containsAll(fbs))
                .isPresent();
    }

    /**
     * The Function Blocks the Data Custodian would read from {@code scope} (mirrors {@code EspiScope.parse}),
     * or empty when the scope cannot be parsed, which callers treat as not allowed.
     */
    public static Optional<Set<Integer>> functionBlocks(String scope) {
        if (scope == null || scope.isBlank()) {
            return Optional.empty();
        }
        Set<Integer> fbs = new TreeSet<>();
        for (String segment : scope.split(";")) {
            String term = segment.trim();
            int eq = term.indexOf('=');
            if (eq < 0 || !term.substring(0, eq).trim().toLowerCase(Locale.ROOT).equals("fb")) {
                continue;
            }
            for (String token : term.substring(eq + 1).split("_")) {
                String fb = token.trim();
                if (fb.isEmpty()) {
                    continue;
                }
                try {
                    fbs.add(Integer.parseInt(fb));
                } catch (NumberFormatException e) {
                    return Optional.empty();
                }
            }
        }
        return Optional.of(fbs);
    }

    /** Spring's default client_credentials scope check, followed by the ESPI rule. */
    public static Consumer<OAuth2ClientCredentialsAuthenticationContext> clientCredentialsValidator() {
        return OAuth2ClientCredentialsAuthenticationValidator.DEFAULT_SCOPE_VALIDATOR
                .andThen(EspiGrantScopePolicy::requireClientCredentialsScopes);
    }

    /**
     * True when {@code candidate} is an ESPI narrowing of {@code original} (#211): it names a non-empty subset of
     * the original's Function Blocks and carries exactly the original's other parameters ({@code IntervalDuration},
     * {@code BlockDuration}, {@code HistoryLength}, ...; keys compared case-insensitively, order ignored). The
     * Third Party may narrow its registered scope and the customer may narrow the requested scope, but neither may
     * widen it, so a candidate naming any Function Block the original does not is never a narrowing. Unparseable
     * input is never a narrowing, and neither is a candidate whose {@code PreferredAuthEndDate} or
     * {@code MinAuthEndDate} is not epoch seconds up to the end of year 9999 (#415): it is refused here, as
     * {@code invalid_scope}, rather than at the Data Custodian's consent screen after the customer has logged in.
     */
    public static boolean isNarrowingOf(String candidate, String original) {
        Optional<Set<Integer>> candidateFbs = functionBlocks(candidate);
        Optional<Set<Integer>> originalFbs = functionBlocks(original);
        return candidateFbs.isPresent() && originalFbs.isPresent()
                && !candidateFbs.get().isEmpty()
                && originalFbs.get().containsAll(candidateFbs.get())
                && dateTermsWellFormed(candidate)
                && otherParameters(candidate).equals(otherParameters(original));
    }

    /**
     * Whether every date term of the scope is a REQ.21 {@code timeType} the Data Custodian accepts: an optional
     * leading {@code +} then digits only (what {@link Long#parseLong} takes for a non-negative value), no later than
     * the last second of year 9999 ({@value #MAX_AUTH_END_EPOCH_SECOND}). The AS keeps no dependency on
     * openespi-common, so this mirrors its {@code EspiScope} check, stricter only in refusing {@code -0}. A scope that
     * names either date term more than once (keys compared case-insensitively) is refused too: which one would apply
     * is ambiguous. A scope with no date term is well formed. Checked on every requested authorization-code scope
     * ({@link #requireAuthorizationCodeScopes}) and at registration ({@code ClientMetadataValidator.validateScopes}).
     */
    public static boolean dateTermsWellFormed(String scope) {
        Set<String> seen = new HashSet<>();
        for (String segment : scope.split(";")) {
            String term = segment.trim();
            int eq = term.indexOf('=');
            String key = (eq < 0 ? term : term.substring(0, eq)).trim().toLowerCase(Locale.ROOT);
            if (DATE_TERMS.contains(key) && (!seen.add(key)
                    || eq < 0 || !isEpochSecondsUpTo9999(term.substring(eq + 1).trim()))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isEpochSecondsUpTo9999(String value) {
        String digits = value.startsWith("+") ? value.substring(1) : value;
        if (digits.isEmpty() || !digits.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return false;
        }
        try {
            return Long.parseLong(digits) <= MAX_AUTH_END_EPOCH_SECOND;
        } catch (NumberFormatException e) {
            return false; // more digits than a long holds
        }
    }

    /** The non-{@code FB} terms of a scope, normalized as {@code lowercased-key=trimmed-value}. */
    private static Set<String> otherParameters(String scope) {
        Set<String> terms = new TreeSet<>();
        for (String segment : scope.split(";")) {
            String term = segment.trim();
            if (term.isEmpty()) {
                continue;
            }
            int eq = term.indexOf('=');
            String key = (eq < 0 ? term : term.substring(0, eq)).trim().toLowerCase(Locale.ROOT);
            // The two date terms (REQ.21.6.1.2.1) are the customer's own choice of end (#415): the Third Party
            // may ask for them and the Data Custodian keeps them verbatim, so they never make a narrowing differ.
            if (!key.equals("fb") && !DATE_TERMS.contains(key)) {
                terms.add(eq < 0 ? key : key + "=" + term.substring(eq + 1).trim());
            }
        }
        return terms;
    }

    /**
     * Spring's default redirect URI check, the ESPI scope check, then the ESPI per-grant rule. The scope check
     * replaces Spring's exact-match one (#211): every requested scope must be registered for the client or be an
     * {@linkplain #isNarrowingOf narrowing} of a registered scope. The registered scope may be narrowed twice and
     * widened never: by the Third Party when it starts the authorization code flow, and again by the customer on
     * the Data Custodian's Authorization Screen ({@code AuthorizeContinueController} rejects an approved scope that
     * is not a narrowing of the request, then replays the request with it). The code, the access token and the
     * Authorization therefore all carry the narrowed scope string.
     */
    public static Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> authorizationCodeValidator() {
        return OAuth2AuthorizationCodeRequestAuthenticationValidator.DEFAULT_REDIRECT_URI_VALIDATOR
                .andThen(EspiGrantScopePolicy::requireRegisteredOrNarrowing)
                .andThen(EspiGrantScopePolicy::requireAuthorizationCodeScopes);
    }

    static void requireRegisteredOrNarrowing(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
        Set<String> registered = context.getRegisteredClient().getScopes();
        OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
        // Only a customer scope may be narrowed: narrowing FB=34_35 or FB=36_40 to FB=35 or FB=40 would
        // otherwise turn an administrative registration into a customer scope the client never registered.
        boolean allowed = request.getScopes().stream().allMatch(scope -> registered.contains(scope)
                || registered.stream().filter(EspiGrantScopePolicy::isAuthorizationCodeScope)
                        .anyMatch(r -> isNarrowingOf(scope, r)));
        if (!allowed) {
            throw invalidScope(context, "OAuth 2.0 Parameter: scope");
        }
    }

    static void requireClientCredentialsScopes(OAuth2ClientCredentialsAuthenticationContext context) {
        OAuth2ClientCredentialsAuthenticationToken request = context.getAuthentication();
        if (!request.getScopes().stream().allMatch(EspiGrantScopePolicy::isClientCredentialsScope)) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_SCOPE,
                    "client_credentials grants only administrative scopes, never ESPI customer data scopes", null));
        }
        // The ESPI scope parameter allows one FB= term per request (#202). A scope is an FB= term when the
        // parse functionBlocks uses finds Function Blocks in it (ThirdParty_Admin_Access names none).
        long fbTerms = request.getScopes().stream()
                .filter(scope -> functionBlocks(scope).filter(fbs -> !fbs.isEmpty()).isPresent())
                .count();
        if (fbTerms > 1) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_SCOPE,
                    "client_credentials accepts at most one FB= scope per request", null));
        }
        // #251: the DC takes a registration access token only with this one scope, and the token response handler
        // replaces the former token only for it.
        if (request.getScopes().size() > 1 && request.getScopes().contains(REGISTRATION_RENEWAL_SCOPE)) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_SCOPE,
                    REGISTRATION_RENEWAL_SCOPE + " must be the only scope of its request", null));
        }
    }

    static void requireAuthorizationCodeScopes(OAuth2AuthorizationCodeRequestAuthenticationContext context) {
        OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
        if (!request.getScopes().stream().allMatch(EspiGrantScopePolicy::isAuthorizationCodeScope)) {
            throw invalidScope(context,
                    "OAuth 2.0 Parameter: scope (customer authorization grants only ESPI customer data scopes)");
        }
        // #415: on every requested scope, an exactly registered one too (requireRegisteredOrNarrowing checks the
        // date terms only of a narrowing, and a client may predate the registration check).
        if (!request.getScopes().stream().allMatch(EspiGrantScopePolicy::dateTermsWellFormed)) {
            throw invalidScope(context, "OAuth 2.0 Parameter: scope (PreferredAuthEndDate or MinAuthEndDate)");
        }
    }

    /** Same shape as Spring's own invalid_scope error: redirected back to the client's redirect URI. */
    private static OAuth2AuthorizationCodeRequestAuthenticationException invalidScope(
            OAuth2AuthorizationCodeRequestAuthenticationContext context, String description) {
        OAuth2AuthorizationCodeRequestAuthenticationToken request = context.getAuthentication();
        String redirectUri = StringUtils.hasText(request.getRedirectUri())
                ? request.getRedirectUri()
                : context.getRegisteredClient().getRedirectUris().iterator().next();
        OAuth2AuthorizationCodeRequestAuthenticationToken result = new OAuth2AuthorizationCodeRequestAuthenticationToken(
                request.getAuthorizationUri(), request.getClientId(), (Authentication) request.getPrincipal(),
                redirectUri, request.getState(), request.getScopes(), request.getAdditionalParameters());
        result.setAuthenticated(true);
        return new OAuth2AuthorizationCodeRequestAuthenticationException(
                new OAuth2Error(OAuth2ErrorCodes.INVALID_SCOPE, description, null), result);
    }
}
