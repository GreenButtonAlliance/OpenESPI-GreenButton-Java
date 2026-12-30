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

import java.time.Instant;
import java.time.Period;

/**
 * The term the customer chose on the DC consent screen, as carried by the return handoff
 * ({@code term}). Plain JDK types only: this module carries no ESPI domain type, and only the
 * Authorization Server turns a term into an end instant.
 *
 * <p>Wire grammar: an ISO-8601 period ({@code P1M}, {@code P3M}, {@code P1Y}, {@code P2Y}, any
 * positive {@link Period}) | {@code until:<epoch seconds>} | {@code no-end}. "No end" is a chosen
 * term; a missing term is not, and is refused on {@code consent=allow}.</p>
 */
public sealed interface HandoffTerm permits HandoffTerm.Lasting, HandoffTerm.Until, HandoffTerm.NoEnd {

	/** The single refusal message: it never says which check failed. */
	String INVALID_MESSAGE = "term is not valid";

	String UNTIL_PREFIX = "until:";
	String NO_END = "no-end";

	/** The wire form of this term. */
	String wire();

	/** A term running for a positive period from the grant. */
	record Lasting(Period period) implements HandoffTerm {
		public Lasting {
			if (period == null || period.isZero() || period.isNegative()) {
				throw new InvalidHandoffException(INVALID_MESSAGE);
			}
		}

		@Override
		public String wire() {
			return period.toString();
		}
	}

	/** A term ending at a chosen instant (whole epoch seconds). */
	record Until(Instant end) implements HandoffTerm {
		public Until {
			if (end == null || end.getEpochSecond() < 0) {
				throw new InvalidHandoffException(INVALID_MESSAGE);
			}
			end = Instant.ofEpochSecond(end.getEpochSecond());
		}

		@Override
		public String wire() {
			return UNTIL_PREFIX + end.getEpochSecond();
		}
	}

	/** The customer chose a grant with no end. */
	record NoEnd() implements HandoffTerm {
		@Override
		public String wire() {
			return NO_END;
		}
	}

	/**
	 * Parse a wire term.
	 *
	 * @throws InvalidHandoffException for anything outside the grammar, with a fixed message
	 */
	static HandoffTerm parse(String wire) {
		if (wire == null) {
			throw new InvalidHandoffException(INVALID_MESSAGE);
		}
		try {
			if (NO_END.equals(wire)) {
				return new NoEnd();
			}
			if (wire.startsWith(UNTIL_PREFIX)) {
				String seconds = wire.substring(UNTIL_PREFIX.length());
				if (seconds.isEmpty() || !seconds.chars().allMatch(c -> c >= '0' && c <= '9')) {
					throw new InvalidHandoffException(INVALID_MESSAGE);
				}
				return new Until(Instant.ofEpochSecond(Long.parseLong(seconds)));
			}
			return new Lasting(Period.parse(wire));
		}
		catch (InvalidHandoffException e) {
			throw e;
		}
		catch (RuntimeException e) {
			throw new InvalidHandoffException(INVALID_MESSAGE);
		}
	}
}
