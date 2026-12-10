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
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.UUID;

/**
 * JSON response body (201) for {@code POST /internal/backchannel/v1/client-authorizations} (#202): the URIs the AS
 * puts in the client access token's response. A URI the scope does not need is written as {@code null}.
 *
 * @param authorizationId     the Authorization's id
 * @param authorizationUri    the Authorization resource URI
 * @param resourceUri         the energy Bulk URI ({@code FB=34_35}), or {@code null}
 * @param customerResourceUri the Retail Customer Bulk URI ({@code FB=66_67}), or {@code null}
 */
@JsonPropertyOrder({"authorization_id", "authorization_uri", "resource_uri", "customer_resource_uri"})
public record ClientAuthorizationResponse(
		@JsonProperty("authorization_id")
		UUID authorizationId,

		@JsonProperty("authorization_uri")
		String authorizationUri,

		@JsonProperty("resource_uri")
		String resourceUri,

		@JsonProperty("customer_resource_uri")
		String customerResourceUri
) {}
