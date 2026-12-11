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

import java.util.UUID;

/**
 * DC&rarr;AS back-channel 201 response body for {@code POST /internal/backchannel/v1/client-authorizations} (#202).
 *
 * <p>Mirrors the DC's {@code ClientAuthorizationResponse} record JSON. A URI the scope does not need arrives as
 * {@code null}.</p>
 *
 * @param authorizationId     the DC Authorization's id
 * @param authorizationUri    the Authorization resource URI (the token's {@code authorizationURI})
 * @param resourceUri         the energy Bulk URI ({@code resourceURI}), or {@code null}
 * @param customerResourceUri the Retail Customer Bulk URI ({@code customerResourceURI}), or {@code null}
 */
public record ClientAuthorizationBackchannelResponse(
		@JsonProperty("authorization_id") UUID authorizationId,
		@JsonProperty("authorization_uri") String authorizationUri,
		@JsonProperty("resource_uri") String resourceUri,
		@JsonProperty("customer_resource_uri") String customerResourceUri
) {
}
