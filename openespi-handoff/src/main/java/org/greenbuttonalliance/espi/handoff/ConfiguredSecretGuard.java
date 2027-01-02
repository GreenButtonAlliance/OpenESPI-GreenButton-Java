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

import java.util.Arrays;
import java.util.Set;

/**
 * Refuses to start with a configured secret that anyone could know (GHSA-4h4v-hh24-64hj).
 *
 * <p>A credential never falls back to a value written in this repository: it has no default in code or in a
 * base {@code application.yml}, and its dev value lives only in the dev profile files. Outside the dev
 * profiles, a secret must be set, must not be one of the values published in the source, and must be at
 * least {@value #MIN_LENGTH} characters. In the dev profiles it must only be set.</p>
 *
 * <p>Used by the Authorization Server and the Data Custodian, which both depend on this module. The Third
 * Party depends only on {@code openespi-common} and applies the same rule there with common's dev-profile
 * list. This class holds no ESPI types.</p>
 */
public final class ConfiguredSecretGuard {

	/**
	 * The profiles that may run with a published dev secret: {@code openespi-common}'s
	 * {@code EspiIdProperties.DEV_PROFILES} plus the Authorization Server's test profile {@code testcontainers}.
	 */
	public static final Set<String> DEV_PROFILES = Set.of(
			"local", "dev-mysql", "dev-postgresql", "test", "test-mysql", "test-postgresql", "test-postgres",
			"testcontainers");

	/** Minimum secret length outside the dev profiles, the same as {@code espi.ids.name-secret}. */
	public static final int MIN_LENGTH = 32;

	/** {@code espi.handoff.signing-key}: the former default and the committed dev value. */
	public static final Set<String> PUBLISHED_HANDOFF_SIGNING_KEYS = Set.of(
			"dev-only-handoff-signing-key-change-me", "dev-only-handoff-signing-key-not-for-deployment");

	/**
	 * {@code espi.backchannel.client-secret}, shared by the Authorization Server and the Data Custodian: the former
	 * default and the committed dev value.
	 */
	public static final Set<String> PUBLISHED_BACKCHANNEL_SECRETS = Set.of(
			"change-me-in-production", "dev-only-backchannel-secret-not-for-deployment");

	/**
	 * {@code espi.field.encryption.key} (32 random bytes in Base64): the committed dev values of the Data Custodian
	 * (#251), which encrypts a Third Party's client secret and registration access token at rest, and of the Third
	 * Party (#453), whose {@code ConfiguredSecretsCheck} lists both too.
	 */
	public static final Set<String> PUBLISHED_FIELD_ENCRYPTION_KEYS = Set.of(
			"dH0UOHkfcSqegOlcbkdQjxPgAKFvduVqdoKg6pMr5eQ=", "gZm4/a+JnrekqV7aFYZAuQdjybeJ1AOcECNOsnmC968=");

	private ConfiguredSecretGuard() {
	}

	/**
	 * Refuses an unsafe secret.
	 *
	 * @param property       the property name, for the message
	 * @param envVar         the environment variable that sets it, for the message
	 * @param value          the configured value; never written to a message or a log
	 * @param published      values written in this repository (old defaults and committed dev values)
	 * @param activeProfiles the active Spring profiles
	 * @throws IllegalStateException naming the property and its environment variable, never the value
	 */
	public static void require(String property, String envVar, String value, Set<String> published,
			String[] activeProfiles) {
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(property + " is required (set " + envVar + ")");
		}
		if (isDevOnly(activeProfiles)) {
			return;
		}
		// A jar started without SPRING_PROFILES_ACTIVE has no active profile, and a mixed set such as prod,local
		// is still a deployment: both are held to the deployment rule. Compared without surrounding whitespace, so a
		// published value read from a secret file with a trailing newline is still refused.
		if (published.contains(value.strip())) {
			throw new IllegalStateException(property + " is a value published in the source repository, which is"
					+ " allowed only when every active profile is one of " + DEV_PROFILES + "; set " + envVar
					+ " to a strong random value");
		}
		if (value.strip().length() < MIN_LENGTH) {
			throw new IllegalStateException(property + " must be at least " + MIN_LENGTH
					+ " characters outside the dev profiles; set " + envVar + " to a strong random value");
		}
	}

	/** Whether there is at least one active profile and every one is a dev profile. */
	public static boolean isDevOnly(String[] activeProfiles) {
		return activeProfiles.length > 0 && Arrays.stream(activeProfiles).allMatch(DEV_PROFILES::contains);
	}
}
