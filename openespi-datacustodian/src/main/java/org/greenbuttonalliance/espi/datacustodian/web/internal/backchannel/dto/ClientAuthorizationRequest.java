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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/**
 * JSON request body for {@code POST /internal/backchannel/v1/client-authorizations} (#202).
 *
 * <p>Sent by the GBA Authorization Server when it issues a Third Party client access token
 * ({@code client_credentials}): the DC records the token's Authorization and its Bulk Subscription(s).
 * Implementation contract &mdash; not part of the ESPI standard.</p>
 *
 * @param grantKey  the AS's key of this token issuance; the Authorization id is derived from it
 * @param clientId  OAuth2 {@code client_id} of the Third Party (a registered {@code ApplicationInformation})
 * @param scope     the client access token scope: {@code FB=34_35}, {@code FB=66_67} or {@code FB=34_35_66_67}
 * @param expiresAt when the access token expires (ISO-8601 instant, not after year 9999)
 */
public record ClientAuthorizationRequest(
		@JsonProperty("grant_key")
		@NotBlank @Size(max = 64) String grantKey,

		@JsonProperty("client_id")
		@NotBlank String clientId,

		@JsonProperty("scope")
		@NotBlank String scope,

		@JsonProperty("expires_at")
		@NotNull @NotAfterYear9999 Instant expiresAt
) {}
