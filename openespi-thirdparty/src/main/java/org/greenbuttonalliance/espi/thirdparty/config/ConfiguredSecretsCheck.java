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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;

/**
 * Refuses to start with a Third Party client secret that anyone could know (GHSA-4h4v-hh24-64hj).
 *
 * <p>The same rule as {@code openespi-handoff}'s {@code ConfiguredSecretGuard}, which the Authorization Server and
 * the Data Custodian use; the Third Party depends only on {@code openespi-common}, so it applies the rule here with
 * common's {@link EspiIdProperties#DEV_PROFILES}. A secret has no default in code or in a base
 * {@code application.yml}, and its dev value lives only in the dev profile files. Outside the dev profiles it must
 * be set, must not be a value published in the source, and must be at least {@value #MIN_LENGTH} characters; in
 * the dev profiles it must only be set.</p>
 *
 * <p>Checked: {@code espi.authorization-server.client-secret} (actuator token introspection) and the secret of
 * every OAuth client registration under {@code spring.security.oauth2.client.registration}.</p>
 */
@Component
public class ConfiguredSecretsCheck {

	/** Minimum secret length outside the dev profiles, the same as {@code espi.ids.name-secret}. */
	static final int MIN_LENGTH = 32;

	/** The client secret's former default and the committed dev and test values. */
	static final Set<String> PUBLISHED_CLIENT_SECRETS = Set.of("secret", "tp-secret", "test-secret");

	public ConfiguredSecretsCheck(Environment environment,
			@Value("${espi.authorization-server.client-secret:}") String introspectionClientSecret,
			ObjectProvider<OAuth2ClientProperties> clientProperties) {
		String[] activeProfiles = environment.getActiveProfiles();
		require("espi.authorization-server.client-secret", "AUTHORIZATION_SERVER_CLIENT_SECRET",
				introspectionClientSecret, activeProfiles);
		clientProperties.ifAvailable(properties -> properties.getRegistration().forEach((id, registration) ->
				require("spring.security.oauth2.client.registration." + id + ".client-secret", "OAUTH2_CLIENT_SECRET",
						registration.getClientSecret(), activeProfiles)));
	}

	/**
	 * Refuses an unsafe secret.
	 *
	 * @throws IllegalStateException naming the property and its environment variable, never the value
	 */
	static void require(String property, String envVar, String value, String[] activeProfiles) {
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(property + " is required (set " + envVar + ")");
		}
		// A jar started without SPRING_PROFILES_ACTIVE has no active profile, and a mixed set such as prod,local
		// is still a deployment: both are held to the deployment rule.
		if (activeProfiles.length > 0 && Arrays.stream(activeProfiles).allMatch(EspiIdProperties.DEV_PROFILES::contains)) {
			return;
		}
		if (PUBLISHED_CLIENT_SECRETS.contains(value)) {
			throw new IllegalStateException(property + " is a value published in the source repository, which is"
					+ " allowed only when every active profile is one of " + EspiIdProperties.DEV_PROFILES + "; set "
					+ envVar + " to the secret the Authorization Server issued");
		}
		if (value.length() < MIN_LENGTH) {
			throw new IllegalStateException(property + " must be at least " + MIN_LENGTH
					+ " characters outside the dev profiles; set " + envVar + " to the secret the Authorization"
					+ " Server issued");
		}
	}
}
