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

package org.greenbuttonalliance.espi.common.scope;

import java.util.Optional;

/**
 * The scopes a Third Party's client access token ({@code client_credentials}) may carry to receive Bulk URIs (#202):
 * the energy Bulk (FB_34, FB_35), the Retail Customer Bulk (FB_66, FB_67), or both. The Data Custodian reads them here. The Authorization Server
 * does not depend on openespi-common: it holds its own copy of the three scope strings in
 * {@code EspiGrantScopePolicy.CLIENT_ACCESS_TOKEN_SCOPES}, and the two must be kept in step. The shared
 * {@code contracts/backchannel-client-authorization-*.json} fixtures pin the scope string on the wire.
 */
public enum ClientAccessTokenScope {
	ENERGY_BULK("FB=34_35"),
	RETAIL_CUSTOMER_BULK("FB=66_67"),
	ENERGY_AND_RETAIL_CUSTOMER_BULK("FB=34_35_66_67");

	private static final String KEY = "FB=";

	private final String value;

	ClientAccessTokenScope(String value) {
		this.value = value;
	}

	/** The scope string as a client requests it and a token carries it. */
	public String value() {
		return value;
	}

	/** True when the scope covers the energy Bulk (FB_34, FB_35). */
	public boolean energyBulk() {
		return this == ENERGY_BULK || this == ENERGY_AND_RETAIL_CUSTOMER_BULK;
	}

	/** True when the scope covers the Retail Customer Bulk (FB_66, FB_67). */
	public boolean retailCustomerBulk() {
		return this == RETAIL_CUSTOMER_BULK || this == ENERGY_AND_RETAIL_CUSTOMER_BULK;
	}

	/**
	 * The constant for a scope string: the {@code FB=} key matches ignoring case (as {@link EspiScope} parses it), the
	 * rest must equal one of the three values exactly. Anything else, including null, blank text or surrounding
	 * spaces, is empty.
	 */
	public static Optional<ClientAccessTokenScope> of(String scope) {
		if (scope == null || !scope.regionMatches(true, 0, KEY, 0, KEY.length())) {
			return Optional.empty();
		}
		String rest = scope.substring(KEY.length());
		for (ClientAccessTokenScope candidate : values()) {
			if (candidate.value.substring(KEY.length()).equals(rest)) {
				return Optional.of(candidate);
			}
		}
		return Optional.empty();
	}
}
