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

package org.greenbuttonalliance.espi.authserver.backchannel;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * AS&rarr;DC back-channel request body for {@code POST /internal/backchannel/v1/authorizations/token-issued} (#415):
 * the AS has saved the first token of a customer grant, so the Data Custodian makes the grant it provisioned (stored
 * PENDING) ACTIVE. The DC answers {@code 204 No Content}, or {@code 404} when it has no such grant to activate.
 *
 * <p>Pinned by the shared {@code contracts/backchannel-token-issued-request.json}, which the DC's provider test reads
 * too. A local copy lives here because the AS does not depend on {@code openespi-common}.</p>
 *
 * @param correlationId the grant's correlation id, from which the DC derived the Authorization id; never logged above
 *                      DEBUG
 */
public record TokenIssuedBackchannelRequest(
		@JsonProperty("correlation_id") String correlationId
) {

	/** Leaves the correlation id out: it is an input to the DC's Authorization id. */
	@Override
	public String toString() {
		return "TokenIssuedBackchannelRequest[]";
	}
}
