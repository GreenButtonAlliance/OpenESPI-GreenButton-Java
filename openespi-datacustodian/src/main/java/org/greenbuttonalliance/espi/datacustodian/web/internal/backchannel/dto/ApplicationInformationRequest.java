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
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.hibernate.validator.constraints.UniqueElements;

import java.util.List;

/**
 * JSON request body for {@code POST /internal/backchannel/v1/application-information} (#251): what the AS registered
 * for a Third Party. Implementation contract &mdash; not part of the ESPI standard.
 *
 * <p>The AS has checked the values against its registration policy. The constraints here only make sure the DC can
 * store the record and export it as schema-valid XML: the elements espi.xsd requires, its lengths and types, and
 * for a URI, which espi.xsd does not limit, {@value #MAX_URI} characters. The notify URI is also checked for its shape
 * ({@link HttpUri}), because the DC sends requests to it.</p>
 *
 * @param clientId         OAuth2 {@code client_id}; the ApplicationInformation id is derived from it
 * @param clientSecret     the client secret, which the DC stores encrypted and exports to the Third Party
 * @param clientIdIssuedAt when the AS issued the {@code client_id}, in epoch seconds
 * @param scopes           every scope the client may request, one value each
 * @param registration     the registration access token, or {@code null} when the AS issued none
 */
public record ApplicationInformationRequest(
		@JsonProperty("client_id")
		@NotBlank @Size(min = 2, max = 64) @Pattern(regexp = CLIENT_ID) String clientId,

		@JsonProperty("client_secret")
		@NotBlank @Size(max = 512) @Pattern(regexp = RegistrationToken.VISIBLE_ASCII) String clientSecret,

		@JsonProperty("client_id_issued_at")
		@NotNull @PositiveOrZero Long clientIdIssuedAt,

		@JsonProperty("client_name")
		@NotBlank @ExportableText(max = 256) String clientName,

		@JsonProperty("redirect_uris")
		@NotEmpty List<@NotBlank @ExportableText(max = MAX_URI) String> redirectUris,

		@JsonProperty("grant_types")
		@NotNull @Size(min = 2) @UniqueElements
		List<@NotNull @Pattern(regexp = "authorization_code|client_credentials|refresh_token") String> grantTypes,

		@JsonProperty("scopes")
		@NotEmpty List<@NotBlank @ExportableText(max = 256) String> scopes,

		@JsonProperty("software_id")
		@NotBlank @ExportableText(max = 256) String softwareId,

		@JsonProperty("software_version")
		@NotBlank @ExportableText(max = 32) String softwareVersion,

		@JsonProperty("third_party_notify_uri")
		@NotBlank @ExportableText(max = MAX_URI) @HttpUri String thirdPartyNotifyUri,

		@JsonProperty("client_uri")
		@ExportableText(max = MAX_URI) String clientUri,

		@JsonProperty("logo_uri")
		@ExportableText(max = MAX_URI) String logoUri,

		@JsonProperty("tos_uri")
		@ExportableText(max = MAX_URI) String tosUri,

		@JsonProperty("policy_uri")
		@ExportableText(max = MAX_URI) String policyUri,

		@JsonProperty("contacts")
		List<@NotBlank @ExportableText(max = 256) String> contacts,

		@JsonProperty("third_party_application_description")
		@ExportableText(max = 256) String thirdPartyApplicationDescription,

		@JsonProperty("third_party_application_status")
		@Min(0) @Max(MAX_UINT16) Integer thirdPartyApplicationStatus,

		@JsonProperty("third_party_application_type")
		@Min(0) @Max(MAX_UINT16) Integer thirdPartyApplicationType,

		@JsonProperty("third_party_application_use")
		@Min(0) @Max(MAX_UINT16) Integer thirdPartyApplicationUse,

		@JsonProperty("third_party_phone")
		@ExportableText(max = 32) String thirdPartyPhone,

		@JsonProperty("third_party_user_portal_screen_uri")
		@ExportableText(max = MAX_URI) String thirdPartyUserPortalScreenUri,

		@JsonProperty("registration")
		@Valid RegistrationToken registration
) {

	/** The characters of a {@code client_id}: visible ASCII without the space, which the id generator refuses. */
	static final String CLIENT_ID = "[\\x21-\\x7E]*";

	private static final int MAX_URI = 1024;
	private static final int MAX_UINT16 = 65_535;

	/** Holds no value: the client secret, the token and the grant key are secrets. */
	@Override
	public String toString() {
		return "ApplicationInformationRequest[]";
	}
}
