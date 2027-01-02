/*
 *
 *        Copyright (c) 2027 Green Button Alliance, Inc.
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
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

package org.greenbuttonalliance.espi.common.utils.encryption;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;

/**
 * The setting that holds the field encryption key: 32 random bytes in canonical Base64. {@link FieldEncryptionConverter}
 * reads it, and the Data Custodian and the Third Party check it at startup. Each application has a key of its own.
 */
public final class FieldEncryptionKey {

	public static final String PROPERTY = "espi.field.encryption.key";
	public static final String ENV_VAR = "ESPI_FIELD_ENCRYPTION_KEY";

	private static final int KEY_BYTES = 32;

	private FieldEncryptionKey() {
	}

	/**
	 * The key a configured value holds. Surrounding whitespace is ignored (a secret file's trailing newline).
	 *
	 * @throws IllegalStateException when it is missing or malformed, naming the property and its environment
	 *                               variable, never the value
	 */
	public static SecretKey parse(String value) {
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(PROPERTY + " is required (set " + ENV_VAR + ")");
		}
		String stripped = value.strip();
		byte[] decoded;
		try {
			decoded = Base64.getDecoder().decode(stripped);
		}
		catch (IllegalArgumentException e) {
			// The cause is not carried: its text can echo the key
			throw malformed();
		}
		// Canonical Base64 only: the decoder also takes an unpadded key, which would get past a published-value check
		if (decoded.length != KEY_BYTES || !Base64.getEncoder().encodeToString(decoded).equals(stripped)) {
			throw malformed();
		}
		return new SecretKeySpec(decoded, "AES");
	}

	private static IllegalStateException malformed() {
		return new IllegalStateException(
				PROPERTY + " must be " + KEY_BYTES + " random bytes in Base64 (set " + ENV_VAR + ")");
	}
}
