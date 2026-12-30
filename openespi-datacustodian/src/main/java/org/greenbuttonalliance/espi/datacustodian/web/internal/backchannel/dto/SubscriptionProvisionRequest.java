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

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * JSON request body for {@code POST /internal/backchannel/v1/subscriptions}.
 *
 * <p>Sent by the GBA Authorization Server to a Data Custodian sandbox at token-mint time, after the
 * customer has authenticated against the DC and made selections on the DC-hosted Authorization
 * Screen. Implementation contract &mdash; not part of the ESPI standard.</p>
 *
 * @param correlationId         opaque AS-supplied trace id; echoed in DC logs for cross-system audit
 * @param clientId              OAuth2 {@code client_id} of the granted TP (must match a
 *                              registered {@code ApplicationInformation} on DC)
 * @param grantedScope          ESPI scope string the customer approved
 *                              (e.g. {@code "FB=4_5_15;IntervalDuration=3600"})
 * @param retailCustomerId      DC primary key of the authenticated customer
 * @param selectedUsagePointIds UUIDs of the usage points the customer chose to share with this TP;
 *                              may be empty for grants that include only customer/PII scope
 * @param authorizedPeriod      the customer's grant term, already converted to a start and duration
 *                              by the AS (#415)
 * @param expiresAt             expiry of the access token the AS is minting (ISO-8601 instant)
 */
public record SubscriptionProvisionRequest(
		@JsonProperty("correlation_id")
		@NotBlank @Size(max = 64) String correlationId, // the Authorization id's key (#372)

		@JsonProperty("client_id")
		@NotBlank String clientId,

		@JsonProperty("granted_scope")
		@NotBlank String grantedScope,

		@JsonProperty("retail_customer_id")
		@NotNull UUID retailCustomerId,

		@JsonProperty("selected_usage_point_ids")
		List<UUID> selectedUsagePointIds,

		@JsonProperty("authorized_period")
		@NotNull @Valid AuthorizedPeriod authorizedPeriod,

		@JsonProperty("expires_at")
		@NotNull @NotAfterYear9999 Instant expiresAt
) {

	/**
	 * The customer's grant term (#415): {@code start} epoch seconds, {@code duration} seconds, where
	 * {@code 0} means no end (espi.xsd). Both are required: an absent term is not "no end". {@code start} may not
	 * exceed the last second of year 9999 ({@value #MAX_SECONDS}), and {@code duration} not espi.xsd's UInt32
	 * ({@value DateTimeInterval#MAX_DURATION_SECONDS}), so {@code start + duration} never overflows.
	 */
	public record AuthorizedPeriod(
			@NotNull @PositiveOrZero @Max(MAX_SECONDS) Long start,
			@NotNull @PositiveOrZero @Max(DateTimeInterval.MAX_DURATION_SECONDS) Long duration
	) {
		/** The last second of year 9999, epoch seconds (as the AS's {@code GrantTerm}). */
		public static final long MAX_SECONDS = 253_402_300_799L;
	}
}
