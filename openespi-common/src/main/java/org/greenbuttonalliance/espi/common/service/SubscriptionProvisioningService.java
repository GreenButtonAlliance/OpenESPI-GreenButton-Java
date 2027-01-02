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

package org.greenbuttonalliance.espi.common.service;

import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Provisions an {@link org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity}
 * aggregate (Authorization + 1&ndash;2 Subscriptions) from an OAuth2 grant.
 *
 * <p>This is the data-custodian side of the AS&harr;DC back-channel: the AS calls into DC at
 * token-mint time with the granted scope, the customer identity, and the set of usage points the
 * customer chose to share. DC parses the scope (see {@link org.greenbuttonalliance.espi.common.scope.EspiScope}),
 * creates the Authorization aggregate (PR B1 model), and returns the canonical resource URIs that
 * the AS will include in the token response.</p>
 *
 * <p>Invariants (from PR B1):</p>
 * <ul>
 *   <li>Creates one <em>energy</em> Subscription (the {@code resource_uri} target) when usage
 *       points were selected.</li>
 *   <li>Creates a <em>customer/PII</em> Subscription exactly when the granted scope includes
 *       FB_51 (Common, Retail Customer) &mdash; per REQ.21.6.1.2, the indicator that the DC
 *       supports the RetailCustomer resource and so owes a {@code customerResourceURI} (#202).
 *       DC builds that URI itself and stores it on the Authorization aggregate. The PII resource
 *       FBs (54&ndash;62) gate the individual customer resources at the resource server.</li>
 *   <li>Idempotent per grant: a repeated call with the same {@code correlationId} returns the
 *       Authorization aggregate already provisioned for it instead of creating another (#202).</li>
 *   <li>Persistence happens through the Authorization aggregate; Subscriptions are never saved
 *       independently.</li>
 * </ul>
 *
 * <p>Not part of the ESPI standard &mdash; this is an implementation contract between the
 * GBA Authorization Server and a Data Custodian sandbox.</p>
 *
 * @see SubscriptionProvisionCommand
 * @see SubscriptionProvisionResult
 */
public interface SubscriptionProvisioningService {

	/**
	 * Provisions the Authorization aggregate for a completed OAuth2 grant.
	 *
	 * @param command the grant details from the AS
	 * @return the canonical URIs and IDs the AS should publish in the token response
	 * @throws ProvisioningRefusedException if the command is incomplete or out of range, references unknown entities,
	 *                                      carries an unparseable scope, or replays another grant's correlation id
	 */
	SubscriptionProvisionResult provisionFromGrant(SubscriptionProvisionCommand command);

	/**
	 * Records the expiry of an access token the AS minted on a refresh (#415). A later expiry replaces the
	 * stored one; an earlier one never shortens it. A refresh proves the AS saved the grant's first token, so a
	 * PENDING grant inside its term is made ACTIVE first (the retry of {@link #activateCustomerGrant}).
	 *
	 * @param correlationId the grant's correlation id
	 * @param expiresAt     the new access token's expiry
	 * @param now           the time the refresh is recorded; the grant must be ACTIVE or PENDING and inside its term
	 *                      at it
	 * @return true when the grant is (now) a live customer grant (whether or not the expiry moved); false for an
	 *         unknown correlation id, a client Authorization (no RetailCustomer), a grant that is neither ACTIVE nor
	 *         PENDING, or one outside its term. The caller must not tell which.
	 */
	boolean recordTokenRefresh(String correlationId, Instant expiresAt, Instant now);

	/**
	 * Makes a provisioned customer grant ACTIVE once the AS has saved its first token (#415). Provisioning stores a
	 * customer grant PENDING, because the AS can still refuse the token after the back-channel call (the FB_51
	 * {@code customerResourceURI} check, refresh-token generation, its own save); a grant the AS never completed
	 * must never be live.
	 *
	 * @param correlationId the grant's correlation id
	 * @return true when the grant is now ACTIVE (it was PENDING, or was already ACTIVE); false for an unknown
	 *         correlation id, a client Authorization (no RetailCustomer), or a grant that is neither (revoked,
	 *         expired). The caller must not tell which.
	 */
	boolean activateCustomerGrant(String correlationId);

	/**
	 * Ends a customer grant the AS revoked or removed (#429): ACTIVE or PENDING becomes REVOKED. Idempotent: a grant
	 * already REVOKED or EXPIRED is success, so a repeated call (the AS retries) is not an error.
	 *
	 * @param correlationId the grant's correlation id
	 * @return true when the grant is now ended (revoked now, or already REVOKED or EXPIRED); false for a null or blank
	 *         id, an unknown correlation id, or a client Authorization (no RetailCustomer). The caller must not tell
	 *         which.
	 */
	boolean revokeCustomerGrant(String correlationId);

	/**
	 * Command-side payload for {@link #provisionFromGrant(SubscriptionProvisionCommand)}.
	 *
	 * @param correlationId            opaque AS-supplied id of the grant; persisted on the
	 *                                 Authorization as the idempotency key (unique when present)
	 * @param clientId                 OAuth2 {@code client_id} of the granted TP (must match a
	 *                                 registered {@code ApplicationInformation})
	 * @param grantedScope             the ESPI scope string the customer approved (must parse via
	 *                                 {@link org.greenbuttonalliance.espi.common.scope.EspiScope#parse})
	 * @param retailCustomerId         the UUID v5 id of the {@code RetailCustomer} that authenticated (#368)
	 * @param selectedUsagePointIds    usage points the customer chose to share with this TP; may be
	 *                                 empty for grants that include only customer/PII scope
	 * @param authorizedPeriod         the customer's grant term (start epoch seconds, duration seconds,
	 *                                 duration {@code 0} = no end); required, never inferred (#415)
	 * @param expiresAt                the first access token's expiry; a replay may only move it later
	 */
	record SubscriptionProvisionCommand(
			String correlationId,
			String clientId,
			String grantedScope,
			UUID retailCustomerId,
			List<UUID> selectedUsagePointIds,
			DateTimeInterval authorizedPeriod,
			Instant expiresAt
	) {}

	/**
	 * Result of a successful provisioning call.
	 *
	 * @param authorizationId          UUID of the persisted Authorization aggregate
	 * @param resourceSubscriptionId   UUID of the energy Subscription, or {@code null} for a
	 *                                 PII-only grant (no usage points selected)
	 * @param customerSubscriptionId   UUID of the customer/PII Subscription, or {@code null} if the
	 *                                 grant did not include FB_51
	 * @param resourceUri              absolute URI the TP polls for energy data
	 *                                 ({@code .../resource/Subscription/{id}}), or {@code null} for
	 *                                 a PII-only grant
	 * @param authorizationUri         absolute URI of the Authorization resource
	 *                                 ({@code .../resource/Authorization/{id}})
	 * @param customerResourceUri      absolute URI the TP polls for customer/PII data, or
	 *                                 {@code null} if the grant did not include FB_51
	 */
	record SubscriptionProvisionResult(
			UUID authorizationId,
			UUID resourceSubscriptionId,
			UUID customerSubscriptionId,
			String resourceUri,
			String authorizationUri,
			String customerResourceUri
	) {}
}
