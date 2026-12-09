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

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/** GHSA-4h4v-hh24-64hj: no Third Party client secret falls back to a value published in the repository. */
class ConfiguredSecretsCheckTest {

	private static final String PROPERTY = "espi.authorization-server.client-secret";
	private static final String ENV_VAR = "AUTHORIZATION_SERVER_CLIENT_SECRET";
	private static final String[] PROD = {"prod"};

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
				.isThrownBy(() -> new ConfiguredSecretsCheck(prod,
						"the-secret-the-authorization-server-issued-0123456789",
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
		assertThatCode(() -> ConfiguredSecretsCheck.require(PROPERTY, ENV_VAR,
				"the-secret-the-authorization-server-issued-0123456789", PROD)).doesNotThrowAnyException();
	}

	private static void check(StandardEnvironment environment) {
		new ConfiguredSecretsCheck(environment, environment.getProperty(PROPERTY, ""), provider(environment));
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
