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

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * AS&rarr;DC back-channel request body for {@code POST /internal/backchannel/v1/client-authorizations} (#202):
 * the AS is issuing a Third Party client access token ({@code client_credentials}) and asks the Data Custodian to
 * record its Authorization and Bulk Subscription(s).
 *
 * <p>JSON wire format mirrors the DC's {@code ClientAuthorizationRequest} record; both sides pin the same literal
 * JSON in their tests. A local copy lives here because the AS does not depend on {@code openespi-common}.</p>
 *
 * @param grantKey  the AS's key of this token issuance, a new UUID per token; the DC derives the Authorization id
 *                  from it. Never logged above DEBUG and never put in the token response.
 * @param clientId  OAuth2 {@code client_id} of the Third Party
 * @param scope     the client access token scope: {@code FB=34_35}, {@code FB=66_67} or {@code FB=34_35_66_67}
 * @param expiresAt when the access token expires (serialized as an ISO-8601 instant)
 */
public record ClientAuthorizationBackchannelRequest(
		@JsonProperty("grant_key") String grantKey,
		@JsonProperty("client_id") String clientId,
		@JsonProperty("scope") String scope,
		@JsonProperty("expires_at") Instant expiresAt
) {

	/** Leaves the grant key out: it is an input to the DC's Authorization id. */
	@Override
	public String toString() {
		return "ClientAuthorizationBackchannelRequest[clientId=" + clientId + ", scope=" + scope
				+ ", expiresAt=" + expiresAt + "]";
	}
}
