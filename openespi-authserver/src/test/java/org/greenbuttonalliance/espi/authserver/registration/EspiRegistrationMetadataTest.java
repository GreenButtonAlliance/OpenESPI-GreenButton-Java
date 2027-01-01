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

import org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator;
import org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator.InvalidClientMetadataException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #251: the ESPI metadata of a registration request, its rules and its claims. */
@DisplayName("EspiRegistrationMetadata (#251)")
class EspiRegistrationMetadataTest {

	private static final String NOTIFY_URI = "https://tp.example/notify";

	/** The least a registration must carry. */
	private static Map<String, Object> required() {
		Map<String, Object> claims = new HashMap<>();
		claims.put("client_name", "Example Third Party");
		claims.put("software_id", "3f1f7a2e-9d0c-5b1e-8a47-6c52d3e9b0f4");
		claims.put("software_version", "1.2.3");
		claims.put("thirdPartyNotifyUri", NOTIFY_URI);
		return claims;
	}

	private static Map<String, Object> with(String name, Object value) {
		Map<String, Object> claims = required();
		claims.put(name, value);
		return claims;
	}

	private static void refused(Map<String, Object> claims, boolean requireHttps, String field) {
		assertThatThrownBy(() -> EspiRegistrationMetadata.from(claims, requireHttps))
				.isInstanceOfSatisfying(InvalidClientMetadataException.class,
						e -> assertThat(e).returns(ClientMetadataValidator.INVALID_CLIENT_METADATA,
								InvalidClientMetadataException::getError).hasMessageContaining(field));
	}

	private static void refused(Map<String, Object> claims, String field) {
		refused(claims, false, field);
	}

	@Test
	@DisplayName("the required values alone pass; everything else is left out")
	void requiredValuesPass() {
		EspiRegistrationMetadata metadata = EspiRegistrationMetadata.from(required(), true);

		assertThat(metadata).returns("Example Third Party", EspiRegistrationMetadata::clientName)
				.returns("1.2.3", EspiRegistrationMetadata::softwareVersion)
				.returns(NOTIFY_URI, EspiRegistrationMetadata::thirdPartyNotifyUri)
				.returns(List.of(), EspiRegistrationMetadata::contacts)
				.returns(null, EspiRegistrationMetadata::applicationStatus)
				.returns(null, EspiRegistrationMetadata::clientUri);
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"client_name", "software_id", "software_version", "thirdPartyNotifyUri"})
	@DisplayName("a required value that is absent, blank or not text is refused, naming the field")
	void requiredValueIsRefused(String field) {
		Map<String, Object> absent = required();
		absent.remove(field);
		refused(absent, field);
		refused(with(field, ""), field);
		refused(with(field, "  \t"), field);
		refused(with(field, 7), field);
	}

	static Stream<Arguments> limits() {
		return Stream.of(Arguments.of("client_name", 200), Arguments.of("software_id", 256),
				Arguments.of("software_version", 32), Arguments.of("thirdPartyApplicationDescription", 256),
				Arguments.of("thirdPartyPhone", 32));
	}

	@ParameterizedTest(name = "{0} {1}")
	@MethodSource("limits")
	@DisplayName("a text value is accepted at its limit and refused one above")
	void textLimits(String field, int limit) {
		assertThatCode(() -> EspiRegistrationMetadata.from(with(field, "x".repeat(limit)), false))
				.doesNotThrowAnyException();
		refused(with(field, "x".repeat(limit + 1)), field);
	}

	@Test
	@DisplayName("the limit counts UTF-16 units, as the Data Custodian's @Size does, not code points")
	void limitCountsUtf16Units() {
		String emoji = "\uD83D\uDE00";

		assertThatCode(() -> EspiRegistrationMetadata.from(with("software_version", emoji.repeat(16)), false))
				.doesNotThrowAnyException();
		assertThatCode(() -> EspiRegistrationMetadata.from(with("software_version", "v".repeat(30) + emoji), false))
				.doesNotThrowAnyException();
		refused(with("software_version", "v".repeat(31) + emoji), "software_version");
		refused(with("software_version", emoji.repeat(17)), "software_version");
		refused(with("contacts", List.of("c".repeat(255) + emoji)), "contacts");
	}

	static Stream<String> urlFields() {
		return Stream.of("thirdPartyNotifyUri", "client_uri", "logo_uri", "tos_uri", "policy_uri",
				"thirdPartyUserPortalScreenURI");
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("urlFields")
	@ValueSource(strings = "jwks_uri")
	@DisplayName("a URL, jwks_uri included, is accepted at 500 characters and refused one above")
	void urlLimit(String field) {
		String prefix = "https://tp.example/";
		assertThatCode(() -> EspiRegistrationMetadata.from(with(field, prefix + "a".repeat(500 - prefix.length())), false))
				.doesNotThrowAnyException();
		refused(with(field, prefix + "a".repeat(501 - prefix.length())), field);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("urlFields")
	@DisplayName("a URL that is relative, has no host, is ftp, has a fragment or is not text is refused, naming the field")
	void badUrlIsRefused(String field) {
		for (String url : List.of("/relative", "https:///nohost", "ftp://tp.example/x", "tp.example/x",
				"https://tp.example/x#frag", "", "not a url")) {
			refused(with(field, url), field);
		}
		refused(with(field, 5), field);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("urlFields")
	@DisplayName("http is refused where https is required, and accepted otherwise")
	void httpNeedsNoHttpsOnlyWhenNotRequired(String field) {
		assertThatCode(() -> EspiRegistrationMetadata.from(with(field, "http://tp.example/x"), false))
				.doesNotThrowAnyException();
		refused(with(field, "http://tp.example/x"), true, field);
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"https://user@tp.example/notify", "https://user:pw@tp.example/notify"})
	@DisplayName("the notify URI must have no userinfo")
	void notifyUriHasNoUserinfo(String url) {
		refused(with("thirdPartyNotifyUri", url), "thirdPartyNotifyUri");
	}

	static Stream<Arguments> codes() {
		return Stream.of(Arguments.of("thirdPartyApplicationStatus", 4), Arguments.of("thirdPartyApplicationType", 4),
				Arguments.of("thirdPartyApplicationUse", 5));
	}

	@ParameterizedTest(name = "{0} 1..{1}")
	@MethodSource("codes")
	@DisplayName("a code is accepted from 1 to its maximum; 0, one above, a string and a fraction are refused")
	void codeRange(String field, int max) {
		for (int code = 1; code <= max; code++) {
			int value = code;
			assertThatCode(() -> EspiRegistrationMetadata.from(with(field, value), false)).doesNotThrowAnyException();
		}
		refused(with(field, 0), field);
		refused(with(field, max + 1), field);
		refused(with(field, 9), field);
		refused(with(field, "1"), field);
		refused(with(field, 1.5), field);
	}

	@Test
	@DisplayName("the codes come back as integers")
	void codesAreIntegers() {
		Map<String, Object> claims = required();
		claims.put("thirdPartyApplicationStatus", 1);
		claims.put("thirdPartyApplicationType", 2L);
		claims.put("thirdPartyApplicationUse", 3);

		assertThat(EspiRegistrationMetadata.from(claims, false).toClaims())
				.containsEntry("thirdPartyApplicationStatus", 1)
				.containsEntry("thirdPartyApplicationType", 2)
				.containsEntry("thirdPartyApplicationUse", 3);
	}

	@Test
	@DisplayName("contacts: at most 10, each at most 256 characters, none blank, and a list")
	void contacts() {
		List<String> ten = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			ten.add("c" + i + "@example.com");
		}
		assertThatCode(() -> EspiRegistrationMetadata.from(with("contacts", ten), false)).doesNotThrowAnyException();
		assertThatCode(() -> EspiRegistrationMetadata.from(with("contacts", List.of("x".repeat(256))), false))
				.doesNotThrowAnyException();

		List<String> eleven = new ArrayList<>(ten);
		eleven.add("c10@example.com");
		refused(with("contacts", eleven), "contacts");
		refused(with("contacts", List.of("x".repeat(257))), "contacts");
		refused(with("contacts", "a@example.com"), "contacts");
		refused(with("contacts", List.of("a@example.com", " ")), "contacts");
		refused(with("contacts", List.of("a@example.com", 5)), "contacts");
	}

	@Test
	@DisplayName("a duplicate contact is kept once, in order")
	void duplicateContactsAreKeptOnce() {
		EspiRegistrationMetadata metadata = EspiRegistrationMetadata.from(
				with("contacts", List.of("b@example.com", "a@example.com", "b@example.com")), false);

		assertThat(metadata.contacts()).containsExactly("b@example.com", "a@example.com");
	}

	@Test
	@DisplayName("duplicates count once toward the limit of 10")
	void duplicatesCountOnce() {
		List<String> twelve = new ArrayList<>();
		for (int i = 0; i < 12; i++) {
			twelve.add("c" + (i % 10) + "@example.com");
		}

		assertThat(EspiRegistrationMetadata.from(with("contacts", twelve), false).contacts()).hasSize(10);
	}

	static Stream<Arguments> unwritableText() {
		return Stream.of(Arguments.of("client_name", "bad\u0001name"), Arguments.of("software_id", "bad\u0000id"),
				Arguments.of("software_version", "1\u001b"), Arguments.of("thirdPartyPhone", "555\u007f"),
				Arguments.of("thirdPartyApplicationDescription", "a\u0085b"),
				Arguments.of("client_name", "lone\uD800surrogate"), Arguments.of("client_name", "lone\uDC00surrogate"),
				Arguments.of("client_name", "\uFFFE"), Arguments.of("client_uri", "https://tp.example/\u0001"));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("unwritableText")
	@DisplayName("text with a control character or a lone surrogate is refused, naming the field")
	void unwritableTextIsRefused(String field, String value) {
		refused(with(field, value), field);
	}

	@Test
	@DisplayName("a contact with a control character is refused; tab and line breaks are text")
	void contactText() {
		refused(with("contacts", List.of("a\u0001@example.com")), "contacts");
		assertThatCode(() -> EspiRegistrationMetadata.from(with("thirdPartyApplicationDescription", "a\tb\r\nc"), false))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("an error quotes a request value only as printable text of at most 64 characters")
	void errorsQuotePrintably() {
		String value = "ftp://tp.example/\r\nforged log line " + "x".repeat(100);

		assertThatThrownBy(() -> EspiRegistrationMetadata.from(with("client_uri", value), false))
				.message().doesNotContain("\r", "\n", "x".repeat(70));
	}

	@Test
	@DisplayName("an unknown member is ignored, and not echoed")
	void unknownMembersAreIgnored() {
		Map<String, Object> claims = with("something_new", "value");
		claims.put("redirect_uris", List.of("https://tp.example/cb"));

		assertThat(EspiRegistrationMetadata.from(claims, false).toClaims())
				.doesNotContainKeys("something_new", "redirect_uris");
	}

	@Test
	@DisplayName("toClaims uses the registration's member names and leaves out what is not set")
	void toClaimsLeavesNullsOut() {
		Map<String, Object> claims = required();
		claims.put("client_uri", "https://tp.example/");
		claims.put("logo_uri", "https://tp.example/logo.png");
		claims.put("tos_uri", "https://tp.example/tos");
		claims.put("policy_uri", "https://tp.example/policy");
		claims.put("contacts", List.of("a@example.com"));
		claims.put("thirdPartyApplicationDescription", "Describes it");
		claims.put("thirdPartyApplicationStatus", 1);
		claims.put("thirdPartyApplicationType", 2);
		claims.put("thirdPartyApplicationUse", 3);
		claims.put("thirdPartyPhone", "+1 555 0100");
		claims.put("thirdPartyUserPortalScreenURI", "https://tp.example/portal");

		assertThat(EspiRegistrationMetadata.from(claims, false).toClaims()).isEqualTo(claims);
		assertThat(EspiRegistrationMetadata.from(required(), false).toClaims()).isEqualTo(required());
	}
}
