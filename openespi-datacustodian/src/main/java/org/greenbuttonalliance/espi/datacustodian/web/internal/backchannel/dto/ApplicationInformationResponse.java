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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/**
 * JSON response body (201) for {@code POST /internal/backchannel/v1/application-information} and
 * {@code POST /internal/backchannel/v1/registration-tokens} (#251).
 *
 * @param applicationInformationUri the Third Party's ApplicationInformation URI
 * @param authorizationUri          the registration access token's Authorization URI; left out when the request
 *                                  carried no token
 */
@JsonPropertyOrder({"application_information_uri", "authorization_uri"})
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationInformationResponse(
		@JsonProperty("application_information_uri")
		String applicationInformationUri,

		@JsonProperty("authorization_uri")
		String authorizationUri
) {}
