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

import org.greenbuttonalliance.espi.common.service.EspiIdGeneratorService;

import java.util.UUID;

/**
 * UUID v5 ids per the GBA <a href="https://www.greenbuttonalliance.org/generating-persistent-uuids">persistent
 * UUID procedure</a> (#368): a custodian namespace, the v5 UUID of the custodian's domain in the RFC 4122 DNS
 * namespace, and each id built in it from a stable key. The ids are permanent, repeatable and unique.
 * <p>
 * A RetailCustomer's id is {@code v5(custodianNamespace, "RetailCustomer:" + nameSecret + ":" + partyId)}.
 * The secret keeps a short party id from being found by hashing every candidate.
 */
public class CustodianIdGenerator {

	/** RFC 4122 name space for fully qualified domain names. */
	static final UUID DNS_NAMESPACE = UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8");

	/** Longest party id accepted, the {@code retail_customers.party_id} column length. */
	public static final int MAX_PARTY_ID_LENGTH = 64;

	private final UUID custodianNamespace;
	private final String nameSecret;

	public CustodianIdGenerator(EspiIdProperties properties) {
		// EspiIdProperties has already normalized both (trimmed; domain lowercased, no trailing dot)
		this.custodianNamespace = EspiIdGeneratorService.uuid5(DNS_NAMESPACE, properties.custodianDomain());
		this.nameSecret = properties.nameSecret();
	}

	/** The custodian namespace every id of this custodian is built in. */
	public UUID custodianNamespace() {
		return custodianNamespace;
	}

	/**
	 * A party id as it is keyed: without the invisible characters a paste can bring at either end (any Unicode
	 * space, including the non-breaking ones, a control character or a format character such as a byte-order mark
	 * or zero-width space). {@code null} becomes {@code ""}. Nothing inside the id is changed (#368).
	 */
	public static String normalizePartyId(String partyId) {
		if (partyId == null) {
			return "";
		}
		int start = 0;
		int end = partyId.length();
		while (start < end && isInvisible(partyId.charAt(start))) {
			start++;
		}
		while (end > start && isInvisible(partyId.charAt(end - 1))) {
			end--;
		}
		return partyId.substring(start, end);
	}

	private static boolean isInvisible(char c) {
		return Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c)
				|| Character.getType(c) == Character.FORMAT;
	}

	/**
	 * The RetailCustomer id for a party id. The party id is normalized with {@link #normalizePartyId}; it is never
	 * logged or put in a message.
	 *
	 * @throws IllegalArgumentException if the party id is blank, longer than {@value #MAX_PARTY_ID_LENGTH}
	 *                                  characters, or has a space, control or format character inside it
	 */
	public UUID retailCustomerId(String partyId) {
		String key = normalizePartyId(partyId);
		if (key.isEmpty()) {
			throw new IllegalArgumentException("partyId is required");
		}
		if (key.length() > MAX_PARTY_ID_LENGTH) {
			throw new IllegalArgumentException("partyId is longer than " + MAX_PARTY_ID_LENGTH + " characters");
		}
		if (key.chars().anyMatch(c -> isInvisible((char) c))) {
			throw new IllegalArgumentException("partyId must not contain a space or a control character");
		}
		return EspiIdGeneratorService.uuid5(custodianNamespace, "RetailCustomer:" + nameSecret + ":" + key);
	}
}
