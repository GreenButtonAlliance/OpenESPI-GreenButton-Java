/*
 * Copyright 2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.authserver.grant;

import org.greenbuttonalliance.espi.handoff.HandoffTerm;
import org.greenbuttonalliance.espi.handoff.InvalidHandoffException;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * The term of a customer's grant (#415), as the AS keeps it on the {@code OAuth2Authorization}: when it
 * started and how many seconds it lasts. Only the AS turns the customer's chosen term into an end, in UTC.
 *
 * <p><b>Duration {@code 0} means "no end"</b> (espi.xsd {@code authorizedPeriod} duration 0: infinite).
 * That is a term the customer chose. An authorization without these attributes has <b>no term</b> at all,
 * which callers treat as failing closed. The two are never the same: {@link #from} is empty for "no term".</p>
 *
 * @param start           when the term began (whole epoch seconds)
 * @param durationSeconds how long it lasts, seconds; {@code 0} = no end; never negative
 */
public record GrantTerm(Instant start, long durationSeconds) {

	/** Epoch seconds the term began, kept as a decimal String attribute (see {@link #from}). */
	public static final String ATTR_TERM_START = "espi.term_start";
	/** Seconds the term lasts, {@code 0} = no end, kept as a decimal String attribute. */
	public static final String ATTR_TERM_DURATION = "espi.term_duration";

	/** The last second of year 9999: no term ends later, so every conversion of an end stays in range. */
	static final long MAX_END_EPOCH_SECOND = 253_402_300_799L;

	/** espi.xsd types {@code DateTimeInterval.duration} as UInt32: no term lasts longer (about 136 years). */
	static final long MAX_DURATION_SECONDS = 4_294_967_295L;

	public GrantTerm {
		if (start == null || durationSeconds < 0) {
			throw new IllegalArgumentException("not a grant term");
		}
		start = Instant.ofEpochSecond(start.getEpochSecond());
	}

	/**
	 * The term for the customer's choice, made at {@code consentTime}. Fails closed: a term that overflows,
	 * ends after year 9999, lasts longer than {@value #MAX_DURATION_SECONDS} seconds (espi.xsd UInt32), or ends at
	 * or before the consent (a zero or negative duration would read as "no
	 * end" or wrap) is refused, never stored.
	 *
	 * @throws InvalidHandoffException with a fixed message, which the continue controller answers with its
	 *                                 fixed 400
	 */
	public static GrantTerm of(HandoffTerm term, Instant consentTime) {
		if (term == null || consentTime == null) {
			throw invalid();
		}
		Instant start = Instant.ofEpochSecond(consentTime.getEpochSecond());
		try {
			long duration = switch (term) {
				case HandoffTerm.NoEnd noEnd -> 0L;
				case HandoffTerm.Until until -> Math.subtractExact(until.end().getEpochSecond(),
						start.getEpochSecond());
				case HandoffTerm.Lasting lasting -> {
					Instant end = start.atZone(ZoneOffset.UTC).plus(lasting.period()).toInstant();
					yield Math.subtractExact(end.getEpochSecond(), start.getEpochSecond());
				}
			};
			boolean noEnd = term instanceof HandoffTerm.NoEnd;
			if (!noEnd && (duration <= 0 || duration > MAX_DURATION_SECONDS
					|| Math.addExact(start.getEpochSecond(), duration) > MAX_END_EPOCH_SECOND)) {
				throw invalid();
			}
			return new GrantTerm(start, duration);
		}
		catch (ArithmeticException | java.time.DateTimeException e) {
			throw invalid();
		}
	}

	/** The end of the term, or empty for a term with no end. */
	public Optional<Instant> end() {
		return durationSeconds == 0 ? Optional.empty() : Optional.of(start.plusSeconds(durationSeconds));
	}

	/** The earlier of {@code expiry} and the end of the term; {@code expiry} itself when the term has no end. */
	public Instant cap(Instant expiry) {
		return end().filter(expiry::isAfter).orElse(expiry);
	}

	/**
	 * The authorization's term, or empty when it has none ("no term": either attribute missing or unreadable).
	 * The attributes are stored as decimal Strings: the JDBC authorization service reads JSON numbers back as
	 * whatever Jackson picks (an Integer for a small one), so a String is the one form that round-trips. A
	 * {@link Number} is accepted too.
	 */
	public static Optional<GrantTerm> from(OAuth2Authorization authorization) {
		if (authorization == null) {
			return Optional.empty();
		}
		Long start = readLong(authorization.getAttribute(ATTR_TERM_START));
		Long duration = readLong(authorization.getAttribute(ATTR_TERM_DURATION));
		if (start == null || duration == null || start < 0 || duration < 0
				|| start > MAX_END_EPOCH_SECOND || duration > MAX_DURATION_SECONDS
				|| (duration > 0 && start + duration > MAX_END_EPOCH_SECOND)) {
			return Optional.empty();
		}
		try {
			return Optional.of(new GrantTerm(Instant.ofEpochSecond(start), duration));
		}
		catch (RuntimeException e) {
			return Optional.empty();
		}
	}

	private static Long readLong(Object value) {
		if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
			return ((Number) value).longValue();
		}
		if (value instanceof Number) {
			return null; // fractional, or a type we do not know: never truncated
		}
		if (value instanceof String text && !text.isEmpty() && text.chars().allMatch(c -> c >= '0' && c <= '9')) {
			try {
				return Long.parseLong(text);
			}
			catch (NumberFormatException e) {
				return null;
			}
		}
		return null;
	}

	private static InvalidHandoffException invalid() {
		return new InvalidHandoffException(HandoffTerm.INVALID_MESSAGE);
	}
}
