/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.backchannel;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * DC&rarr;AS back-channel response body for a Third Party's ApplicationInformation (#251). Mirrors the DC's
 * {@code ApplicationInformationResponse}.
 *
 * @param applicationInformationUri the Third Party's ApplicationInformation URI (its {@code resourceURI})
 * @param authorizationUri          the registration access token's Authorization URI, or {@code null} when the
 *                                  request carried no token
 */
public record ApplicationInformationBackchannelResponse(
		@JsonProperty("application_information_uri") String applicationInformationUri,
		@JsonProperty("authorization_uri") String authorizationUri
) {
}
