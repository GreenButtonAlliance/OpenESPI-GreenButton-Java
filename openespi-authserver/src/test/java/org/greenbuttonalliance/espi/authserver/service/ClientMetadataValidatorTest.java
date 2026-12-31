/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.service;

import org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator.ClientMetadata;
import org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator.InvalidClientMetadataException;
import org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator.Policy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #344 (owner decision D2): one set of client-metadata rules for the admin client API and RFC 7591 registration.
 */
@DisplayName("ClientMetadataValidator (#344)")
class ClientMetadataValidatorTest {

	private static final String CUSTOMER_SCOPE = ClientMetadataValidator.THIRD_PARTY_SCOPES.getFirst();
	private static final String REDIRECT_URI = "https://tp.example/cb";

	private final ClientMetadataValidator anyScheme = new ClientMetadataValidator(false);
	private final ClientMetadataValidator httpsOnly = new ClientMetadataValidator(true);

	/** A Third Party's authorization_code client, as it registers itself. */
	private static ClientMetadata thirdParty(List<String> redirectUris, List<String> scopes) {
		return new ClientMetadata(List.of("authorization_code", "refresh_token"), List.of("client_secret_basic"),
				redirectUris, List.of(), scopes, List.of("code"));
	}

	private static ClientMetadata clientCredentials(String... scopes) {
		return new ClientMetadata(List.of("client_credentials"), List.of("client_secret_basic"), List.of(), List.of(),
				Arrays.asList(scopes), List.of());
	}

	private static void refused(Runnable validation, String error, String message) {
		assertThatThrownBy(validation::run).isInstanceOfSatisfying(InvalidClientMetadataException.class,
				e -> org.assertj.core.api.Assertions.assertThat(e).returns(error, InvalidClientMetadataException::getError)
						.hasMessageContaining(message));
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(Policy.class)
	@DisplayName("a Third Party authorization_code client with an ESPI scope and an https redirect URI passes either policy")
	void aThirdPartyClientPasses(Policy policy) {
		assertThatCode(() -> httpsOnly.validate(thirdParty(List.of(REDIRECT_URI), List.of(CUSTOMER_SCOPE)), policy))
				.doesNotThrowAnyException();
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"myapp://cb", "javascript:alert(1)", "/relative/cb", "https:///no-host", "http://:9090/cb",
			"http://user@/cb", "http://*/cb", "https://%20/cb", "http://.../cb", "http://!/cb", "http://a:b:c/cb",
			"http://a..b_c/cb", "http://a.-b_c/cb", "http://third_party./cb", "http://1.2.3.999/cb", "http://third_party:9090/cb",
			"http://third_party/cb", "https://tp.example/cb#fragment", "https://tp.example/c b", ""})
	@DisplayName("a redirect URI that is not an absolute http(s) URI with a host and no fragment is refused, by both policies")
	void anInvalidRedirectUriIsRefused(String uri) {
		for (Policy policy : Policy.values()) {
			refused(() -> anyScheme.validate(thirdParty(List.of(uri), List.of(CUSTOMER_SCOPE)), policy),
					ClientMetadataValidator.INVALID_REDIRECT_URI, "redirect_uri");
		}
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(Policy.class)
	@DisplayName("#344 (owner design review): a host as java.net.URI parses it (RFC 2396: a host name or an IP address)"
			+ " passes, with or without a port, by both policies; a Docker service is named with '-', not '_'")
	void hostNamesPass(Policy policy) {
		// a port is optional: without one the scheme's default applies
		assertThatCode(() -> anyScheme.validate(thirdParty(
				List.of("http://third-party:9090/cb", "http://third-party/cb", "http://localhost:8082/cb",
						"http://127.0.0.1:8082/cb", "http://[::1]:8082/cb", "https://tp-1.data-custodian.example/cb"),
				List.of(CUSTOMER_SCOPE)), policy)).doesNotThrowAnyException();
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"myapp://cb", "javascript:alert(1)", "/relative/cb", "ftp://tp.example/cb"})
	@DisplayName("#344 review: a redirect URI that is not http(s) is refused as not an absolute http or https URI,"
			+ " by both policies")
	void aRedirectUriThatIsNotHttpSaysSo(String uri) {
		for (Policy policy : Policy.values()) {
			refused(() -> anyScheme.validate(thirdParty(List.of(uri), List.of(CUSTOMER_SCOPE)), policy),
					ClientMetadataValidator.INVALID_REDIRECT_URI, "(an absolute http or https URI)");
		}
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"http://third_party:9090/cb", "http://third_party/cb", "https:///no-host",
			"http://tp.example:port/cb", "http://tp.1example/cb"})
	@DisplayName("#344 review: an http(s) redirect URI or post-logout redirect URI without a host java.net.URI"
			+ " accepts is refused as having no valid host, by both policies")
	void aRedirectUriWithoutAHostSaysSo(String uri) {
		String noHost = "(no valid host: check the host name and the port)";
		ClientMetadata postLogout = new ClientMetadata(List.of("authorization_code", "refresh_token"),
				List.of("client_secret_basic"), List.of(REDIRECT_URI), List.of(uri), List.of(CUSTOMER_SCOPE),
				List.of("code"));
		for (Policy policy : Policy.values()) {
			refused(() -> anyScheme.validate(thirdParty(List.of(uri), List.of(CUSTOMER_SCOPE)), policy),
					ClientMetadataValidator.INVALID_REDIRECT_URI, "redirect_uri: " + uri + " " + noHost);
			refused(() -> anyScheme.validate(postLogout, policy),
					ClientMetadataValidator.INVALID_REDIRECT_URI, "post_logout_redirect_uri: " + uri + " " + noHost);
		}
	}

	@Test
	@DisplayName("#344 review: the redirect URI and scope rules applied alone refuse a null grant type, not an error")
	void rulesAppliedAloneRefuseANullGrantType() {
		ClientMetadata metadata = new ClientMetadata(Arrays.asList("authorization_code", null),
				List.of("client_secret_basic"), List.of(REDIRECT_URI), List.of(), List.of("Upload_Admin_Access"), List.of());
		refused(() -> anyScheme.validateScopes(metadata), ClientMetadataValidator.INVALID_CLIENT_METADATA,
				"grant_types must not contain a null value");
		refused(() -> anyScheme.validateRedirectUris(metadata), ClientMetadataValidator.INVALID_CLIENT_METADATA,
				"grant_types must not contain a null value");
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(Policy.class)
	@DisplayName("#344 review: a null grant type, authentication method, response type or scope is refused, not an error")
	void nullValueIsRefused(Policy policy) {
		List<String> withNull = Arrays.asList(CUSTOMER_SCOPE, null);
		List<ClientMetadata> withNulls = List.of(
				new ClientMetadata(Arrays.asList("authorization_code", null), List.of("client_secret_basic"),
						List.of(REDIRECT_URI), List.of(), List.of(CUSTOMER_SCOPE), List.of("code")),
				new ClientMetadata(List.of("authorization_code"), Arrays.asList("client_secret_basic", null),
						List.of(REDIRECT_URI), List.of(), List.of(CUSTOMER_SCOPE), List.of("code")),
				new ClientMetadata(List.of("authorization_code"), List.of("client_secret_basic"),
						List.of(REDIRECT_URI), List.of(), List.of(CUSTOMER_SCOPE), Arrays.asList("code", null)),
				thirdParty(List.of(REDIRECT_URI), withNull));
		for (ClientMetadata metadata : withNulls) {
			refused(() -> anyScheme.validate(metadata, policy), ClientMetadataValidator.INVALID_CLIENT_METADATA, "null");
		}
	}

	@Test
	@DisplayName("#344 review: absent lists are empty, so what they leave out is refused by its rule, not an error")
	void absentListsAreRefusedByTheirRule() {
		refused(() -> anyScheme.validate(new ClientMetadata(null, null, null, null, null, null), Policy.SELF_REGISTRATION),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "scope is required");
		refused(() -> anyScheme.validate(new ClientMetadata(List.of("authorization_code", "refresh_token"), null, null,
				null, List.of(CUSTOMER_SCOPE), null), Policy.ADMINISTRATOR),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "redirect_uris is required");
	}

	@Test
	@DisplayName("#344 review: the redirect URI rules and the scope rules can each be applied alone, as an update does")
	void redirectUriAndScopeRulesApplyAlone() {
		ClientMetadata legacyScope = thirdParty(List.of(REDIRECT_URI), List.of("Upload_Admin_Access"));
		ClientMetadata legacyRedirect = thirdParty(List.of("com.example.espi://cb"), List.of(CUSTOMER_SCOPE));
		assertThatCode(() -> {
			anyScheme.validateRedirectUris(legacyScope);
			anyScheme.validateScopes(legacyRedirect);
		}).doesNotThrowAnyException();
		refused(() -> anyScheme.validateScopes(legacyScope), ClientMetadataValidator.INVALID_CLIENT_METADATA,
				"cannot be granted");
		refused(() -> anyScheme.validateRedirectUris(legacyRedirect), ClientMetadataValidator.INVALID_REDIRECT_URI,
				"redirect_uri");
		refused(() -> anyScheme.validateRedirectUris(thirdParty(List.of(), List.of(CUSTOMER_SCOPE))),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "redirect_uris is required");
	}

	@Test
	@DisplayName("#298: where https is required, an http redirect URI is refused by both policies; elsewhere it passes")
	void httpRedirectUriNeedsTheFlagOff() {
		ClientMetadata http = thirdParty(List.of("http://tp.example/cb"), List.of(CUSTOMER_SCOPE));
		for (Policy policy : Policy.values()) {
			refused(() -> httpsOnly.validate(http, policy), ClientMetadataValidator.INVALID_REDIRECT_URI,
					"https is required");
			assertThatCode(() -> anyScheme.validate(http, policy)).doesNotThrowAnyException();
		}
	}

	@Test
	@DisplayName("an authorization_code client needs a redirect URI")
	void authorizationCodeNeedsARedirectUri() {
		refused(() -> anyScheme.validate(thirdParty(List.of(), List.of(CUSTOMER_SCOPE)), Policy.ADMINISTRATOR),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "redirect_uris is required");
	}

	@ParameterizedTest(name = "{0}")
	@EnumSource(Policy.class)
	@DisplayName("#434: an authorization_code client without refresh_token is refused, by both policies")
	void authorizationCodeNeedsRefreshToken(Policy policy) {
		ClientMetadata metadata = new ClientMetadata(List.of("authorization_code"), List.of("client_secret_basic"),
				List.of(REDIRECT_URI), List.of(), List.of(CUSTOMER_SCOPE), List.of("code"));
		refused(() -> anyScheme.validate(metadata, policy), ClientMetadataValidator.INVALID_CLIENT_METADATA,
				"refresh_token");
	}

	@Test
	@DisplayName("a post-logout redirect URI follows the redirect URI rule")
	void postLogoutRedirectUriFollowsTheSameRule() {
		ClientMetadata metadata = new ClientMetadata(List.of("authorization_code", "refresh_token"),
				List.of("client_secret_basic"), List.of(REDIRECT_URI), List.of("myapp://out"), List.of(CUSTOMER_SCOPE),
				List.of());
		refused(() -> anyScheme.validate(metadata, Policy.ADMINISTRATOR), ClientMetadataValidator.INVALID_REDIRECT_URI,
				"post_logout_redirect_uri");
	}

	@Test
	@DisplayName("an administrator may create a client_credentials client with administrative scopes")
	void administratorMayCreateAClientCredentialsClient() {
		assertThatCode(() -> anyScheme.validate(clientCredentials("FB=34_35", "DataCustodian_Admin_Access"),
				Policy.ADMINISTRATOR)).doesNotThrowAnyException();
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"FB=34_35", "FB=66_67", "FB=34_35_66_67"})
	@DisplayName("a client_credentials client may be registered for each client access token scope (#202)")
	void clientCredentialsAcceptsEachClientAccessTokenScope(String scope) {
		assertThatCode(() -> anyScheme.validate(clientCredentials(scope), Policy.ADMINISTRATOR))
				.doesNotThrowAnyException();
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"email", "FB=4_5_15", "FB=1_2_3_4", "client.create_typo"})
	@DisplayName("a client_credentials client cannot have a scope only a customer, or nobody, could grant")
	void clientCredentialsScopeMustBeAdministrative(String scope) {
		refused(() -> anyScheme.validate(clientCredentials(scope), Policy.ADMINISTRATOR),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "cannot be granted");
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"DataCustodian_Admin_Access", "FB=34_35", "FB=36_40", "email", "FB=4_34"})
	@DisplayName("an authorization_code client cannot have a scope a customer could never grant")
	void authorizationCodeScopeMustBeACustomerScope(String scope) {
		refused(() -> anyScheme.validate(thirdParty(List.of(REDIRECT_URI), List.of(scope)), Policy.ADMINISTRATOR),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "cannot be granted");
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"FB=4_5_15;PreferredAuthEndDate=abc", "FB=4_5_15;MinAuthEndDate=253402300800",
			"FB=4_5_15;MinAuthEndDate", "FB=4_5_15;PreferredAuthEndDate=1830297600;preferredauthenddate=1830297600"})
	@DisplayName("#415 round 2: a scope with a malformed or repeated PreferredAuthEndDate or MinAuthEndDate is refused at registration")
	void malformedOrRepeatedDateTermIsRefused(String scope) {
		refused(() -> anyScheme.validateScopes(thirdParty(List.of(REDIRECT_URI), List.of(scope))),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "PreferredAuthEndDate");
		refused(() -> anyScheme.validate(thirdParty(List.of(REDIRECT_URI), List.of(scope)), Policy.ADMINISTRATOR),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "PreferredAuthEndDate");
	}

	@Test
	@DisplayName("#415 round 2: a scope with well-formed date terms may be registered")
	void wellFormedDateTermsPass() {
		assertThatCode(() -> anyScheme.validateScopes(thirdParty(List.of(REDIRECT_URI),
				List.of("FB=4_5_15;PreferredAuthEndDate=1830297600;MinAuthEndDate=1798761600"))))
				.doesNotThrowAnyException();
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"implicit", "password", "urn:ietf:params:oauth:grant-type:device_code"})
	@DisplayName("only authorization_code, client_credentials and refresh_token are grant types")
	void unknownGrantTypeIsRefused(String grantType) {
		ClientMetadata metadata = new ClientMetadata(List.of(grantType), List.of("client_secret_basic"), List.of(),
				List.of(), List.of(), List.of());
		refused(() -> anyScheme.validate(metadata, Policy.ADMINISTRATOR), ClientMetadataValidator.INVALID_CLIENT_METADATA,
				"grant_type");
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"tls_client_auth", "private_key_jwt", "client_secret_jwt", "client_secret_basik"})
	@DisplayName("#332: only client_secret_basic, client_secret_post and none are authentication methods")
	void unknownAuthenticationMethodIsRefused(String method) {
		ClientMetadata metadata = new ClientMetadata(List.of("client_credentials"), List.of(method), List.of(),
				List.of(), List.of("FB=34_35"), List.of());
		refused(() -> anyScheme.validate(metadata, Policy.ADMINISTRATOR), ClientMetadataValidator.INVALID_CLIENT_METADATA,
				"authentication_methods");
	}

	@Test
	@DisplayName("a public client (none only) cannot use client_credentials")
	void publicClientCannotUseClientCredentials() {
		ClientMetadata metadata = new ClientMetadata(List.of("client_credentials"), List.of("none"), List.of(),
				List.of(), List.of("FB=34_35"), List.of());
		refused(() -> anyScheme.validate(metadata, Policy.ADMINISTRATOR), ClientMetadataValidator.INVALID_CLIENT_METADATA,
				"public client");
	}

	@Test
	@DisplayName("a null or blank scope is refused")
	void blankScopeIsRefused() {
		refused(() -> anyScheme.validate(clientCredentials("FB=34_35", " "), Policy.ADMINISTRATOR),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "null or blank");
		refused(() -> anyScheme.validate(clientCredentials("FB=34_35", null), Policy.ADMINISTRATOR),
				ClientMetadataValidator.INVALID_CLIENT_METADATA, "null or blank");
	}

	@Test
	@DisplayName("self-registration refuses what an administrator may do: other scopes, client_credentials, other methods")
	void selfRegistrationIsNarrower() {
		List<ClientMetadata> administratorOnly = List.of(
				thirdParty(List.of(REDIRECT_URI), List.of("FB=4_5_15")),
				thirdParty(List.of(REDIRECT_URI), List.of()),
				clientCredentials("FB=34_35"),
				new ClientMetadata(List.of("authorization_code", "refresh_token"), List.of("client_secret_post"),
						List.of(REDIRECT_URI), List.of(), List.of(CUSTOMER_SCOPE), List.of()),
				new ClientMetadata(List.of("authorization_code", "refresh_token"), List.of("client_secret_basic"),
						List.of(REDIRECT_URI), List.of(), List.of(CUSTOMER_SCOPE), List.of("token")));
		for (ClientMetadata metadata : administratorOnly) {
			refused(() -> anyScheme.validate(metadata, Policy.SELF_REGISTRATION),
					ClientMetadataValidator.INVALID_CLIENT_METADATA, "");
		}
	}

	@Test
	@DisplayName("a refused value is quoted only as printable ASCII, at most 64 characters")
	void refusedValuesArePrintable() {
		refused(() -> anyScheme.validate(clientCredentials("FB=34_35\r\nforged log line " + "x".repeat(100)),
				Policy.ADMINISTRATOR), ClientMetadataValidator.INVALID_CLIENT_METADATA, "FB=34_35??forged log line");
		assertThatThrownBy(() -> anyScheme.validate(clientCredentials("FB=34_35\r\nforged" + "x".repeat(100)),
				Policy.ADMINISTRATOR)).message().doesNotContain("\r", "\n", "x".repeat(70));
	}
}
