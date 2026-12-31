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

package org.greenbuttonalliance.espi.handoff;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** GHSA-4h4v-hh24-64hj: no configured secret falls back to a value published in the repository. */
class ConfiguredSecretGuardTest {

	private static final String PROPERTY = "espi.backchannel.client-secret";
	private static final String ENV_VAR = "BACKCHANNEL_CLIENT_SECRET";
	private static final Set<String> PUBLISHED = ConfiguredSecretGuard.PUBLISHED_BACKCHANNEL_SECRETS;
	private static final String STRONG = "a-strong-random-deployment-secret-0123456789";
	private static final String[] PROD = {"prod"};

	private static void require(String value, String... profiles) {
		ConfiguredSecretGuard.require(PROPERTY, ENV_VAR, value, PUBLISHED, profiles);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"   "})
	void aMissingSecretIsRefusedEvenInADevProfile(String value) {
		assertThatThrownBy(() -> require(value, "local"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage(PROPERTY + " is required (set " + ENV_VAR + ")");
		assertThatThrownBy(() -> require(value, PROD))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage(PROPERTY + " is required (set " + ENV_VAR + ")");
	}

	static Stream<String> publishedSecrets() {
		return Stream.of(ConfiguredSecretGuard.PUBLISHED_BACKCHANNEL_SECRETS,
				ConfiguredSecretGuard.PUBLISHED_HANDOFF_SIGNING_KEYS,
				ConfiguredSecretGuard.PUBLISHED_FIELD_ENCRYPTION_KEYS).flatMap(Set::stream);
	}

	@ParameterizedTest
	@MethodSource("publishedSecrets")
	void aPublishedSecretIsRefusedOutsideTheDevProfilesAndTheMessageNeverHoldsIt(String published) {
		Set<String> all = Set.copyOf(publishedSecrets().toList());
		assertThatThrownBy(() -> ConfiguredSecretGuard.require(PROPERTY, ENV_VAR, published, all, PROD))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("published in the source repository")
				.hasMessageContaining(ENV_VAR)
				.hasMessageNotContaining(published);
	}

	@ParameterizedTest
	@ValueSource(strings = {"dev-only-backchannel-secret-not-for-deployment\n",
			" dev-only-backchannel-secret-not-for-deployment ", "\tchange-me-in-production\r\n"})
	void aPublishedSecretWithSurroundingWhitespaceIsStillRefused(String padded) {
		assertThatThrownBy(() -> require(padded, PROD))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("published in the source repository");
	}

	@Test
	void surroundingWhitespaceDoesNotCountTowardsTheMinimumLength() {
		String padded = "x".repeat(ConfiguredSecretGuard.MIN_LENGTH - 1) + "\n";
		assertThatThrownBy(() -> require(padded, PROD))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("at least " + ConfiguredSecretGuard.MIN_LENGTH + " characters");
	}

	@Test
	void aShortSecretIsRefusedOutsideTheDevProfilesAndTheMessageNeverHoldsIt() {
		String shortSecret = "x".repeat(ConfiguredSecretGuard.MIN_LENGTH - 1);
		assertThatThrownBy(() -> require(shortSecret, PROD))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("at least " + ConfiguredSecretGuard.MIN_LENGTH + " characters")
				.hasMessageNotContaining(shortSecret);
	}

	@Test
	void noActiveProfileIsADeployment() {
		assertThatThrownBy(() -> require("dev-only-backchannel-secret-not-for-deployment"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("published in the source repository");
	}

	@Test
	void aDevProfileMixedWithAnotherIsADeployment() {
		assertThatThrownBy(() -> require("dev-only-backchannel-secret-not-for-deployment", "prod", "local"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("published in the source repository");
	}

	static Stream<String> devProfiles() {
		return ConfiguredSecretGuard.DEV_PROFILES.stream();
	}

	@ParameterizedTest
	@MethodSource("devProfiles")
	void aPublishedOrShortSecretIsAllowedInEachDevProfile(String profile) {
		assertThatCode(() -> require("change-me-in-production", profile)).doesNotThrowAnyException();
		assertThatCode(() -> require("short", profile)).doesNotThrowAnyException();
	}

	@Test
	void aStrongUnpublishedSecretIsAllowedOutsideTheDevProfiles() {
		assertThatCode(() -> require(STRONG, PROD)).doesNotThrowAnyException();
		assertThatCode(() -> require(STRONG)).doesNotThrowAnyException();
	}

	@Test
	void theCodecRefusesAPublishedSigningKeyOutsideTheDevProfiles() {
		MockEnvironment prod = new MockEnvironment();
		prod.setActiveProfiles(PROD);
		assertThatThrownBy(() -> new SignedHandoffCodec("dev-only-handoff-signing-key-not-for-deployment", prod))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("espi.handoff.signing-key")
				.hasMessageContaining("ESPI_HANDOFF_SIGNING_KEY");
		assertThatThrownBy(() -> new SignedHandoffCodec("", prod))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("espi.handoff.signing-key is required (set ESPI_HANDOFF_SIGNING_KEY)");
	}

	@Test
	void theCodecAcceptsTheDevSigningKeyInADevProfile() {
		MockEnvironment local = new MockEnvironment();
		local.setActiveProfiles("local");
		assertThatCode(() -> new SignedHandoffCodec("dev-only-handoff-signing-key-not-for-deployment", local))
				.doesNotThrowAnyException();
	}
}
