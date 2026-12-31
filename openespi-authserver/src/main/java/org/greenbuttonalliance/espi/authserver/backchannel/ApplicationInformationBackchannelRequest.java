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

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;

/**
 * AS&rarr;DC back-channel request body for {@code POST /internal/backchannel/v1/application-information} (#251): the
 * client the AS has just registered. A value the Third Party did not send is left out.
 *
 * <p>Mirrors the DC's {@code ApplicationInformationRequest}; both sides bind
 * {@code contracts/backchannel-application-information-request.json}.</p>
 *
 * @param clientSecret     the readable secret, which the DC stores encrypted
 * @param clientIdIssuedAt epoch seconds
 * @param scopes           every scope of the client, one value each
 * @param registration     the registration access token, or {@code null} when it is withheld
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApplicationInformationBackchannelRequest(
		@JsonProperty("client_id") String clientId,
		@JsonProperty("client_secret") String clientSecret,
		@JsonProperty("client_id_issued_at") long clientIdIssuedAt,
		@JsonProperty("client_name") String clientName,
		@JsonProperty("redirect_uris") List<String> redirectUris,
		@JsonProperty("grant_types") List<String> grantTypes,
		@JsonProperty("scopes") List<String> scopes,
		@JsonProperty("software_id") String softwareId,
		@JsonProperty("software_version") String softwareVersion,
		@JsonProperty("third_party_notify_uri") String thirdPartyNotifyUri,
		@JsonProperty("client_uri") String clientUri,
		@JsonProperty("logo_uri") String logoUri,
		@JsonProperty("tos_uri") String tosUri,
		@JsonProperty("policy_uri") String policyUri,
		@JsonProperty("contacts") List<String> contacts,
		@JsonProperty("third_party_application_description") String thirdPartyApplicationDescription,
		@JsonProperty("third_party_application_status") Integer thirdPartyApplicationStatus,
		@JsonProperty("third_party_application_type") Integer thirdPartyApplicationType,
		@JsonProperty("third_party_application_use") Integer thirdPartyApplicationUse,
		@JsonProperty("third_party_phone") String thirdPartyPhone,
		@JsonProperty("third_party_user_portal_screen_uri") String thirdPartyUserPortalScreenUri,
		@JsonProperty("registration") Registration registration
) {

	/** Holds only the client id: the client secret, the access token and the grant key are secrets. */
	@Override
	public String toString() {
		return "ApplicationInformationBackchannelRequest[clientId=" + clientId + "]";
	}

	/**
	 * The registration access token issued with the registration.
	 *
	 * @param grantKey  the key of this token issuance, a new UUID per token; the DC derives the Authorization id from it
	 * @param expiresAt serialized as an ISO-8601 instant
	 */
	public record Registration(
			@JsonProperty("grant_key") String grantKey,
			@JsonProperty("access_token") String accessToken,
			@JsonProperty("expires_at") Instant expiresAt
	) {

		/** Leaves the access token and the grant key out. */
		@Override
		public String toString() {
			return "Registration[expiresAt=" + expiresAt + "]";
		}
	}
}
