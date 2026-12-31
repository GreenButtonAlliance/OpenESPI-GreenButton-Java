/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.common.scope;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class RegistrationAccessTokenScopeTest {

	@Test
	void theValueIsTheScopeOnTheWire() {
		assertThat(RegistrationAccessTokenScope.VALUE).isEqualTo("FB=36_40");
	}

	@ParameterizedTest
	@ValueSource(strings = {"FB=36_40", "fb=36_40", "Fb=36_40"})
	void theKeyMatchesIgnoringCase(String scope) {
		assertThat(RegistrationAccessTokenScope.matches(scope)).isTrue();
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"FB=40_36", "FB=36", "FB=40", "FB=36_40_41", "FB=34_35", "FB=36_40;BR=1", " FB=36_40",
			"FB=36_40 ", "FB=36_40 FB=34_35", "FB=", "36_40", "   "})
	void anythingElseIsNotTheRegistrationAccessTokenScope(String scope) {
		assertThat(RegistrationAccessTokenScope.matches(scope)).isFalse();
	}
}
