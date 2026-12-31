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

package org.greenbuttonalliance.espi.datacustodian.config;

import org.greenbuttonalliance.espi.common.ids.EspiIdProperties;
import org.greenbuttonalliance.espi.handoff.ConfiguredSecretGuard;
import org.greenbuttonalliance.espi.handoff.SignedHandoffCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * GHSA-4h4v-hh24-64hj: the Data Custodian's shared secrets (introspection client secret, back-channel secret,
 * handoff signing key, and since #251 the field encryption key and the data custodian id) have no default. A jar
 * started without a profile refuses to start; each DC dev profile starts with its committed dev values.
 */
class PublishedSecretsRefusedTest {

	private static final String INTROSPECTION = "espi.authorization-server.client-secret";
	private static final String BACKCHANNEL = "espi.backchannel.client-secret";
	private static final String HANDOFF = "espi.handoff.signing-key";
	private static final String DATA_CUSTODIAN_ID = "espi.datacustodian.id";
	private static final String FIELD_KEY = "espi.field.encryption.key";

	@Test
	void aJarStartedWithoutAProfileRefusesTheMissingIntrospectionSecret() {
		StandardEnvironment environment = ProfileConfig.loadWithoutProfile();

		assertThatIllegalStateException()
				.isThrownBy(() -> introspector(environment))
				.withMessage(INTROSPECTION + " is required (set AUTHORIZATION_SERVER_CLIENT_SECRET)");
	}

	@Test
	void aJarStartedWithoutAProfileRefusesTheMissingBackchannelSecret() {
		StandardEnvironment environment = ProfileConfig.loadWithoutProfile();

		assertThatIllegalStateException()
				.isThrownBy(() -> backchannel(environment))
				.withMessage(BACKCHANNEL + " is required (set BACKCHANNEL_CLIENT_SECRET)");
	}

	@Test
	void aJarStartedWithoutAProfileRefusesTheMissingHandoffSigningKey() {
		StandardEnvironment environment = ProfileConfig.loadWithoutProfile();

		assertThatIllegalStateException()
				.isThrownBy(() -> new SignedHandoffCodec(environment.getProperty(HANDOFF, ""), environment))
				.withMessage(HANDOFF + " is required (set ESPI_HANDOFF_SIGNING_KEY)");
	}

	/** #251: the missing data custodian id is the first thing the settings refuse without a profile. */
	@Test
	void aJarStartedWithoutAProfileRefusesTheMissingDataCustodianId() {
		StandardEnvironment environment = ProfileConfig.loadWithoutProfile();

		assertThatIllegalStateException()
				.isThrownBy(() -> settings(environment))
				.withMessage(DATA_CUSTODIAN_ID + " is required (set ESPI_DATACUSTODIAN_ID)");
	}

	/** #251: with an id given, the missing field encryption key is what a jar without a profile is refused for. */
	@Test
	void aJarStartedWithoutAProfileRefusesTheMissingFieldEncryptionKey() {
		StandardEnvironment environment = ProfileConfig.loadWithoutProfile();

		assertThatIllegalStateException()
				.isThrownBy(() -> new ApplicationInformationSettings("data_custodian",
						environment.getProperty(FIELD_KEY, ""), environment))
				.withMessage(FIELD_KEY + " is required (set ESPI_FIELD_ENCRYPTION_KEY)");
	}

	/** The DC's own profile files: each sets all the dev values. */
	@ParameterizedTest
	@ValueSource(strings = {"local", "dev-mysql", "dev-postgresql", "test"})
	void eachDevProfileStartsWithItsCommittedValues(String profile) {
		StandardEnvironment environment = ProfileConfig.load(profile);

		assertThatCode(() -> {
			introspector(environment);
			backchannel(environment);
			new SignedHandoffCodec(environment.getProperty(HANDOFF, ""), environment);
			settings(environment);
		}).doesNotThrowAnyException();
		assertThat(settings(environment).dataCustodianId()).isEqualTo("data_custodian");
	}

	/** The dev key in the profile files is the one in the published list, so a deployment refuses it. */
	@ParameterizedTest
	@ValueSource(strings = {"local", "dev-mysql", "dev-postgresql", "test"})
	void theCommittedDevFieldEncryptionKeyIsThePublishedOne(String profile) {
		assertThat(ProfileConfig.load(profile).getProperty(FIELD_KEY))
				.isIn(ConfiguredSecretGuard.PUBLISHED_FIELD_ENCRYPTION_KEYS);
	}

	/** The DC depends on both lists; the handoff's must allow every profile common's allows. */
	@Test
	void theHandoffDevProfilesCoverCommonsDevProfiles() {
		assertThat(ConfiguredSecretGuard.DEV_PROFILES).containsAll(EspiIdProperties.DEV_PROFILES);
	}

	private static ApplicationInformationSettings settings(StandardEnvironment environment) {
		return new ApplicationInformationSettings(environment.getProperty(DATA_CUSTODIAN_ID, ""),
				environment.getProperty(FIELD_KEY, ""), environment);
	}

	private static void introspector(StandardEnvironment environment) {
		SecurityConfiguration configuration = new SecurityConfiguration();
		ReflectionTestUtils.setField(configuration, "clientSecret", environment.getProperty(INTROSPECTION, ""));
		ReflectionTestUtils.setField(configuration, "introspectionUri", "http://localhost:9999/oauth2/introspect");
		ReflectionTestUtils.setField(configuration, "clientId", "datacustodian");
		configuration.introspector(environment);
	}

	private static void backchannel(StandardEnvironment environment) {
		new BackchannelSecurityConfiguration("as-backchannel", environment.getProperty(BACKCHANNEL, ""), environment);
	}
}
