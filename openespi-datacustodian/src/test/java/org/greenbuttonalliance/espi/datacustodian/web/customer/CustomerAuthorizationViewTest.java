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

package org.greenbuttonalliance.espi.datacustodian.web.customer;

import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.datacustodian.web.customer.CustomerAuthorizationController.AuthorizationView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The customer's page (#415): the label follows the live-grant rule, but the revoke button ({@code terminal} false)
 * follows the stored state and the term, so a grant between refreshes stays revocable.
 */
@DisplayName("Customer portal label and revoke button (#415)")
class CustomerAuthorizationViewTest {

	private static final Instant NOW = Instant.parse("2027-03-01T12:00:00Z");
	private static final long YEAR = 31_536_000L;

	private static AuthorizationEntity customerGrant(DateTimeInterval term, Instant expiresAt, String status) {
		AuthorizationEntity grant = new AuthorizationEntity();
		grant.setRetailCustomer(new RetailCustomerEntity());
		grant.setAuthorizedPeriod(term);
		grant.setExpiresIn(expiresAt.toEpochMilli());
		grant.setStatus(status);
		return grant;
	}

	private static DateTimeInterval current() {
		return new DateTimeInterval(YEAR, NOW.getEpochSecond() - 60);
	}

	@Test
	void aLiveGrantIsActiveAndRevocable() {
		AuthorizationView view = CustomerAuthorizationController.toView(
				customerGrant(current(), NOW.plusSeconds(3_600), AuthorizationEntity.STATUS_ACTIVE), NOW);
		assertThat(view).returns("ACTIVE", AuthorizationView::status).returns(false, AuthorizationView::terminal);
	}

	@Test
	void aGrantBetweenRefreshesIsActiveAndRevocable() {
		// owner ruling A′ (2026-12-29): its access token lapsed, but its refresh token lives for the term
		AuthorizationView view = CustomerAuthorizationController.toView(
				customerGrant(current(), NOW.minusSeconds(60), AuthorizationEntity.STATUS_ACTIVE), NOW);
		assertThat(view).returns("ACTIVE", AuthorizationView::status).returns(false, AuthorizationView::terminal);
	}

	@Test
	void aGrantWhoseTermEndedIsExpiredAndTerminal() {
		AuthorizationView view = CustomerAuthorizationController.toView(customerGrant(
				new DateTimeInterval(YEAR, NOW.getEpochSecond() - 2 * YEAR), NOW.plusSeconds(3_600),
				AuthorizationEntity.STATUS_ACTIVE), NOW);
		assertThat(view).returns("EXPIRED", AuthorizationView::status).returns(true, AuthorizationView::terminal);
	}

	@Test
	void aPendingGrantWhoseFirstTokenLapsedIsPendingAndRevocable() {
		// #415: awaiting activation (the AS's token-issued failed; its first refresh will activate it). The stored
		// expiry never makes it EXPIRED: it can still go live, so the customer must see it and be able to revoke it
		AuthorizationView view = CustomerAuthorizationController.toView(
				customerGrant(current(), NOW.minusSeconds(60), AuthorizationEntity.STATUS_PENDING), NOW);
		assertThat(view).returns("PENDING", AuthorizationView::status).returns(false, AuthorizationView::terminal);
	}

	@Test
	void aPendingGrantWhoseTermEndedIsExpiredAndTerminal() {
		AuthorizationView view = CustomerAuthorizationController.toView(customerGrant(
				new DateTimeInterval(YEAR, NOW.getEpochSecond() - 2 * YEAR), NOW.plusSeconds(3_600),
				AuthorizationEntity.STATUS_PENDING), NOW);
		assertThat(view).returns("EXPIRED", AuthorizationView::status).returns(true, AuthorizationView::terminal);
	}

	@Test
	void aRevokedGrantIsRevokedAndTerminal() {
		AuthorizationView view = CustomerAuthorizationController.toView(
				customerGrant(current(), NOW.plusSeconds(3_600), AuthorizationEntity.STATUS_REVOKED), NOW);
		assertThat(view).returns("REVOKED", AuthorizationView::status).returns(true, AuthorizationView::terminal);
	}

	@Test
	void aClientAuthorizationHasNoTermSoItIsTerminal() {
		// No RetailCustomer and no term: never the customer's to revoke (this page lists only customer grants)
		AuthorizationEntity client = new AuthorizationEntity();
		client.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		client.setExpiresIn(NOW.plusSeconds(3_600).toEpochMilli());

		AuthorizationView view = CustomerAuthorizationController.toView(client, NOW);
		assertThat(view).returns("ACTIVE", AuthorizationView::status).returns(true, AuthorizationView::terminal);
	}
}
