/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.spec.SecretKeySpec;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

@ExtendWith(OutputCaptureExtension.class)
@DisplayName("FieldEncryptionConverter: AES-256-GCM with a configured key, and nothing without one")
class FieldEncryptionConverterTest {

	/** A throwaway key made for this test; not a deployment value. */
	private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);
	private static final String OTHER_KEY = Base64.getEncoder().encodeToString("another-key-made-for-this-test-!".getBytes());
	private static final String SECRET = "a-third-party-client-secret";

	private static FieldEncryptionConverter converter(String key) {
		FieldEncryptionConverter converter = new FieldEncryptionConverter();
		ReflectionTestUtils.setField(converter, "encryptionKeyBase64", key);
		return converter;
	}

	@Test
	@DisplayName("with a key, the stored text differs from the input and reads back equal")
	void encryptsAndReadsBack() {
		FieldEncryptionConverter converter = converter(KEY);

		String stored = converter.convertToDatabaseColumn(SECRET);

		assertThat(stored).isNotEqualTo(SECRET).doesNotContain(SECRET)
				.satisfies(text -> assertThat(converter.convertToEntityAttribute(text)).isEqualTo(SECRET));
	}

	@Test
	@DisplayName("each encryption uses its own IV, so the same input is stored differently")
	void storesTheSameInputDifferently() {
		FieldEncryptionConverter converter = converter(KEY);

		assertThat(converter.convertToDatabaseColumn(SECRET)).isNotEqualTo(converter.convertToDatabaseColumn(SECRET));
	}

	@ParameterizedTest
	// Not Base64; 5 bytes; 33 bytes; 32 bytes without the padding (not canonical)
	@ValueSource(strings = {"not base64 !!", "c2hvcnQ=", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
			"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
	@DisplayName("a key that is set but unusable throws and never returns the plaintext")
	void anUnusableKeyIsRefused(String key) {
		FieldEncryptionConverter converter = converter(key);

		assertThatIllegalStateException()
				.isThrownBy(() -> converter.convertToDatabaseColumn(SECRET))
				.withMessageContaining("espi.field.encryption.key")
				.withMessageContaining("ESPI_FIELD_ENCRYPTION_KEY")
				.withMessageNotContaining(SECRET)
				.withMessageNotContaining(key);
	}

	@Test
	@DisplayName("a failing encryption throws without the plaintext, and the log holds the class name only")
	void aFailingEncryptionHoldsNoPlaintext(CapturedOutput output) {
		FieldEncryptionConverter converter = converter(KEY);
		// 5 bytes are no AES key: the cipher refuses to start
		ReflectionTestUtils.setField(converter, "secretKey", new SecretKeySpec(new byte[5], "AES"));

		assertThatIllegalStateException()
				.isThrownBy(() -> converter.convertToDatabaseColumn(SECRET))
				.withMessageNotContaining(SECRET)
				.withNoCause();
		assertThat(output.getAll())
				.contains("java.security.InvalidKeyException")
				.doesNotContain(SECRET);
	}

	@Test
	@DisplayName("a value stored under another key is refused, and neither the message nor the log holds it (#455)")
	void aValueOfAnotherKeyIsRefused(CapturedOutput output) {
		String stored = converter(OTHER_KEY).convertToDatabaseColumn(SECRET);

		assertRefused(converter(KEY), stored, output);
		assertThat(output.getAll()).contains("javax.crypto.AEADBadTagException");
	}

	@ParameterizedTest
	@ValueSource(strings = {SECRET, "not base64 !!", "c2hvcnQ=", "AAAAAAAAAAAAAAAA",
			"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
	@DisplayName("with a key, a value stored as plaintext, cut short or damaged is refused (#455)")
	void aValueThatIsNotCiphertextIsRefused(String stored, CapturedOutput output) {
		assertRefused(converter(KEY), stored, output);
	}

	@Test
	@DisplayName("a key that is set but unusable refuses the read too (#455)")
	void anUnusableKeyRefusesTheRead() {
		String stored = converter(KEY).convertToDatabaseColumn(SECRET);

		assertThatIllegalStateException()
				.isThrownBy(() -> converter("c2hvcnQ=").convertToEntityAttribute(stored))
				.withMessageContaining("ESPI_FIELD_ENCRYPTION_KEY")
				.withMessageNotContaining(stored);
	}

	private static void assertRefused(FieldEncryptionConverter converter, String stored, CapturedOutput output) {
		assertThatIllegalStateException()
				.isThrownBy(() -> converter.convertToEntityAttribute(stored))
				.withMessage("A stored field could not be decrypted with espi.field.encryption.key")
				.withNoCause();
		assertThat(output.getAll()).contains("A stored field could not be decrypted").doesNotContain(stored);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"   "})
	@DisplayName("with no key nothing is stored or read, in any application (#453)")
	void noKeyIsRefused(String key) {
		FieldEncryptionConverter converter = converter(key);

		assertThatIllegalStateException()
				.isThrownBy(() -> converter.convertToDatabaseColumn(SECRET))
				.withMessage("espi.field.encryption.key is required (set ESPI_FIELD_ENCRYPTION_KEY)");
		assertThatIllegalStateException()
				.isThrownBy(() -> converter.convertToEntityAttribute(SECRET))
				.withMessage("espi.field.encryption.key is required (set ESPI_FIELD_ENCRYPTION_KEY)");
	}

	@Test
	@DisplayName("a key read from a secret file with a trailing newline is the same key")
	void aKeyWithATrailingNewlineIsTheSameKey() {
		String stored = converter(KEY + "\n").convertToDatabaseColumn(SECRET);

		assertThat(converter(KEY).convertToEntityAttribute(stored)).isEqualTo(SECRET);
	}

	@Test
	@DisplayName("null and empty values pass through, with or without a key")
	void nullAndEmptyPassThrough() {
		assertNullAndEmptyPassThrough(converter(KEY));
		assertNullAndEmptyPassThrough(converter(""));
	}

	private static void assertNullAndEmptyPassThrough(FieldEncryptionConverter converter) {
		assertThat(converter.convertToDatabaseColumn(null)).isNull();
		assertThat(converter.convertToDatabaseColumn("")).isEmpty();
		assertThat(converter.convertToEntityAttribute(null)).isNull();
		assertThat(converter.convertToEntityAttribute("")).isEmpty();
	}
}
