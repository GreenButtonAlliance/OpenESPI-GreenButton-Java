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

package org.greenbuttonalliance.espi.common.service;

import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.ids.EspiIdProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * {@link RetailCustomerFactory} is the only way to create a RetailCustomer row (#368): a utility customer's id
 * comes from its billing party id; a DC admin's or Third Party user's from {@code "user:" + username}.
 */
@DisplayName("RetailCustomerFactory (#368)")
class RetailCustomerFactoryTest {

	private final RetailCustomerFactory factory = new RetailCustomerFactory(new CustodianIdGenerator(
			new EspiIdProperties("example.com", "0123456789abcdef0123456789abcdef")));

	@Test
	void customerDerivesTheIdFromTheBillingPartyId() {
		RetailCustomerEntity customer = factory.customer("1000123", "alice", "Alice", "Smith", "alice@example.com");

		assertThat(customer)
				.extracting(RetailCustomerEntity::getId, RetailCustomerEntity::getPartyId,
						RetailCustomerEntity::getUsername, RetailCustomerEntity::getRole)
				.containsExactly(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"), "1000123", "alice",
						RetailCustomerEntity.ROLE_USER);
	}

	@Test
	void theBillingPartyIdIsStoredTrimmed() {
		RetailCustomerEntity customer = factory.customer(" 1000123 ", "alice", "Alice", "Smith", null);

		assertThat(customer)
				.extracting(RetailCustomerEntity::getId, RetailCustomerEntity::getPartyId)
				.containsExactly(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"), "1000123");
	}

	@Test
	void aPastedBillingPartyIdIsStoredWithoutItsUnicodeSpace() {
		RetailCustomerEntity customer = factory.customer(" 1000123﻿", "alice", "Alice", "Smith", null);

		assertThat(customer)
				.extracting(RetailCustomerEntity::getId, RetailCustomerEntity::getPartyId)
				.containsExactly(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"), "1000123");
	}

	/** A customer's username is cleaned as an account's is, so a pasted "jsmith " can still log in (PR #378). */
	@Test
	void customerStoresTheNormalizedUsername() {
		RetailCustomerEntity customer = factory.customer("1000123", " jsmith ", "John", "Smith", null);

		assertThat(customer.getUsername()).isEqualTo("jsmith");
	}

	@Test
	void anAccountKeyIsStoredAsDerived() {
		RetailCustomerEntity admin = factory.account("dc-admin ", "DC", "Admin", null,
				RetailCustomerEntity.ROLE_CUSTODIAN);

		assertThat(admin)
				.extracting(RetailCustomerEntity::getId, RetailCustomerEntity::getUsername,
						RetailCustomerEntity::getPartyId)
				.containsExactly(UUID.fromString("0db52297-397e-5eb6-9220-9a04387203fe"), "dc-admin", "user:dc-admin");
	}

	@ParameterizedTest
	@ValueSource(strings = {"1000 123", "1000 123", "1000\u0000123"})
	void aBillingPartyIdWithSpaceOrAControlCharacterInsideIsRejected(String billingPartyId) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> factory.customer(billingPartyId, "alice", "Alice", "Smith", null))
				.withMessageContaining("partyId")
				.withMessageNotContaining("1000");
	}

	@Test
	void accountPrefixesTheUsername() {
		RetailCustomerEntity admin = factory.account("dc-admin", "DC", "Admin", null,
				RetailCustomerEntity.ROLE_CUSTODIAN);

		assertThat(admin)
				.extracting(RetailCustomerEntity::getId, RetailCustomerEntity::getPartyId,
						RetailCustomerEntity::getRole)
				.containsExactly(UUID.fromString("0db52297-397e-5eb6-9220-9a04387203fe"), "user:dc-admin",
						RetailCustomerEntity.ROLE_CUSTODIAN);
	}

	@Test
	void accountStoresTheTrimmedUsername() {
		RetailCustomerEntity admin = factory.account("  dc-admin ", "DC", "Admin", null,
				RetailCustomerEntity.ROLE_CUSTODIAN);

		assertThat(admin)
				.extracting(RetailCustomerEntity::getUsername, RetailCustomerEntity::getPartyId)
				.containsExactly("dc-admin", "user:dc-admin");
	}

	@ParameterizedTest
	@ValueSource(strings = {"user:1000123", " user:dc-admin", "USER:1000123", "User:dc-admin"})
	void aBillingPartyIdStartingWithUserIsRejected(String billingPartyId) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> factory.customer(billingPartyId, "alice", "Alice", "Smith", null))
				.withMessageContaining("partyId")
				.withMessageNotContaining(billingPartyId.trim());
	}

	@Test
	void toStringOmitsThePartyId() {
		RetailCustomerEntity customer = factory.customer("1000123", "alice", "Alice", "Smith", null);

		assertThat(customer.toString()).doesNotContain("1000123").contains("072c1666-9b7b-5594-9176-18a6782ceb96");
	}
}
