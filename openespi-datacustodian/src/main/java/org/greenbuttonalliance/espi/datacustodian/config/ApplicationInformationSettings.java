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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Base64;

/**
 * The two settings a Third Party's registration needs (#251), both checked at startup.
 *
 * <ul>
 * <li>{@code espi.datacustodian.id} ({@code ESPI_DATACUSTODIAN_ID}): the {@code dataCustodianId} the DC publishes in
 * every ApplicationInformation; 2 to 64 characters, no surrounding whitespace. No default in a base
 * {@code application.yml}; the dev profiles set {@code data_custodian}.</li>
 * <li>{@code espi.field.encryption.key} ({@code ESPI_FIELD_ENCRYPTION_KEY}): 32 random bytes in Base64, which
 * encrypt a Third Party's client secret and registration access token at rest. It is held to the rule of every
 * configured secret ({@link ConfiguredSecretGuard}): set, and outside the dev profiles not the published dev
 * value.</li>
 * </ul>
 *
 * <p>The check lives here, not in {@code openespi-common}'s {@code FieldEncryptionConverter}, because common has no
 * dependency on {@code openespi-handoff} and the Third Party uses the converter without a key. Messages name the
 * property and its environment variable, never the value.</p>
 */
@Component
public class ApplicationInformationSettings {

	static final String ID_PROPERTY = "espi.datacustodian.id";
	static final String ID_ENV_VAR = "ESPI_DATACUSTODIAN_ID";
	static final String KEY_PROPERTY = "espi.field.encryption.key";
	static final String KEY_ENV_VAR = "ESPI_FIELD_ENCRYPTION_KEY";

	private static final int MIN_ID_LENGTH = 2;
	private static final int MAX_ID_LENGTH = 64;
	private static final int KEY_BYTES = 32;

	private final String dataCustodianId;

	public ApplicationInformationSettings(
			@Value("${" + ID_PROPERTY + ":}") String dataCustodianId,
			@Value("${" + KEY_PROPERTY + ":}") String encryptionKey,
			Environment environment) {
		requireValidId(dataCustodianId);
		ConfiguredSecretGuard.require(KEY_PROPERTY, KEY_ENV_VAR, encryptionKey,
				ConfiguredSecretGuard.PUBLISHED_FIELD_ENCRYPTION_KEYS, environment.getActiveProfiles());
		requireValidKey(encryptionKey);
		this.dataCustodianId = dataCustodianId;
	}

	/** The id the DC publishes as {@code dataCustodianId}. */
	public String dataCustodianId() {
		return dataCustodianId;
	}

	private static void requireValidId(String id) {
		if (id == null || id.isBlank()) {
			throw new IllegalStateException(ID_PROPERTY + " is required (set " + ID_ENV_VAR + ")");
		}
		if (!id.equals(id.strip()) || id.length() < MIN_ID_LENGTH || id.length() > MAX_ID_LENGTH) {
			throw new IllegalStateException(ID_PROPERTY + " must be " + MIN_ID_LENGTH + " to " + MAX_ID_LENGTH
					+ " characters with no surrounding whitespace (set " + ID_ENV_VAR + ")");
		}
	}

	private static void requireValidKey(String key) {
		byte[] decoded;
		try {
			decoded = Base64.getDecoder().decode(key.strip());
		}
		catch (IllegalArgumentException e) {
			// The cause is not carried: its text can echo the key
			throw new IllegalStateException(invalidKeyMessage());
		}
		// Canonical Base64 only: the decoder also takes an unpadded key, which would get past the published-value check
		if (decoded.length != KEY_BYTES || !Base64.getEncoder().encodeToString(decoded).equals(key.strip())) {
			throw new IllegalStateException(invalidKeyMessage());
		}
	}

	private static String invalidKeyMessage() {
		return KEY_PROPERTY + " must be " + KEY_BYTES + " random bytes in Base64 (set " + KEY_ENV_VAR + ")";
	}
}
