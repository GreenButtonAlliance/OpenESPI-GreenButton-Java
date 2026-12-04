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

import org.greenbuttonalliance.espi.common.ids.EspiIdConfiguration;
import org.greenbuttonalliance.espi.common.ids.EspiIdProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/**
 * A packaged Data Custodian started without {@code SPRING_PROFILES_ACTIVE} must not fall back to a dev profile and
 * run with the committed dev name secret (#368, PR #378 review): it refuses to start. {@code mvn spring-boot:run}
 * keeps its dev-mysql default through the {@code spring-boot.run.profiles} Maven property.
 */
class NoProfileRefusesTheDevSecretTest {

	@Test
	void aJarStartedWithoutAProfileHasNoActiveProfile() {
		assertThat(ProfileConfig.loadWithoutProfile().getActiveProfiles()).isEmpty();
	}

	/** The check reads only the jar's own configuration, whatever the shell running the tests exports (round 2). */
	@Test
	void theTestShellsProfileDoesNotReachTheCheck() {
		String before = System.setProperty("spring.profiles.active", "dev-mysql");
		try {
			assertThat(ProfileConfig.loadWithoutProfile().getActiveProfiles()).isEmpty();
		}
		finally {
			// Put back what the test JVM had (Surefire passes Maven -D properties in), not just clear it
			if (before == null) {
				System.clearProperty("spring.profiles.active");
			}
			else {
				System.setProperty("spring.profiles.active", before);
			}
		}
	}

	@Test
	void aJarStartedWithoutAProfileRefusesToStart() {
		StandardEnvironment environment = ProfileConfig.loadWithoutProfile();
		EspiIdProperties properties = Binder.get(environment)
				.bindOrCreate("espi.ids", Bindable.of(EspiIdProperties.class));

		assertThatIllegalStateException()
				.isThrownBy(() -> new EspiIdConfiguration().custodianIdGenerator(properties, environment))
				.withMessageContaining("espi.ids.")
				.withMessageNotContaining(EspiIdProperties.DEV_NAME_SECRET);
	}
}
