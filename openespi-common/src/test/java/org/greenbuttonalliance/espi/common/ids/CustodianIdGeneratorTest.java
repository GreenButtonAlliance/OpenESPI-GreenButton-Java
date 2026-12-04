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
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * The RetailCustomer UUID v5 derivation (#368): the GBA persistent-UUID procedure, a custodian
 * namespace from the DC's domain, and the name {@code "RetailCustomer:" + secret + ":" + partyId}.
 */
@DisplayName("RetailCustomer UUID v5 from the custodian namespace (#368)")
class CustodianIdGeneratorTest {

	private static final String SECRET = "0123456789abcdef0123456789abcdef";

	private final CustodianIdGenerator generator =
			new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET));

	@Test
	void theKnownAnswerVectorsPinTheAlgorithm() {
		assertThat(generator.custodianNamespace())
				.isEqualTo(UUID.fromString("cfbff0d1-9375-5685-968c-48ce8b15ae17"));
		assertThat(generator.retailCustomerId("1000123"))
				.isEqualTo(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"));
		assertThat(generator.retailCustomerId("user:dc-admin"))
				.isEqualTo(UUID.fromString("0db52297-397e-5eb6-9220-9a04387203fe"));
	}

	@Test
	void sameInputsGiveTheSameId() {
		CustodianIdGenerator another = new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET));

		assertThat(another.retailCustomerId("1000123")).isEqualTo(generator.retailCustomerId("1000123"));
	}

	@Test
	void aDifferentDomainSecretOrPartyIdGivesADifferentId() {
		UUID id = generator.retailCustomerId("1000123");

		assertThat(new CustodianIdGenerator(new EspiIdProperties("example.org", SECRET)).retailCustomerId("1000123"))
				.isNotEqualTo(id);
		assertThat(new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET + "x"))
				.retailCustomerId("1000123"))
				.isNotEqualTo(id);
		assertThat(generator.retailCustomerId("1000124")).isNotEqualTo(id);
	}

	@Test
	void theIdIsVersion5IetfVariant() {
		UUID id = generator.retailCustomerId("1000123");

		assertThat(id).extracting(UUID::version, UUID::variant).containsExactly(5, 2);
	}

	@Test
	void aSecretWithSurroundingWhitespaceGivesTheSameIds() {
		CustodianIdGenerator padded = new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET + "\n"));

		assertThat(padded.retailCustomerId("1000123"))
				.isEqualTo(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"));
	}

	@Test
	void theDomainIsCaseInsensitiveAndIgnoresATrailingDot() {
		CustodianIdGenerator mixedCase = new CustodianIdGenerator(new EspiIdProperties(" Example.COM. ", SECRET));

		assertThat(mixedCase.custodianNamespace())
				.isEqualTo(UUID.fromString("cfbff0d1-9375-5685-968c-48ce8b15ae17"));
	}

	@Test
	void partyIdIsTrimmed() {
		assertThat(generator.retailCustomerId(" 1000123 ")).isEqualTo(generator.retailCustomerId("1000123"));
	}

	/** A pasted id often carries a non-breaking or other Unicode space, a tab or a byte-order mark (M5). */
	@ParameterizedTest
	@ValueSource(strings = {" 1000123 ", " 1000123", "1000123 ", "﻿1000123", "\t1000123\r\n",
			"​1000123　"})
	void unicodeSpaceAroundThePartyIdIsStripped(String partyId) {
		assertThat(generator.retailCustomerId(partyId))
				.isEqualTo(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"));
	}

	@ParameterizedTest
	@ValueSource(strings = {"1000 123", "1000 123", "1000\t123", "1000\u0000123", "1000​123",
			"1000﻿123", "1000\u007F123"})
	void aPartyIdWithSpaceOrAControlCharacterInsideIsRejected(String partyId) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> generator.retailCustomerId(partyId))
				.withMessageContaining("partyId")
				.withMessageNotContaining("1000")
				.withMessageNotContaining("123");
	}

	@Test
	void normalizePartyIdStripsUnicodeSpaceOnly() {
		assertThat(new String[] {CustodianIdGenerator.normalizePartyId("  1000123﻿"),
				CustodianIdGenerator.normalizePartyId("1000 123"), CustodianIdGenerator.normalizePartyId(null)})
				.containsExactly("1000123", "1000 123", "");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"  ", " ​", "12345678901234567890123456789012345678901234567890123456789012345"})
	void aBlankOrOverlongPartyIdIsRejected(String partyId) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> generator.retailCustomerId(partyId))
				.withMessageContaining("partyId")
				.withMessageNotContaining("1234567890");
	}
}
