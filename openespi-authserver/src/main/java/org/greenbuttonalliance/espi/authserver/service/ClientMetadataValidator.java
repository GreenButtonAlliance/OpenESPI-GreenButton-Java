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
 *   <li><b>grant types</b>: {@code authorization_code}, {@code client_credentials} and {@code refresh_token} only;</li>
 *   <li><b>authentication methods</b>: {@code client_secret_basic}, {@code client_secret_post} and {@code none} only,
 *       and a public client ({@code none} only) cannot use {@code client_credentials};</li>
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
 * <p>{@link Policy#SELF_REGISTRATION} adds the rules for a Third Party registering itself: only
 * {@code authorization_code} (with {@code refresh_token} if wanted), {@code response_types} {@code code},
 * {@code client_secret_basic}, and at least one scope, each one of {@link #THIRD_PARTY_SCOPES}.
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

	/** The grant types any client may have. */
	static final Set<String> GRANT_TYPES = Set.of(AuthorizationGrantType.AUTHORIZATION_CODE.getValue(),
			AuthorizationGrantType.CLIENT_CREDENTIALS.getValue(), AuthorizationGrantType.REFRESH_TOKEN.getValue());

	/**
	 * The authentication methods any client may have (#332): {@code tls_client_auth} needs a certificate subject DN,
	 * and {@code client_secret_jwt} / {@code private_key_jwt} a JWK Set, which no registration sets.
	 */
	public static final Set<String> AUTHENTICATION_METHODS = Set.of(
			ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue(),
			ClientAuthenticationMethod.CLIENT_SECRET_POST.getValue(),
			ClientAuthenticationMethod.NONE.getValue());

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

		InvalidClientMetadataException(String error, String message) {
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
		for (String method : metadata.authenticationMethods()) {
			if (!AUTHENTICATION_METHODS.contains(method)) {
				throw metadataError("Unsupported authentication_methods value: " + printable(method) + " (supported: "
						+ String.join(", ", new TreeSet<>(AUTHENTICATION_METHODS)) + ")");
			}
		}
		boolean publicOnly = !metadata.authenticationMethods().isEmpty() && metadata.authenticationMethods().stream()
				.allMatch(ClientAuthenticationMethod.NONE.getValue()::equals);
		if (publicOnly && metadata.grantTypes().contains(AuthorizationGrantType.CLIENT_CREDENTIALS.getValue())) {
			throw metadataError(
					"A public client (authentication method none only) cannot use the client_credentials grant");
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
	 * The scope rules alone (#344 review): none null or blank, and each one grantable through the client's grant
	 * types. An administrator's update that sets the scopes is checked by this, and not by the rules for what it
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
		if (metadata.scopes().isEmpty()) {
			throw metadataError("scope is required (ESPI Third Party scopes only)");
		}
		for (String scope : metadata.scopes()) {
			if (!THIRD_PARTY_SCOPES.contains(scope)) {
				throw metadataError("scope not allowed for dynamic registration: " + printable(scope));
			}
		}
		List<String> grantTypes = metadata.grantTypes();
		if (!grantTypes.contains(AuthorizationGrantType.AUTHORIZATION_CODE.getValue())
				|| !grantTypes.stream().allMatch(grant -> AuthorizationGrantType.AUTHORIZATION_CODE.getValue().equals(grant)
						|| AuthorizationGrantType.REFRESH_TOKEN.getValue().equals(grant))) {
			throw metadataError("grant_types must be authorization_code, optionally with refresh_token");
		}
		if (!metadata.responseTypes().isEmpty() && !metadata.responseTypes().equals(List.of("code"))) {
			throw metadataError("response_types must be [\"code\"]");
		}
		if (!metadata.authenticationMethods().equals(List.of(ClientAuthenticationMethod.CLIENT_SECRET_BASIC.getValue()))) {
			throw metadataError("token_endpoint_auth_method must be client_secret_basic");
		}
	}

	private void requireValidRedirectUri(String name, String uri) {
		if (!StringUtils.hasText(uri)) {
			throw redirectError("Invalid " + name + ": it is empty");
		}
		URI parsed;
		try {
			parsed = new URI(uri);
		} catch (URISyntaxException e) {
			throw redirectError("Invalid " + name + ": " + printable(uri));
		}
		String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
		if (!scheme.equals("http") && !scheme.equals("https") || !hasHost(parsed)) {
			throw redirectError("Invalid " + name + ": " + printable(uri) + " (an absolute http or https URI)");
		}
		if (parsed.getRawFragment() != null) {
			throw redirectError("Invalid " + name + ": " + printable(uri) + " (it must not have a fragment)");
		}
		if (requireHttpsRedirectUris && !scheme.equals("https")) {
			throw redirectError("Invalid " + name + ": " + printable(uri) + " (https is required)");
		}
	}

	/**
	 * Whether the URI names a host. Java gives no host for a name it does not take as a server name, such as a
	 * Docker Compose service with an underscore ({@code http://third_party:9090/}), so its authority is read then
	 * (#344 review): without any user information, it must be a host name of dot-separated labels (letters,
	 * digits, '_' and '-', each starting and ending with a letter or digit), not all digits (an IP address Java
	 * refused), with an optional port from 1 to 65535. A port is not required: without one the scheme's default
	 * applies.
	 */
	private static boolean hasHost(URI uri) {
		if (StringUtils.hasText(uri.getHost())) {
			return true;
		}
		String authority = uri.getRawAuthority();
		if (authority == null) {
			return false;
		}
		java.util.regex.Matcher matcher = HOST_AND_PORT.matcher(authority.substring(authority.lastIndexOf('@') + 1));
		if (!matcher.matches() || matcher.group(1).matches("[0-9.]+")) {
			return false;
		}
		String port = matcher.group(2);
		return port == null || port.length() <= 5 && Integer.parseInt(port) >= 1 && Integer.parseInt(port) <= 65535;
	}

	/** A host name Java does not parse as a server name, such as {@code third_party}, with an optional port. */
	private static final java.util.regex.Pattern HOST_AND_PORT = java.util.regex.Pattern.compile(
			"((?:[A-Za-z0-9](?:[A-Za-z0-9_-]*[A-Za-z0-9])?)(?:\\.[A-Za-z0-9](?:[A-Za-z0-9_-]*[A-Za-z0-9])?)*)"
					+ "(?::([0-9]+))?");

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
