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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ClientAccessTokenScopeTest {

	@ParameterizedTest
	@ValueSource(strings = {"FB=34_35", "fb=34_35"})
	void energyBulkIsParsed(String scope) {
		assertThat(ClientAccessTokenScope.of(scope)).contains(ClientAccessTokenScope.ENERGY_BULK);
	}

	@ParameterizedTest
	@ValueSource(strings = {"FB=66_67", "Fb=66_67"})
	void retailCustomerBulkIsParsed(String scope) {
		assertThat(ClientAccessTokenScope.of(scope)).contains(ClientAccessTokenScope.RETAIL_CUSTOMER_BULK);
	}

	@ParameterizedTest
	@ValueSource(strings = {"FB=34_35_66_67", "fb=34_35_66_67"})
	void bothBulkScopesAreParsed(String scope) {
		assertThat(ClientAccessTokenScope.of(scope)).contains(ClientAccessTokenScope.ENERGY_AND_RETAIL_CUSTOMER_BULK);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"FB=35_34", "FB=34_35_67", "FB=66", "FB=34_35;BR=1", " FB=34_35", "FB=34_35 ", "FB=",
			"   ", "IntervalDuration=900"})
	void anythingElseIsNotAClientAccessTokenScope(String scope) {
		assertThat(ClientAccessTokenScope.of(scope)).isEmpty();
	}

	@Test
	void eachConstantSaysWhichBulkDataItCovers() {
		assertThat(ClientAccessTokenScope.values())
				.extracting(ClientAccessTokenScope::value, ClientAccessTokenScope::energyBulk,
						ClientAccessTokenScope::retailCustomerBulk)
				.containsExactly(
						org.assertj.core.groups.Tuple.tuple("FB=34_35", true, false),
						org.assertj.core.groups.Tuple.tuple("FB=66_67", false, true),
						org.assertj.core.groups.Tuple.tuple("FB=34_35_66_67", true, true));
	}
}
