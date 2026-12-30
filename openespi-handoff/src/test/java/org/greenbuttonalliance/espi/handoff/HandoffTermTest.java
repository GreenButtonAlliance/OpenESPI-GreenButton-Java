/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.handoff;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.time.Period;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Unit tests for {@link HandoffTerm}: the three wire forms and the refusals. */
class HandoffTermTest {

	@ParameterizedTest
	@ValueSource(strings = {"P1M", "P3M", "P1Y", "P2Y"})
	void lasting_roundTrips(String wire) {
		HandoffTerm term = HandoffTerm.parse(wire);

		assertThat(term).isInstanceOfSatisfying(HandoffTerm.Lasting.class,
						lasting -> assertThat(lasting.period()).isEqualTo(Period.parse(wire)))
				.extracting(HandoffTerm::wire).isEqualTo(wire);
	}

	@Test
	void until_roundTrips() {
		HandoffTerm term = HandoffTerm.parse("until:1893456000");

		assertThat(term).isEqualTo(new HandoffTerm.Until(Instant.ofEpochSecond(1893456000L)))
				.extracting(HandoffTerm::wire).isEqualTo("until:1893456000");
	}

	@Test
	void noEnd_roundTrips() {
		HandoffTerm term = HandoffTerm.parse("no-end");

		assertThat(term).isEqualTo(new HandoffTerm.NoEnd())
				.extracting(HandoffTerm::wire).isEqualTo("no-end");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {" ", "P0D", "P0M", "P-1M", "P1M-1D", "until:abc", "until:-5", "until:", "forever",
			"no-end ", "NO-END", "until:1.5", "P1"})
	void invalidWire_isRefused(String wire) {
		assertThatThrownBy(() -> HandoffTerm.parse(wire))
				.isInstanceOf(InvalidHandoffException.class)
				.hasMessage("term is not valid");
	}

	@Test
	void lasting_mustBePositive() {
		assertThatThrownBy(() -> new HandoffTerm.Lasting(Period.ZERO))
				.isInstanceOf(InvalidHandoffException.class);
		assertThatThrownBy(() -> new HandoffTerm.Lasting(Period.ofMonths(-1)))
				.isInstanceOf(InvalidHandoffException.class);
	}
}
