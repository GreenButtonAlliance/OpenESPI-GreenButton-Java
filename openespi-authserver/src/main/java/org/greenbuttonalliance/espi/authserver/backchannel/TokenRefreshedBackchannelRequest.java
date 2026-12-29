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

package org.greenbuttonalliance.espi.authserver.backchannel;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * AS&rarr;DC back-channel request body for {@code POST /internal/backchannel/v1/authorizations/token-refreshed}
 * (#415): a refresh of a customer grant minted a new access token, and the Data Custodian records its expiry on the
 * grant's Authorization. The DC answers {@code 204 No Content}, or {@code 404} when it no longer has that grant.
 *
 * <p>Pinned by the shared {@code contracts/backchannel-token-refreshed-request.json}, which the DC's provider test
 * reads too. A local copy lives here because the AS does not depend on {@code openespi-common}.</p>
 *
 * @param correlationId the grant's correlation id, from which the DC derived the Authorization id; never logged above
 *                      DEBUG
 * @param expiresAt     when the new access token expires, already capped at the end of the grant's term (serialized
 *                      as an ISO-8601 instant)
 */
public record TokenRefreshedBackchannelRequest(
		@JsonProperty("correlation_id") String correlationId,
		@JsonProperty("expires_at") Instant expiresAt
) {

	/** Leaves the correlation id out: it is an input to the DC's Authorization id. */
	@Override
	public String toString() {
		return "TokenRefreshedBackchannelRequest[expiresAt=" + expiresAt + "]";
	}
}
