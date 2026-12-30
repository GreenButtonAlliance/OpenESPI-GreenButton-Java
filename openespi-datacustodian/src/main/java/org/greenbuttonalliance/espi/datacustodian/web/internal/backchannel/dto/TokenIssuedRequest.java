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

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * JSON request body for {@code POST /internal/backchannel/v1/authorizations/token-issued} (#415): the AS saved the
 * first token of a customer grant it provisioned, so the DC makes the PENDING grant ACTIVE.
 *
 * @param correlationId the grant's correlation id (the Authorization id's key, at most 64 characters)
 */
public record TokenIssuedRequest(
		@JsonProperty("correlation_id")
		@NotBlank @Size(max = 64) String correlationId
) {}
