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

import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;

import java.time.Instant;

/**
 * The status label the portal pages show for an Authorization: REVOKED, EXPIRED, ACTIVE or PENDING. One rule for the
 * customer's page ({@code CustomerAuthorizationController}) and the custodian's ({@code OAuthTokenController}).
 *
 * <p>A customer grant (with a RetailCustomer) that is ACTIVE is shown ACTIVE while it is live
 * ({@link AuthorizationEntity#isLiveCustomerGrant}, #415: inside its term), else EXPIRED, so a grant whose term has
 * ended, or that has no term, is never shown ACTIVE. Its access token's expiry decides nothing (owner ruling A′,
 * 2026-12-29): a grant between refreshes is ACTIVE. A client access token's Authorization (#202) has no term and keeps
 * the expiry rule alone.</p>
 */
public final class AuthorizationStatusLabel {

	public static final String REVOKED = "REVOKED";
	public static final String EXPIRED = "EXPIRED";
	public static final String ACTIVE = "ACTIVE";
	public static final String PENDING = "PENDING";

	private AuthorizationStatusLabel() {
	}

	/** The label of {@code authorization} at {@code now}. */
	public static String of(AuthorizationEntity authorization, Instant now) {
		String status = authorization.getStatus();
		if (AuthorizationEntity.STATUS_REVOKED.equals(status)) {
			return REVOKED;
		}
		if (AuthorizationEntity.STATUS_EXPIRED.equals(status)) {
			return EXPIRED;
		}
		boolean active = AuthorizationEntity.STATUS_ACTIVE.equals(status);
		if (active && authorization.getRetailCustomer() != null) {
			return authorization.isLiveCustomerGrant(now) ? ACTIVE : EXPIRED;
		}
		if (authorization.getRetailCustomer() != null && AuthorizationEntity.STATUS_PENDING.equals(status)) {
			// #415: provisioned, its activation awaited (the AS's token-issued, or its first refresh). By the term only,
			// never the stored access-token expiry: a lapsed first token does not end a grant that can still go live,
			// and the customer must still see, and may still revoke, it.
			return authorization.insideTerm(now) ? PENDING : EXPIRED;
		}
		Long expiresIn = authorization.getExpiresIn();
		if (expiresIn != null && now.toEpochMilli() > expiresIn) {
			return EXPIRED;
		}
		return active ? ACTIVE : PENDING;
	}

	/**
	 * Whether the grant is over, so the customer's page offers no revoke (#415). From the stored state, never from
	 * the label: stored REVOKED or EXPIRED, or outside its term ({@link AuthorizationEntity#insideTerm}, which
	 * includes "no term"). For an ACTIVE grant this is exactly "not {@link AuthorizationEntity#isLiveCustomerGrant}
	 * live": a grant inside its term whose last access token has lapsed between refreshes is ACTIVE and keeps its
	 * revoke button, its refresh token living for the term.
	 */
	public static boolean terminal(AuthorizationEntity authorization, Instant now) {
		String status = authorization.getStatus();
		return AuthorizationEntity.STATUS_REVOKED.equals(status) || AuthorizationEntity.STATUS_EXPIRED.equals(status)
				|| !authorization.insideTerm(now);
	}
}
