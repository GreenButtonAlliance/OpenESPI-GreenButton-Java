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

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;

import static org.assertj.core.api.Assertions.assertThat;

class GrantedFunctionBlocksTest {

	@Test
	void onlyFunctionBlockAuthoritiesCount() {
		TestingAuthenticationToken token = new TestingAuthenticationToken("tp", null,
				"FB_4", "FB_29", "SCOPE_DataCustodian_Admin_Access", "FB_x", "FB_", "ROLE_USER");

		assertThat(GrantedFunctionBlocks.of(token)).containsExactlyInAnyOrder(4, 29);
	}

	@Test
	void noAuthenticationGrantsNothing() {
		assertThat(GrantedFunctionBlocks.of(null)).isEmpty();
	}
}
