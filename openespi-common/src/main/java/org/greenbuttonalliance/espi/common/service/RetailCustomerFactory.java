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
import org.springframework.stereotype.Component;

/**
 * The only way to create a {@link RetailCustomerEntity} row (#368): it sets the immutable partyId and derives the
 * UUID v5 id from it with {@link CustodianIdGenerator}, so every row follows the one id rule.
 */
@Component
public class RetailCustomerFactory {

	/** Prefix of the partyId of an account that is not a utility customer: a DC admin or a Third Party user. */
	public static final String ACCOUNT_PARTY_ID_PREFIX = "user:";

	private final CustodianIdGenerator ids;

	public RetailCustomerFactory(CustodianIdGenerator ids) {
		this.ids = ids;
	}

	/**
	 * A utility customer, keyed by the party id in the utility's billing system (Oracle CC&amp;B Person ID,
	 * SAP IS-U Business Partner number). Role {@link RetailCustomerEntity#ROLE_USER}.
	 *
	 * @throws IllegalArgumentException if the billing party id is blank, longer than 64 characters, starts with
	 *                                  {@value #ACCOUNT_PARTY_ID_PREFIX}, or has a space or control character
	 *                                  inside it (see {@link CustodianIdGenerator#normalizePartyId})
	 */
	public RetailCustomerEntity customer(String billingPartyId, String username, String firstName, String lastName,
										 String email) {
		String partyId = CustodianIdGenerator.normalizePartyId(billingPartyId);
		if (partyId.regionMatches(true, 0, ACCOUNT_PARTY_ID_PREFIX, 0, ACCOUNT_PARTY_ID_PREFIX.length())) {
			throw new IllegalArgumentException(
					"a billing partyId cannot start with \"" + ACCOUNT_PARTY_ID_PREFIX + "\"");
		}
		// The username is cleaned as an account's is, so a pasted "jsmith " is stored as "jsmith" and can log in
		return create(partyId, CustodianIdGenerator.normalizePartyId(username), firstName, lastName, email,
				RetailCustomerEntity.ROLE_USER);
	}

	/**
	 * A DC admin login or a Third Party user, keyed by {@code "user:" + username} as at creation; a later username
	 * change keeps the key.
	 *
	 * @throws IllegalArgumentException if the username is blank or the key is longer than 64 characters
	 */
	public RetailCustomerEntity account(String username, String firstName, String lastName, String email,
										String role) {
		String name = CustodianIdGenerator.normalizePartyId(username);
		if (name.isEmpty()) {
			throw new IllegalArgumentException("username is required for an account partyId");
		}
		return create(ACCOUNT_PARTY_ID_PREFIX + name, name, firstName, lastName, email, role);
	}

	private RetailCustomerEntity create(String partyId, String username, String firstName, String lastName,
										String email, String role) {
		// partyId is already normalized, so the stored key is the one the id is derived from
		return new RetailCustomerEntity(ids.retailCustomerId(partyId), partyId, username, firstName,
				lastName, email, role);
	}
}
