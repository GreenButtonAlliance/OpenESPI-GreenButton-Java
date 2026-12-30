/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.grant;

import org.greenbuttonalliance.espi.handoff.HandoffTerm;
import org.greenbuttonalliance.espi.handoff.InvalidHandoffException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import java.time.Instant;
import java.time.Period;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("GrantTerm (#415)")
class GrantTermTest {

	private static final Instant CONSENT = Instant.parse("2027-01-31T10:00:00Z");

	@Test
	@DisplayName("a period ends in UTC calendar arithmetic: P1M from 2027-01-31 ends 2027-02-28")
	void lastingEndsByCalendar() {
		GrantTerm term = GrantTerm.of(new HandoffTerm.Lasting(Period.ofMonths(1)), CONSENT);

		assertThat(term)
				.satisfies(t -> assertThat(t.start()).isEqualTo(CONSENT))
				.satisfies(t -> assertThat(t.end()).contains(Instant.parse("2027-02-28T10:00:00Z")));
	}

	@Test
	@DisplayName("an until term lasts until that instant")
	void untilEndsThere() {
		Instant end = Instant.parse("2028-06-01T00:00:00Z");

		assertThat(GrantTerm.of(new HandoffTerm.Until(end), CONSENT))
				.satisfies(t -> assertThat(t.end()).contains(end))
				.satisfies(t -> assertThat(t.durationSeconds()).isEqualTo(end.getEpochSecond() - CONSENT.getEpochSecond()));
	}

	@Test
	@DisplayName("no end: duration 0, no end(), and cap leaves the expiry alone")
	void noEnd() {
		Instant expiry = Instant.parse("2027-02-01T00:00:00Z");

		assertThat(GrantTerm.of(new HandoffTerm.NoEnd(), CONSENT))
				.satisfies(t -> assertThat(t.durationSeconds()).isZero())
				.satisfies(t -> assertThat(t.end()).isEmpty())
				.satisfies(t -> assertThat(t.cap(expiry)).isEqualTo(expiry));
	}

	@Test
	@DisplayName("cap is the earlier of the expiry and the end")
	void capIsTheEarlier() {
		GrantTerm term = GrantTerm.of(new HandoffTerm.Lasting(Period.ofMonths(1)), CONSENT);
		Instant before = Instant.parse("2027-02-01T00:00:00Z");
		Instant after = Instant.parse("2028-01-01T00:00:00Z");

		assertThat(term)
				.satisfies(t -> assertThat(t.cap(before)).isEqualTo(before))
				.satisfies(t -> assertThat(t.cap(after)).isEqualTo(Instant.parse("2027-02-28T10:00:00Z")));
	}

	@ParameterizedTest
	@ValueSource(strings = {"P999999999Y", "P2147483647Y", "P8000Y"})
	@DisplayName("a period that overflows or ends after year 9999 is refused, never stored wrapped")
	void overflowingPeriodFailsClosed(String period) {
		assertThatThrownBy(() -> GrantTerm.of(new HandoffTerm.Lasting(Period.parse(period)), CONSENT))
				.isInstanceOf(InvalidHandoffException.class)
				.hasMessage(HandoffTerm.INVALID_MESSAGE);
	}

	@Test
	@DisplayName("an until that is huge, at the consent or before it is refused (never a 0 duration = no end)")
	void untilOutOfRangeFailsClosed() {
		assertThatThrownBy(() -> GrantTerm.of(new HandoffTerm.Until(Instant.ofEpochSecond(GrantTerm.MAX_END_EPOCH_SECOND + 1)), CONSENT))
				.isInstanceOf(InvalidHandoffException.class);
		assertThatThrownBy(() -> GrantTerm.of(new HandoffTerm.Until(CONSENT), CONSENT))
				.isInstanceOf(InvalidHandoffException.class);
		assertThatThrownBy(() -> GrantTerm.of(new HandoffTerm.Until(CONSENT.minusSeconds(1)), CONSENT))
				.isInstanceOf(InvalidHandoffException.class);
	}

	@Test
	@DisplayName("a term longer than espi.xsd's UInt32 duration (4294967295 s) is refused; exactly the maximum is kept")
	void durationBeyondUInt32FailsClosed() {
		assertThat(GrantTerm.of(new HandoffTerm.Until(CONSENT.plusSeconds(4_294_967_295L)), CONSENT))
				.extracting(GrantTerm::durationSeconds).isEqualTo(4_294_967_295L);
		assertThatThrownBy(() -> GrantTerm.of(new HandoffTerm.Until(CONSENT.plusSeconds(4_294_967_296L)), CONSENT))
				.isInstanceOf(InvalidHandoffException.class)
				.hasMessage(HandoffTerm.INVALID_MESSAGE);
		assertThatThrownBy(() -> GrantTerm.of(new HandoffTerm.Lasting(Period.ofYears(200)), CONSENT))
				.isInstanceOf(InvalidHandoffException.class)
				.hasMessage(HandoffTerm.INVALID_MESSAGE);
	}

	@Test
	@DisplayName("from: a stored duration beyond UInt32 is no term; exactly the maximum reads")
	void fromDurationBeyondUInt32IsNoTerm() {
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, "1800000000")
				.attribute(GrantTerm.ATTR_TERM_DURATION, "4294967296").build())).isEmpty();
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, "1800000000")
				.attribute(GrantTerm.ATTR_TERM_DURATION, "4294967295").build()))
				.contains(new GrantTerm(Instant.ofEpochSecond(1_800_000_000L), 4_294_967_295L));
	}

	@Test
	@DisplayName("from: an authorization without the attributes has no term, not a no-end term")
	void noTerm() {
		assertThat(GrantTerm.from(authorization().build())).isEmpty();
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, "1800000000").build()))
				.isEmpty();
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_DURATION, "0").build())).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "x", "-1", "1.5", "99999999999999999999"})
	@DisplayName("from: an unreadable attribute is no term")
	void unreadableIsNoTerm(String garbage) {
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, garbage)
				.attribute(GrantTerm.ATTR_TERM_DURATION, "0").build())).isEmpty();
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, "1800000000")
				.attribute(GrantTerm.ATTR_TERM_DURATION, garbage).build())).isEmpty();
	}

	@Test
	@DisplayName("from: String attributes (as stored) and Number attributes both read")
	void fromReadsBothForms() {
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, "1800000000")
				.attribute(GrantTerm.ATTR_TERM_DURATION, "0").build()))
				.contains(new GrantTerm(Instant.ofEpochSecond(1_800_000_000L), 0));
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, 1_800_000_000)
				.attribute(GrantTerm.ATTR_TERM_DURATION, 3600L).build()))
				.contains(new GrantTerm(Instant.ofEpochSecond(1_800_000_000L), 3600));
	}

	@Test
	@DisplayName("from: a term whose end would pass year 9999 or overflow, or a fractional Number, is no term (never throws)")
	void outOfRangeOrFractionalIsNoTerm() {
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, "253402300000")
				.attribute(GrantTerm.ATTR_TERM_DURATION, "1000").build())).isEmpty();
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, "1800000000")
				.attribute(GrantTerm.ATTR_TERM_DURATION, Long.toString(Long.MAX_VALUE)).build())).isEmpty();
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, Long.toString(Long.MAX_VALUE))
				.attribute(GrantTerm.ATTR_TERM_DURATION, "0").build())).isEmpty();
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, 1_800_000_000.5)
				.attribute(GrantTerm.ATTR_TERM_DURATION, 3600L).build())).isEmpty();
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, 1_800_000_000L)
				.attribute(GrantTerm.ATTR_TERM_DURATION, 3600.5f).build())).isEmpty();
		assertThat(GrantTerm.from(authorization().attribute(GrantTerm.ATTR_TERM_START, "253402300000")
				.attribute(GrantTerm.ATTR_TERM_DURATION, "799").build())).isPresent();
	}

	private static OAuth2Authorization.Builder authorization() {
		RegisteredClient client = RegisteredClient.withId("reg")
				.clientId("tp")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
				.redirectUri("https://tp.example/cb")
				.build();
		return OAuth2Authorization.withRegisteredClient(client).principalName("p")
				.authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE);
	}
}
