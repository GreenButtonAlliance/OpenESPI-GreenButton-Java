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

import java.time.Instant;

/**
 * AS&rarr;DC back-channel request body for {@code POST /internal/backchannel/v1/registration-tokens} (#251): a
 * registered client's new registration access token, which replaces the former one.
 *
 * <p>Mirrors the DC's {@code RegistrationTokenRequest}; both sides bind
 * {@code contracts/backchannel-registration-token-request.json}.</p>
 *
 * @param grantKey  the key of this token issuance, a new UUID per token; the DC derives the Authorization id from it
 * @param expiresAt serialized as an ISO-8601 instant
 */
public record RegistrationTokenBackchannelRequest(
		@JsonProperty("client_id") String clientId,
		@JsonProperty("grant_key") String grantKey,
		@JsonProperty("access_token") String accessToken,
		@JsonProperty("expires_at") Instant expiresAt
) {

	/** Leaves the access token and the grant key out. */
	@Override
	public String toString() {
		return "RegistrationTokenBackchannelRequest[clientId=" + clientId + ", expiresAt=" + expiresAt + "]";
	}
}
