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

package org.greenbuttonalliance.espi.thirdparty.config;

import org.greenbuttonalliance.espi.common.ids.EspiIdProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties;
import org.springframework.core.env.StandardEnvironment;

import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * GHSA-4h4v-hh24-64hj: no Third Party client secret, and since #453 no field encryption key, falls back to a value
 * published in the repository.
 */
class ConfiguredSecretsCheckTest {

	private static final String PROPERTY = "espi.authorization-server.client-secret";
	private static final String ENV_VAR = "AUTHORIZATION_SERVER_CLIENT_SECRET";
	private static final String[] PROD = {"prod"};
	private static final String KEY_PROPERTY = "espi.field.encryption.key";
	private static final String KEY_ENV_VAR = "ESPI_FIELD_ENCRYPTION_KEY";
	private static final String STRONG_SECRET = "the-secret-the-authorization-server-issued-0123456789";
	/** A throwaway key made for this test; not a deployment value and not a published one. */
	private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

	@Test
	void aJarStartedWithoutAProfileRefusesTheMissingClientSecret() {
		StandardEnvironment environment = ProfileConfig.loadWithoutProfile();

		assertThatIllegalStateException()
				.isThrownBy(() -> check(environment))
				.withMessage(PROPERTY + " is required (set " + ENV_VAR + ")");
	}

	/** Without the introspection secret, each registration's secret (which falls back to it) is refused too. */
	@Test
	void aJarStartedWithoutAProfileRefusesTheMissingRegistrationSecrets() {
		StandardEnvironment environment = ProfileConfig.loadWithoutProfile();

		assertThat(registrations(environment).getRegistration()).isNotEmpty().allSatisfy((id, registration) ->
				assertThatIllegalStateException()
						.isThrownBy(() -> ConfiguredSecretsCheck.require("spring.security.oauth2.client.registration."
								+ id + ".client-secret", ConfiguredSecretsCheck.REGISTRATION_SECRET_SOURCES, registration.getClientSecret(),
								environment.getActiveProfiles()))
						.withMessageContaining("is required"));
	}

	/** A registration's secret can be set three ways; the message names each, not only OAUTH2_CLIENT_SECRET. */
	@Test
	void aRefusedRegistrationSecretNamesEveryWayToSetIt() {
		StandardEnvironment prod = new StandardEnvironment();
		prod.setActiveProfiles(PROD);
		OAuth2ClientProperties properties = new OAuth2ClientProperties();
		OAuth2ClientProperties.Registration registration = new OAuth2ClientProperties.Registration();
		registration.setClientSecret("tp-secret");
		properties.getRegistration().put("datacustodian-daily", registration);
		StaticListableBeanFactory beans = new StaticListableBeanFactory();
		beans.addBean("oauth2ClientProperties", properties);

		assertThatIllegalStateException()
				.isThrownBy(() -> new ConfiguredSecretsCheck(prod, STRONG_SECRET, KEY,
						beans.getBeanProvider(OAuth2ClientProperties.class)))
				.withMessageStartingWith("spring.security.oauth2.client.registration.datacustodian-daily.client-secret")
				.withMessageContaining("published in the source repository")
				.withMessageContaining("set the property (in a profile file, -D or SPRING_APPLICATION_JSON), else"
						+ " OAUTH2_CLIENT_SECRET, else AUTHORIZATION_SERVER_CLIENT_SECRET");
	}

	@ParameterizedTest
	@ValueSource(strings = {"tp-secret\n", " test-secret ", "\tsecret\r\n"})
	void aPublishedSecretWithSurroundingWhitespaceIsStillRefused(String padded) {
		assertThatIllegalStateException()
				.isThrownBy(() -> ConfiguredSecretsCheck.require(PROPERTY, ENV_VAR, padded, PROD))
				.withMessageContaining("published in the source repository");
	}

	/** The Third Party's own profile files: each sets the dev value every registration then uses. */
	@ParameterizedTest
	@ValueSource(strings = {"local", "dev-mysql", "dev-postgresql", "test"})
	void eachDevProfileStartsWithItsCommittedValues(String profile) {
		StandardEnvironment environment = ProfileConfig.load(profile);

		assertThatCode(() -> check(environment)).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"   "})
	void aMissingSecretIsRefusedEvenInADevProfile(String value) {
		assertThatIllegalStateException()
				.isThrownBy(() -> ConfiguredSecretsCheck.require(PROPERTY, ENV_VAR, value, new String[] {"local"}))
				.withMessage(PROPERTY + " is required (set " + ENV_VAR + ")");
	}

	static Stream<String> publishedSecrets() {
		return ConfiguredSecretsCheck.PUBLISHED_CLIENT_SECRETS.stream();
	}

	@ParameterizedTest
	@MethodSource("publishedSecrets")
	void aPublishedSecretIsRefusedOutsideTheDevProfiles(String published) {
		assertThatIllegalStateException()
				.isThrownBy(() -> ConfiguredSecretsCheck.require(PROPERTY, ENV_VAR, published, PROD))
				.withMessageContaining("published in the source repository")
				.withMessageContaining(ENV_VAR);
	}

	@Test
	void aShortSecretIsRefusedOutsideTheDevProfilesAndTheMessageNeverHoldsIt() {
		String shortSecret = "y".repeat(ConfiguredSecretsCheck.MIN_LENGTH - 1);
		assertThatIllegalStateException()
				.isThrownBy(() -> ConfiguredSecretsCheck.require(PROPERTY, ENV_VAR, shortSecret, PROD))
				.withMessageContaining("at least " + ConfiguredSecretsCheck.MIN_LENGTH + " characters")
				.withMessageNotContaining(shortSecret);
	}

	@Test
	void aDevProfileMixedWithAnotherIsADeployment() {
		assertThatIllegalStateException()
				.isThrownBy(() -> ConfiguredSecretsCheck.require(PROPERTY, ENV_VAR, "tp-secret",
						new String[] {"prod", "local"}))
				.withMessageContaining("published in the source repository");
	}

	static Stream<String> devProfiles() {
		return EspiIdProperties.DEV_PROFILES.stream();
	}

	@ParameterizedTest
	@MethodSource("devProfiles")
	void aPublishedSecretIsAllowedInEachDevProfile(String profile) {
		assertThatCode(() -> ConfiguredSecretsCheck.require(PROPERTY, ENV_VAR, "tp-secret", new String[] {profile}))
				.doesNotThrowAnyException();
	}

	@Test
	void aStrongUnpublishedSecretIsAllowedOutsideTheDevProfiles() {
		assertThatCode(() -> ConfiguredSecretsCheck.require(PROPERTY, ENV_VAR, STRONG_SECRET, PROD))
				.doesNotThrowAnyException();
	}

	/** #453: the tokens of a customer's grant are never stored readable, so the key is required like a secret. */
	@Test
	void aJarStartedWithoutAProfileRefusesTheMissingFieldEncryptionKey() {
		StandardEnvironment environment = ProfileConfig.loadWithoutProfile();

		assertThatIllegalStateException()
				.isThrownBy(() -> checkKey(environment, environment.getProperty(KEY_PROPERTY)))
				.withMessage(KEY_PROPERTY + " is required (set " + KEY_ENV_VAR + ")");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"   "})
	void aMissingFieldEncryptionKeyIsRefusedEvenInADevProfile(String key) {
		assertThatIllegalStateException()
				.isThrownBy(() -> checkKey(key, "local"))
				.withMessage(KEY_PROPERTY + " is required (set " + KEY_ENV_VAR + ")");
	}

	/** The dev key in the profile files is in the published list, so a deployment refuses it. */
	@ParameterizedTest
	@ValueSource(strings = {"local", "dev-mysql", "dev-postgresql", "test"})
	void theCommittedDevFieldEncryptionKeyIsAPublishedOne(String profile) {
		assertThat(ProfileConfig.load(profile).getProperty(KEY_PROPERTY))
				.isIn(ConfiguredSecretsCheck.PUBLISHED_FIELD_ENCRYPTION_KEYS);
	}

	static Stream<String> publishedKeys() {
		return ConfiguredSecretsCheck.PUBLISHED_FIELD_ENCRYPTION_KEYS.stream();
	}

	/** Also with a trailing newline, as read from a secret file, and without its padding, which decodes the same. */
	@ParameterizedTest
	@MethodSource("publishedKeys")
	void aPublishedFieldEncryptionKeyIsRefusedOutsideTheDevProfiles(String published) {
		assertThat(List.of(published, published + "\n", published.replace("=", ""))).allSatisfy(key -> {
			assertKeyRefused(key, "prod");
			assertKeyRefused(key);
			assertKeyRefused(key, "prod", "local");
		});
		assertThatCode(() -> checkKey(published, "local")).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@ValueSource(strings = {"not base64 !!", "c2hvcnQ=", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
	void aMalformedFieldEncryptionKeyIsRefusedInAnyProfile(String key) {
		assertKeyRefused(key, "local");
		assertKeyRefused(key, "prod");
	}

	@Test
	void anUnpublishedFieldEncryptionKeyIsAllowedOutsideTheDevProfiles() {
		assertThatCode(() -> checkKey(KEY, "prod")).doesNotThrowAnyException();
	}

	private static void assertKeyRefused(String key, String... profiles) {
		assertThatIllegalStateException()
				.isThrownBy(() -> checkKey(key, profiles))
				.withMessageContaining(KEY_PROPERTY)
				.withMessageContaining(KEY_ENV_VAR)
				.withMessageNotContaining(key.strip());
	}

	private static void checkKey(String key, String... profiles) {
		StandardEnvironment environment = new StandardEnvironment();
		environment.setActiveProfiles(profiles);
		checkKey(environment, key);
	}

	/** Every other secret is sound, so only the key can be refused. */
	private static void checkKey(StandardEnvironment environment, String key) {
		new ConfiguredSecretsCheck(environment, STRONG_SECRET, key,
				new StaticListableBeanFactory().getBeanProvider(OAuth2ClientProperties.class));
	}

	private static void check(StandardEnvironment environment) {
		new ConfiguredSecretsCheck(environment, environment.getProperty(PROPERTY, ""),
				environment.getProperty(KEY_PROPERTY, ""), provider(environment));
	}

	private static OAuth2ClientProperties registrations(StandardEnvironment environment) {
		return Binder.get(environment).bindOrCreate("spring.security.oauth2.client",
				Bindable.of(OAuth2ClientProperties.class));
	}

	private static ObjectProvider<OAuth2ClientProperties> provider(StandardEnvironment environment) {
		StaticListableBeanFactory beans = new StaticListableBeanFactory();
		beans.addBean("oauth2ClientProperties", registrations(environment));
		return beans.getBeanProvider(OAuth2ClientProperties.class);
	}
}
