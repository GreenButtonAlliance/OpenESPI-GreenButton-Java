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
 * JSON request body for {@code POST /internal/backchannel/v1/authorizations/token-refreshed} (#415): the AS
 * reports the expiry of an access token it minted on a refresh.
 *
 * @param correlationId the grant's correlation id (the Authorization id's key, at most 64 characters)
 * @param expiresAt     the new access token's expiry (ISO-8601 instant)
 */
public record TokenRefreshedRequest(
		@JsonProperty("correlation_id")
		@NotBlank @Size(max = 64) String correlationId,

		@JsonProperty("expires_at")
		@NotNull @NotAfterYear9999 Instant expiresAt
) {}
