/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.datacustodian.config;

import org.greenbuttonalliance.espi.handoff.ConfiguredSecretGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/** #251: the id the DC publishes as {@code dataCustodianId} and the key that encrypts a Third Party's secrets. */
@DisplayName("ApplicationInformationSettings: a required data custodian id and field encryption key")
class ApplicationInformationSettingsTest {

	private static final String ID_PROPERTY = "espi.datacustodian.id";
	private static final String KEY_PROPERTY = "espi.field.encryption.key";
	/** A throwaway key made for this test; not a deployment value and not a published one. */
	private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

	private static MockEnvironment environment(String... profiles) {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles(profiles);
		return environment;
	}

	private static ApplicationInformationSettings settings(String id, String key, String... profiles) {
		return new ApplicationInformationSettings(id, key, environment(profiles));
	}

	@Test
	@DisplayName("a valid id and key give the id")
	void givesTheId() {
		assertThat(settings("data_custodian", KEY).dataCustodianId()).isEqualTo("data_custodian");
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "   "})
	@DisplayName("a missing id is refused, naming the property and its environment variable")
	void aMissingIdIsRefused(String id) {
		assertThatIllegalStateException()
				.isThrownBy(() -> settings(id, KEY))
				.withMessage(ID_PROPERTY + " is required (set ESPI_DATACUSTODIAN_ID)");
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "   "})
	@DisplayName("a missing key is refused, with no active profile and in a dev profile")
	void aMissingKeyIsRefused(String key) {
		assertThatIllegalStateException()
				.isThrownBy(() -> settings("data_custodian", key))
				.withMessage(KEY_PROPERTY + " is required (set ESPI_FIELD_ENCRYPTION_KEY)");
		assertThatIllegalStateException()
				.isThrownBy(() -> settings("data_custodian", key, "local"))
				.withMessage(KEY_PROPERTY + " is required (set ESPI_FIELD_ENCRYPTION_KEY)");
	}

	@Test
	@DisplayName("the published dev key is refused outside the dev profiles and the message never holds it")
	void thePublishedKeyIsRefusedOutsideTheDevProfiles() {
		assertThat(ConfiguredSecretGuard.PUBLISHED_FIELD_ENCRYPTION_KEYS).isNotEmpty().allSatisfy(published -> {
			assertThatIllegalStateException()
					.isThrownBy(() -> settings("data_custodian", published))
					.withMessageContaining(KEY_PROPERTY)
					.withMessageContaining("ESPI_FIELD_ENCRYPTION_KEY")
					.withMessageNotContaining(published);
			assertThatIllegalStateException()
					.isThrownBy(() -> settings("data_custodian", published, "prod"))
					.withMessageNotContaining(published);
			assertThatCode(() -> settings("data_custodian", published, "local")).doesNotThrowAnyException();
		});
	}

	@Test
	@DisplayName("the published dev key without its padding is refused with no profile, and the message never holds it")
	void thePublishedKeyWithoutItsPaddingIsRefused() {
		assertThat(ConfiguredSecretGuard.PUBLISHED_FIELD_ENCRYPTION_KEYS).isNotEmpty().allSatisfy(published -> {
			String unpadded = published.replace("=", "");
			assertThat(Base64.getDecoder().decode(unpadded)).isEqualTo(Base64.getDecoder().decode(published));

			assertThatIllegalStateException()
					.isThrownBy(() -> settings("data_custodian", unpadded))
					.withMessageContaining(KEY_PROPERTY)
					.withMessageContaining("ESPI_FIELD_ENCRYPTION_KEY")
					.withMessageNotContaining(unpadded);
		});
	}

	@ParameterizedTest
	@ValueSource(strings = {"a", " utility ", "utility ", " utility"})
	@DisplayName("an id of one character or with surrounding whitespace is refused in any profile")
	void aMalformedIdIsRefused(String id) {
		assertThatIllegalStateException()
				.isThrownBy(() -> settings(id, KEY, "local"))
				.withMessageContaining(ID_PROPERTY)
				.withMessageContaining("ESPI_DATACUSTODIAN_ID");
	}

	@Test
	@DisplayName("an id of 65 characters is refused, 2 and 64 are accepted")
	void theIdLengthBounds() {
		assertThatIllegalStateException().isThrownBy(() -> settings("x".repeat(65), KEY, "local"))
				.withMessageContaining(ID_PROPERTY);
		assertThatCode(() -> settings("xy", KEY, "local")).doesNotThrowAnyException();
		assertThatCode(() -> settings("x".repeat(64), KEY, "local")).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@ValueSource(strings = {"not base64 !!", "c2hvcnQ=", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
	@DisplayName("a key that is not Base64 or not 32 bytes is refused in any profile, and the message never holds it")
	void aMalformedKeyIsRefused(String key) {
		assertThatIllegalStateException()
				.isThrownBy(() -> settings("data_custodian", key, "local"))
				.withMessageContaining(KEY_PROPERTY)
				.withMessageContaining("ESPI_FIELD_ENCRYPTION_KEY")
				.withMessageNotContaining(key);
	}
}
