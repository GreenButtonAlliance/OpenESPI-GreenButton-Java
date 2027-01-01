/*
 *
 *    Copyright (c) 2018-2026 Green Button Alliance, Inc.
 *
 *    Portions (c) 2013-2018 EnergyOS.org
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

package org.greenbuttonalliance.espi.authserver.service;

import org.greenbuttonalliance.espi.authserver.grant.EspiGrantScopePolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * The one set of rules a registered client's metadata must meet (#344, owner decision D2), applied by both ways a
 * client comes to exist: an administrator through the admin client API ({@code /admin/oauth2/clients}), and a Third
 * Party through RFC 7591 registration ({@code /oauth2/register}).
 *
 * <p>Both policies apply the same rules:
 * <ul>
 *   <li><b>grant types</b>: {@code authorization_code}, {@code client_credentials} and {@code refresh_token} only,
 *       and {@code authorization_code} only together with {@code refresh_token}, since a customer grant lasts its
 *       term only through its refresh token (#434);</li>
 *   <li><b>authentication methods</b>: {@code client_secret_basic} and {@code client_secret_post} only; a public
 *       client ({@code none}) is refused (#434);</li>
 *   <li><b>redirect URIs</b>: at least one for {@code authorization_code}; each an absolute {@code http} or
 *       {@code https} URI with a host and no fragment, and {@code https} only when
 *       {@code espi.security.require-https-redirect-uris} is true (the {@code prod} and {@code espi40} profiles,
 *       #298). Post-logout redirect URIs follow the same rule;</li>
 *   <li><b>scopes</b>: none null or blank, and each one a scope the client could be granted through one of its own
 *       grant types, by the rule the token endpoint applies ({@link EspiGrantScopePolicy}): an administrative scope
 *       for {@code client_credentials}, a customer scope for {@code authorization_code}. A client is never
 *       registered with a scope it could never be given.</li>
 * </ul>
 *
 * <p>{@link Policy#SELF_REGISTRATION} adds the rules for a Third Party registering itself: exactly
 * the three grant types, {@code response_types} {@code code}, {@code client_secret_basic}, and scopes that hold at
 * least one of {@link #THIRD_PARTY_SCOPES}, besides which only {@link #SERVER_ASSIGNED_SCOPES} may be named. Its
 * redirect URIs have no comma and fit Spring's column (1000 characters, comma-joined).
 *
 * <p>A violation is an {@link InvalidClientMetadataException}, whose error is RFC 7591's
 * {@code invalid_redirect_uri} or {@code invalid_client_metadata}. Its message quotes request values only through
 * {@link #printable}.
 */
@Component
public class ClientMetadataValidator {

	/** Who is registering the client. */
	public enum Policy {
		/** A Third Party, through RFC 7591 {@code /oauth2/register}. */
		SELF_REGISTRATION,
		/** An administrator, through the admin client API. */
		ADMINISTRATOR
	}

	/** RFC 7591 section 3.2.2's error for a redirect URI. */
	public static final String INVALID_REDIRECT_URI = "invalid_redirect_uri";

	/** RFC 7591 section 3.2.2's error for any other metadata. */
	public static final String INVALID_CLIENT_METADATA = "invalid_client_metadata";

	/**
	 * The ESPI Third Party (Function Block) scopes a self-registered client may request. {@code HistoryLength} is in
	 * seconds (REQ.21.6.1.2.1): 34128000 is 395 days, about 13 months, the value of REQ.21.4.2.1.2.1's example.
	 */
	public static final List<String> THIRD_PARTY_SCOPES = List.of(
			"FB=4_5_15_17;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
			"FB=4_5_15_17;IntervalDuration=900;BlockDuration=monthly;HistoryLength=34128000");

	/** The scopes the AS gives every self-registered client: client access token (bulk) and registration renewal. */
	public static final Set<String> SERVER_ASSIGNED_SCOPES = Set.of("FB=34_35", "FB=36_40");

	/** The longest comma-joined redirect URI list Spring's {@code redirect_uris} column holds. */
	private static final int MAX_JOINED_REDIRECT_URIS = 1000;

	/** The grant types any client may have. */
	static final Set<String> GRANT_TYPES = Set.of(AuthorizationGrantType.AUTHORIZATION_CODE.getValue(),
			AuthorizationGrantType.CLIENT_CREDENTIALS.getValue(), AuthorizationGrantType.REFRESH_TOKEN.getValue());

	/**
	 * The authentication methods any client may have (#332): {@code tls_client_auth} needs a certificate subject DN,
	 * and {@code client_secret_jwt} / {@code private_key_jwt} a JWK Set, which no registration sets. {@code none} is
	 * not one (#434): ESPI has no public clients (REQ.21 v4.1); #447 tracks them.
	 */
	public static final Set<String> AUTHENTICATION_METHODS = Set.of(
			ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue(),
			ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue());

	/** A client's metadata as both ways of registering describe it. Null lists are empty. */
	public record ClientMetadata(List<String> grantTypes, List<String> authenticationMethods,
								 List<String> redirectUris, List<String> postLogoutRedirectUris, List<String> scopes,
								 List<String> responseTypes) {

		public ClientMetadata {
			grantTypes = copy(grantTypes);
			authenticationMethods = copy(authenticationMethods);
			redirectUris = copy(redirectUris);
			postLogoutRedirectUris = copy(postLogoutRedirectUris);
			scopes = copy(scopes);
			responseTypes = copy(responseTypes);
		}

		/** The metadata of a client as it would be saved; Spring keeps no response types, so none are checked. */
		public static ClientMetadata of(RegisteredClient client) {
			return new ClientMetadata(
					client.getAuthorizationGrantTypes().stream().map(AuthorizationGrantType::getValue).toList(),
					client.getClientAuthenticationMethods().stream().map(ClientAuthenticationMethod::getValue).toList(),
					new ArrayList<>(client.getRedirectUris()), new ArrayList<>(client.getPostLogoutRedirectUris()),
					new ArrayList<>(client.getScopes()), List.of());
		}

		private static List<String> copy(List<String> values) {
			// a copy that keeps nulls, so a null value is refused rather than failing here
			return values == null ? List.of() : java.util.Collections.unmodifiableList(new ArrayList<>(values));
		}
	}

	/** A client's metadata breaks a rule. An {@link IllegalArgumentException}, so the admin API answers 400. */
	public static final class InvalidClientMetadataException extends IllegalArgumentException {

		private final String error;

		public InvalidClientMetadataException(String error, String message) {
			super(message);
			this.error = error;
		}

		/** RFC 7591's error code: {@link #INVALID_REDIRECT_URI} or {@link #INVALID_CLIENT_METADATA}. */
		public String getError() {
			return error;
		}
	}

	private final boolean requireHttpsRedirectUris;

	public ClientMetadataValidator(
			@Value("${espi.security.require-https-redirect-uris:false}") boolean requireHttpsRedirectUris) {
		this.requireHttpsRedirectUris = requireHttpsRedirectUris;
	}

	/** Whether {@code http} URLs are refused ({@code espi.security.require-https-redirect-uris}). */
	public boolean requireHttpsRedirectUris() {
		return requireHttpsRedirectUris;
	}

	/**
	 * @throws InvalidClientMetadataException if the metadata breaks a rule of the policy
	 */
	public void validate(ClientMetadata metadata, Policy policy) {
		// #344 review: a null value is refused before any lookup, since Set.of and List.of throw on contains(null)
		refuseNull("grant_types", metadata.grantTypes());
		refuseNull("authentication_methods", metadata.authenticationMethods());
		refuseNull("response_types", metadata.responseTypes());
		refuseBlankScopes(metadata.scopes());
		if (policy == Policy.SELF_REGISTRATION) {
			validateSelfRegistration(metadata);
		}

		for (String grantType : metadata.grantTypes()) {
			if (!GRANT_TYPES.contains(grantType)) {
				throw metadataError("Unsupported grant_type: " + printable(grantType));
			}
		}
		if (metadata.grantTypes().contains(AuthorizationGrantType.AUTHORIZATION_CODE.getValue())
				&& !metadata.grantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN.getValue())) {
			throw metadataError("grant_types with authorization_code must include refresh_token: a customer grant lasts"
					+ " its term only through its refresh token");
		}
		for (String method : metadata.authenticationMethods()) {
			if (!AUTHENTICATION_METHODS.contains(method)) {
				throw metadataError("Unsupported authentication_methods value: " + printable(method) + " (supported: "
						+ String.join(", ", new TreeSet<>(AUTHENTICATION_METHODS)) + ")");
			}
		}

		validateRedirectUris(metadata);
		for (String uri : metadata.postLogoutRedirectUris()) {
			requireValidRedirectUri("post_logout_redirect_uri", uri);
		}
		validateScopes(metadata);
	}

	/**
	 * The redirect URI rules alone (#344 review): at least one for {@code authorization_code}, and each one valid.
	 * An administrator's update that sets the redirect URIs is checked by this, in the context of the client's
	 * grant types, and not by the rules for what it leaves unchanged.
	 *
	 * @throws InvalidClientMetadataException if a redirect URI breaks a rule
	 */
	public void validateRedirectUris(ClientMetadata metadata) {
		refuseNull("grant_types", metadata.grantTypes());
		if (metadata.grantTypes().contains(AuthorizationGrantType.AUTHORIZATION_CODE.getValue())
				&& metadata.redirectUris().isEmpty()) {
			throw metadataError("redirect_uris is required for an authorization_code client");
		}
		for (String uri : metadata.redirectUris()) {
			requireValidRedirectUri("redirect_uri", uri);
		}
	}

	/**
	 * The scope rules alone (#344 review): none null or blank, each one grantable through the client's grant
	 * types, and its {@code PreferredAuthEndDate} / {@code MinAuthEndDate}, if any, each once and well formed
	 * ({@link EspiGrantScopePolicy#dateTermsWellFormed}, #415). An administrator's update that sets the scopes is checked by this, and not by the rules for what it
	 * leaves unchanged.
	 *
	 * @throws InvalidClientMetadataException if a scope breaks a rule
	 */
	public void validateScopes(ClientMetadata metadata) {
		refuseNull("grant_types", metadata.grantTypes());
		refuseBlankScopes(metadata.scopes());
		boolean authorizationCode = metadata.grantTypes().contains(AuthorizationGrantType.AUTHORIZATION_CODE.getValue());
		boolean clientCredentials = metadata.grantTypes().contains(AuthorizationGrantType.CLIENT_CREDENTIALS.getValue());
		for (String scope : metadata.scopes()) {
			boolean grantable = clientCredentials && EspiGrantScopePolicy.isClientCredentialsScope(scope)
					|| authorizationCode && EspiGrantScopePolicy.isAuthorizationCodeScope(scope);
			if (!grantable) {
				throw metadataError("Scope " + printable(scope) + " cannot be granted to this client through its"
						+ " grant types (" + String.join(", ", new TreeSet<>(metadata.grantTypes())) + ")");
			}
			// #415: a registered scope requested as it is skips the narrowing check, so its date terms are checked here
			if (!EspiGrantScopePolicy.dateTermsWellFormed(scope)) {
				throw metadataError("Scope " + printable(scope) + " has a PreferredAuthEndDate or MinAuthEndDate that"
						+ " is repeated or is not epoch seconds up to the end of year 9999");
			}
		}
	}

	private static void refuseNull(String name, List<String> values) {
		// not values.contains(null): an absent list is List.of(), which throws on it
		if (values.stream().anyMatch(java.util.Objects::isNull)) {
			throw metadataError(name + " must not contain a null value");
		}
	}

	private static void refuseBlankScopes(List<String> scopes) {
		if (scopes.stream().anyMatch(scope -> !StringUtils.hasText(scope))) {
			throw metadataError("scopes must not contain a null or blank value");
		}
	}

	private static void validateSelfRegistration(ClientMetadata metadata) {
		if (metadata.scopes().stream().noneMatch(THIRD_PARTY_SCOPES::contains)) {
			throw metadataError("scope is required (at least one ESPI Third Party scope)");
		}
		for (String scope : metadata.scopes()) {
			if (!THIRD_PARTY_SCOPES.contains(scope) && !SERVER_ASSIGNED_SCOPES.contains(scope)) {
				throw metadataError("scope not allowed for dynamic registration: " + printable(scope));
			}
		}
		if (!Set.copyOf(metadata.grantTypes()).equals(GRANT_TYPES)) {
			throw metadataError("grant_types must be authorization_code, refresh_token and client_credentials");
		}
		if (!metadata.responseTypes().isEmpty() && !metadata.responseTypes().equals(List.of("code"))) {
			throw metadataError("response_types must be [\"code\"]");
		}
		if (!metadata.authenticationMethods().equals(List.of(ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue()))) {
			throw metadataError("token_endpoint_auth_method must be client_secret_basic");
		}
		// Spring stores the URIs comma-joined in a VARCHAR(1000): a comma would read back as two URIs
		Set<String> uris = new LinkedHashSet<>(metadata.redirectUris());
		for (String uri : uris) {
			if (uri != null && uri.contains(",")) {
				throw redirectError("Invalid redirect_uri: " + printable(uri) + " (it must not contain a comma)");
			}
			// the Data Custodian stores the URI as XML text
			if (uri != null && !isWritableText(uri)) {
				throw redirectError("Invalid redirect_uri: " + printable(uri)
						+ " (it must not contain a control character or an unpaired surrogate)");
			}
		}
		if (String.join(",", uris).length() > MAX_JOINED_REDIRECT_URIS) {
			throw redirectError("redirect_uris are too long: at most " + MAX_JOINED_REDIRECT_URIS
					+ " characters, comma-joined");
		}
	}

	/**
	 * Whether the Data Custodian can write the text as XML 1.0: what its {@code ExportableText} accepts, less DEL and
	 * the C1 controls, which it accepts but are control characters. No control character but tab and line breaks,
	 * no unpaired surrogate.
	 */
	public static boolean isWritableText(String text) {
		return text.codePoints().allMatch(c -> c == '\t' || c == '\n' || c == '\r'
				|| c >= 0x20 && c <= 0x7E || c >= 0xA0 && c <= 0xD7FF || c >= 0xE000 && c <= 0xFFFD
				|| c >= 0x10000 && c <= 0x10FFFF);
	}

	private void requireValidRedirectUri(String name, String uri) {
		requireValidUri(name, uri, requireHttpsRedirectUris, INVALID_REDIRECT_URI);
	}

	/**
	 * The rule for every URL a client gives: an absolute {@code http} or {@code https} URI with a host and no
	 * fragment, {@code https} only if {@code requireHttps}. Shared by redirect URIs and the ESPI registration URLs.
	 *
	 * @param error the RFC 7591 error of the exception thrown
	 */
	public static void requireValidUri(String name, String uri, boolean requireHttps, String error) {
		if (!StringUtils.hasText(uri)) {
			throw new InvalidClientMetadataException(error, "Invalid " + name + ": it is empty");
		}
		URI parsed;
		try {
			parsed = new URI(uri);
		} catch (URISyntaxException e) {
			throw new InvalidClientMetadataException(error, "Invalid " + name + ": " + printable(uri));
		}
		String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
		if (!scheme.equals("http") && !scheme.equals("https")) {
			throw new InvalidClientMetadataException(error,
					"Invalid " + name + ": " + printable(uri) + " (an absolute http or https URI)");
		}
		// #344 (owner design review): the host is the one java.net.URI parses (RFC 2396: a host name or an IP
		// address); no host parsing of our own. A name with an underscore (e.g. a Docker service) has none: use '-'.
		if (!StringUtils.hasText(parsed.getHost())) {
			throw new InvalidClientMetadataException(error, "Invalid " + name + ": " + printable(uri)
					+ " (no valid host: check the host name and the port)");
		}
		if (parsed.getRawFragment() != null) {
			throw new InvalidClientMetadataException(error,
					"Invalid " + name + ": " + printable(uri) + " (it must not have a fragment)");
		}
		if (requireHttps && !scheme.equals("https")) {
			throw new InvalidClientMetadataException(error,
					"Invalid " + name + ": " + printable(uri) + " (https is required)");
		}
	}

	private static InvalidClientMetadataException metadataError(String message) {
		return new InvalidClientMetadataException(INVALID_CLIENT_METADATA, message);
	}

	private static InvalidClientMetadataException redirectError(String message) {
		return new InvalidClientMetadataException(INVALID_REDIRECT_URI, message);
	}

	/**
	 * A request value as it may appear in an error message and the log: printable ASCII, at most 64 characters,
	 * so a value cannot forge log lines or flood a response (#332 review).
	 */
	public static String printable(String text) {
		if (text == null) {
			return "null";
		}
		String safe = text.replaceAll("[^\\x20-\\x7E]", "?");
		return safe.length() > 64 ? safe.substring(0, 64) + "..." : safe;
	}
}
