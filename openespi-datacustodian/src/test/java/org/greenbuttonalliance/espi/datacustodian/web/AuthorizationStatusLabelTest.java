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

package org.greenbuttonalliance.espi.datacustodian.web;

import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Portal status labels apply the live-grant rule to customer grants (#415)")
class AuthorizationStatusLabelTest {

	private static final Instant NOW = Instant.parse("2027-03-01T12:00:00Z");
	private static final long YEAR = 31_536_000L;

	private static AuthorizationEntity customerGrant(DateTimeInterval term, Instant expiresAt, String status) {
		AuthorizationEntity grant = new AuthorizationEntity();
		grant.setRetailCustomer(new RetailCustomerEntity());
		grant.setAuthorizedPeriod(term);
		grant.setExpiresIn(expiresAt == null ? null : expiresAt.toEpochMilli());
		grant.setStatus(status);
		return grant;
	}

	@Test
	void aLiveCustomerGrantIsActive() {
		AuthorizationEntity grant = customerGrant(new DateTimeInterval(YEAR, NOW.getEpochSecond() - 60),
				NOW.plusSeconds(3_600), AuthorizationEntity.STATUS_ACTIVE);
		assertThat(AuthorizationStatusLabel.of(grant, NOW)).isEqualTo("ACTIVE");
	}

	@Test
	void anActiveCustomerGrantWhoseTermEndedIsExpiredThoughItsTokenIsNot() {
		AuthorizationEntity grant = customerGrant(new DateTimeInterval(YEAR, NOW.getEpochSecond() - 2 * YEAR),
				NOW.plusSeconds(3_600), AuthorizationEntity.STATUS_ACTIVE);
		assertThat(AuthorizationStatusLabel.of(grant, NOW)).isEqualTo("EXPIRED");
	}

	@Test
	void anActiveCustomerGrantWithNoTermIsExpired() {
		AuthorizationEntity grant = customerGrant(null, NOW.plusSeconds(3_600), AuthorizationEntity.STATUS_ACTIVE);
		assertThat(AuthorizationStatusLabel.of(grant, NOW)).isEqualTo("EXPIRED");
	}

	@Test
	void anActiveCustomerGrantWithNoStoredExpiryInsideItsTermIsActive() {
		AuthorizationEntity grant = customerGrant(new DateTimeInterval(YEAR, NOW.getEpochSecond() - 60), null,
				AuthorizationEntity.STATUS_ACTIVE);
		assertThat(AuthorizationStatusLabel.of(grant, NOW)).isEqualTo("ACTIVE");
	}

	@Test
	void anActiveCustomerGrantBetweenRefreshesIsActiveAndNotTerminal() {
		// owner ruling A′ (2026-12-29): its access token lapsed, its refresh token still live for the term
		AuthorizationEntity grant = customerGrant(new DateTimeInterval(YEAR, NOW.getEpochSecond() - 7_200),
				NOW.minusSeconds(60), AuthorizationEntity.STATUS_ACTIVE);
		assertThat(grant)
				.returns("ACTIVE", g -> AuthorizationStatusLabel.of(g, NOW))
				.returns(false, g -> AuthorizationStatusLabel.terminal(g, NOW));
	}

	@Test
	void anActiveCustomerGrantOutsideItsTermIsExpiredAndTerminal() {
		AuthorizationEntity grant = customerGrant(new DateTimeInterval(YEAR, NOW.getEpochSecond() - 2 * YEAR),
				NOW.minusSeconds(60), AuthorizationEntity.STATUS_ACTIVE);
		assertThat(grant)
				.returns("EXPIRED", g -> AuthorizationStatusLabel.of(g, NOW))
				.returns(true, g -> AuthorizationStatusLabel.terminal(g, NOW));
	}

	@Test
	void aNoEndCustomerGrantWithALiveTokenIsActive() {
		AuthorizationEntity grant = customerGrant(new DateTimeInterval(0L, NOW.getEpochSecond() - 10 * YEAR),
				NOW.plusSeconds(3_600), AuthorizationEntity.STATUS_ACTIVE);
		assertThat(AuthorizationStatusLabel.of(grant, NOW)).isEqualTo("ACTIVE");
	}

	@Test
	void aRevokedGrantIsRevoked() {
		AuthorizationEntity grant = customerGrant(new DateTimeInterval(YEAR, NOW.getEpochSecond() - 60),
				NOW.plusSeconds(3_600), AuthorizationEntity.STATUS_REVOKED);
		assertThat(AuthorizationStatusLabel.of(grant, NOW)).isEqualTo("REVOKED");
	}

	@Test
	void aClientAuthorizationHasNoTermAndKeepsItsExpiryRule() {
		AuthorizationEntity client = new AuthorizationEntity();
		client.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		client.setExpiresIn(NOW.plusSeconds(3_600).toEpochMilli());
		AuthorizationEntity expired = new AuthorizationEntity();
		expired.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		expired.setExpiresIn(NOW.minusSeconds(3_600).toEpochMilli());

		assertThat(AuthorizationStatusLabel.of(client, NOW)).isEqualTo("ACTIVE");
		assertThat(AuthorizationStatusLabel.of(expired, NOW)).isEqualTo("EXPIRED");
	}

	@Test
	void anActiveClientAuthorizationWithNoExpiryIsActive() {
		AuthorizationEntity client = new AuthorizationEntity();
		client.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		client.setExpiresIn(null);

		assertThat(AuthorizationStatusLabel.of(client, NOW)).isEqualTo("ACTIVE");
	}

	@Test
	void aPendingCustomerGrantIsLabelledByItsTermNeverByItsStoredExpiry() {
		// #415: a PENDING grant awaits activation (token-issued, or its first refresh) and can still go live, so a
		// lapsed first access token never makes it EXPIRED; only its term does. No term fails closed, as for ACTIVE.
		AuthorizationEntity pending = customerGrant(new DateTimeInterval(YEAR, NOW.getEpochSecond() - 60),
				NOW.plusSeconds(3_600), AuthorizationEntity.STATUS_PENDING);
		AuthorizationEntity pendingLapsed = customerGrant(new DateTimeInterval(YEAR, NOW.getEpochSecond() - 60),
				NOW.minusSeconds(3_600), AuthorizationEntity.STATUS_PENDING);
		AuthorizationEntity pendingTermEnded = customerGrant(new DateTimeInterval(YEAR, NOW.getEpochSecond() - 2 * YEAR),
				NOW.plusSeconds(3_600), AuthorizationEntity.STATUS_PENDING);
		AuthorizationEntity pendingNoTerm = customerGrant(null, null, AuthorizationEntity.STATUS_PENDING);

		assertThat(AuthorizationStatusLabel.of(pending, NOW)).isEqualTo("PENDING");
		assertThat(AuthorizationStatusLabel.of(pendingLapsed, NOW)).isEqualTo("PENDING");
		assertThat(AuthorizationStatusLabel.of(pendingTermEnded, NOW)).isEqualTo("EXPIRED");
		assertThat(AuthorizationStatusLabel.of(pendingNoTerm, NOW)).isEqualTo("EXPIRED");
	}
}
