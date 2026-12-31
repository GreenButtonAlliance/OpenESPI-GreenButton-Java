/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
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
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;

/**
 * JSON request body for {@code POST /internal/backchannel/v1/registration-tokens} (#251): the AS issued a registered
 * Third Party a new registration access token, which replaces the former one.
 *
 * @param clientId    OAuth2 {@code client_id} of the registered Third Party
 * @param grantKey    the AS's key of this token issuance; the Authorization id is derived from it
 * @param accessToken the token itself, which the DC stores encrypted and exports to the Third Party
 * @param expiresAt   when the token expires (ISO-8601 instant)
 */
public record RegistrationTokenRequest(
		@JsonProperty("client_id")
		@NotBlank @Size(min = 2, max = 64) @Pattern(regexp = ApplicationInformationRequest.CLIENT_ID) String clientId,

		@JsonProperty("grant_key")
		@NotBlank @Size(max = 64) String grantKey,

		@JsonProperty("access_token")
		@NotBlank @Size(max = 512) @Pattern(regexp = RegistrationToken.VISIBLE_ASCII) String accessToken,

		@JsonProperty("expires_at")
		@NotNull @NotAfterYear9999 Instant expiresAt
) {

	/** Holds no value: the token and the grant key are secrets. */
	@Override
	public String toString() {
		return "RegistrationTokenRequest[]";
	}
}
