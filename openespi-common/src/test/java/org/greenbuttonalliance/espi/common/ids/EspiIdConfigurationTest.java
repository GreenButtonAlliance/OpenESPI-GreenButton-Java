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

package org.greenbuttonalliance.espi.common.ids;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * Startup checks for the id properties (#368): both are required, the secret is at least 32 characters,
 * and the committed dev secret starts only in the exact dev and test profiles (matching #374).
 */
@DisplayName("espi.ids.* startup checks (#368)")
class EspiIdConfigurationTest {

	private static final String REAL_SECRET = "a-real-deployment-secret-of-at-least-32-chars";

	private final ApplicationContextRunner runner =
			new ApplicationContextRunner().withUserConfiguration(EspiIdConfiguration.class);

	@ParameterizedTest
	@ValueSource(strings = {"espi.ids.custodian-domain", "espi.ids.name-secret"})
	void aMissingDomainOrSecretFailsToStart(String missing) {
		ApplicationContextRunner configured = runner.withPropertyValues("spring.profiles.active=prod");
		if (!missing.equals("espi.ids.custodian-domain")) {
			configured = configured.withPropertyValues("espi.ids.custodian-domain=datacustodian.example.com");
		}
		if (!missing.equals("espi.ids.name-secret")) {
			configured = configured.withPropertyValues("espi.ids.name-secret=" + REAL_SECRET);
		}

		configured.run(context -> assertThat(context).hasFailed().getFailure()
				.rootCause().hasMessageContaining(missing).hasMessageNotContaining(REAL_SECRET));
	}

	@Test
	void aSecretShorterThan32CharactersFailsToStart() {
		runner.withPropertyValues("spring.profiles.active=prod",
						"espi.ids.custodian-domain=datacustodian.example.com",
						"espi.ids.name-secret=short-secret-31-characters-long")
				.run(context -> assertThat(context).hasFailed().getFailure()
						.rootCause().hasMessageContaining("espi.ids.name-secret")
						.hasMessageNotContaining("short-secret-31-characters-long"));
	}

	@ParameterizedTest
	@ValueSource(strings = {"prod", "docker", "aws-sandbox", "testcontainers", "development", ""})
	void theDevSecretOutsideTheDevProfilesFailsToStart(String profile) {
		runner.withPropertyValues("spring.profiles.active=" + profile,
						"espi.ids.custodian-domain=datacustodian.dev.invalid",
						"espi.ids.name-secret=" + EspiIdProperties.DEV_NAME_SECRET)
				.run(context -> assertThat(context).hasFailed().getFailure()
						.rootCause().hasMessageContaining("espi.ids.name-secret")
						.hasMessageNotContaining(EspiIdProperties.DEV_NAME_SECRET));
	}

	@ParameterizedTest
	@ValueSource(strings = {"prod,local", "docker,dev-mysql", "test,aws-sandbox"})
	void theDevSecretWithAnyNonDevProfileActiveFailsToStart(String profiles) {
		runner.withPropertyValues("spring.profiles.active=" + profiles,
						"espi.ids.custodian-domain=datacustodian.dev.invalid",
						"espi.ids.name-secret=" + EspiIdProperties.DEV_NAME_SECRET)
				.run(context -> assertThat(context).hasFailed().getFailure()
						.rootCause().hasMessageContaining("espi.ids.name-secret"));
	}

	@Test
	void theDevSecretWithARealDomainFailsToStart() {
		runner.withPropertyValues("spring.profiles.active=dev-mysql",
						"espi.ids.custodian-domain=datacustodian.example.com",
						"espi.ids.name-secret=" + EspiIdProperties.DEV_NAME_SECRET)
				.run(context -> assertThat(context).hasFailed().getFailure()
						.rootCause().hasMessageContaining("espi.ids.custodian-domain")
						.hasMessageContaining(".invalid"));
	}

	@Test
	void theDevSecretWithSurroundingWhitespaceIsStillRecognized() {
		assertThatIllegalStateException()
				.isThrownBy(() -> EspiIdConfiguration.validate(
						new EspiIdProperties("datacustodian.dev.invalid", " " + EspiIdProperties.DEV_NAME_SECRET + "\n"),
						new String[] {"prod"}))
				.withMessageContaining("espi.ids.name-secret");
	}

	@Test
	void aShortSecretPaddedWithSpacesFailsToStart() {
		assertThatIllegalStateException()
				.isThrownBy(() -> EspiIdConfiguration.validate(
						new EspiIdProperties("datacustodian.example.com", "abc" + " ".repeat(29)),
						new String[] {"prod"}))
				.withMessageContaining("at least 32");
	}

	@ParameterizedTest
	@ValueSource(strings = {"https://datacustodian.example.com", "datacustodian.example.com/espi",
			"data custodian.example.com", "-bad.example.com", "datacustodian..example.com"})
	void aDomainThatIsNotABareHostNameFailsToStart(String domain) {
		assertThatIllegalStateException()
				.isThrownBy(() -> EspiIdConfiguration.validate(new EspiIdProperties(domain, REAL_SECRET),
						new String[] {"prod"}))
				.withMessageContaining("espi.ids.custodian-domain");
	}

	static Stream<String> devProfiles() {
		return EspiIdProperties.DEV_PROFILES.stream();
	}

	@ParameterizedTest
	@MethodSource("devProfiles")
	void theDevSecretInADevProfileStarts(String profile) {
		runner.withPropertyValues("spring.profiles.active=" + profile,
						"espi.ids.custodian-domain=datacustodian.dev.invalid",
						"espi.ids.name-secret=" + EspiIdProperties.DEV_NAME_SECRET)
				.run(context -> assertThat(context).hasNotFailed().hasSingleBean(CustodianIdGenerator.class));
	}

	@Test
	void theDevProfilesAreExactlyTheSevenNamedInTheDesign() {
		assertThat(EspiIdProperties.DEV_PROFILES).containsExactlyInAnyOrder(
				"local", "dev-mysql", "dev-postgresql", "test", "test-mysql", "test-postgresql", "test-postgres");
	}

	@Test
	void aRealSecretInProdStarts() {
		runner.withPropertyValues("spring.profiles.active=prod",
						"espi.ids.custodian-domain=datacustodian.example.com",
						"espi.ids.name-secret=" + REAL_SECRET)
				.run(context -> assertThat(context).hasNotFailed().hasSingleBean(CustodianIdGenerator.class));
	}
}
