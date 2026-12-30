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

package org.greenbuttonalliance.espi.authserver.backchannel;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * AS&rarr;DC back-channel request body for {@code POST /internal/backchannel/v1/subscriptions}.
 *
 * <p>JSON wire format mirrors DC's {@code SubscriptionProvisionRequest} record. A local copy lives
 * here (rather than reusing the DC record) to preserve the long-standing
 * authserver-independent-of-common invariant &mdash; the AS does not depend on {@code
 * openespi-common} (which holds DC's domain).</p>
 *
 * <p>#415: {@code authorized_period} is the customer's term as the AS converted it ({@code start} epoch seconds,
 * {@code duration} seconds, {@code 0} = no end); {@code expires_at} is the first access token's expiry, already
 * capped at the term end, as an ISO-8601 instant (as {@link ClientAuthorizationBackchannelRequest}). The DC never
 * converts a term itself.</p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BackchannelRequest(
		@JsonProperty("correlation_id") String correlationId,
		@JsonProperty("client_id") String clientId,
		@JsonProperty("granted_scope") String grantedScope,
		@JsonProperty("retail_customer_id") String retailCustomerId,
		@JsonProperty("selected_usage_point_ids") List<UUID> selectedUsagePointIds,
		@JsonProperty("authorized_period") AuthorizedPeriod authorizedPeriod,
		@JsonProperty("expires_at") Instant expiresAt
) {

	/**
	 * The espi.xsd {@code authorizedPeriod} of the grant: when it began and how long it lasts.
	 *
	 * @param start    epoch seconds
	 * @param duration seconds; {@code 0} = no end (never "no term", which is no {@code authorized_period} at all)
	 */
	public record AuthorizedPeriod(
			@JsonProperty("start") long start,
			@JsonProperty("duration") long duration) {
	}
}
