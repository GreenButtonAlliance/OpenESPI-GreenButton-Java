/*
 *
 *    Copyright (c) 2018-2026 Green Button Alliance, Inc.
 *
 *    Portions (c) 2013-2018 EnergyOS.org
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.authserver.registration;

import org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator;
import org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator.InvalidClientMetadataException;
import org.springframework.security.oauth2.server.authorization.OAuth2ClientMetadataClaimNames;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.greenbuttonalliance.espi.authserver.service.ClientMetadataValidator.INVALID_CLIENT_METADATA;

/**
 * The ESPI metadata of a Third Party's RFC 7591 registration (#251) beyond what Spring keeps: its rules (lengths
 * and code lists of {@code espi.xsd}, URLs, text the DC can write as XML) and its member names, which are
 * {@code espi.xsd}'s element names for the extensions. Unknown members are ignored.
 *
 * <p>Required: name, software id and version, notify URI. A blank optional value is refused, not dropped. The
 * three codes are JSON integers. Duplicate contacts are kept once, in order. An error message quotes a request
 * value only through {@link ClientMetadataValidator#printable}.
 */
public record EspiRegistrationMetadata(String clientName, String softwareId, String softwareVersion,
									   String thirdPartyNotifyUri, String clientUri, String logoUri, String tosUri,
									   String policyUri, List<String> contacts, String applicationDescription,
									   Integer applicationStatus, Integer applicationType, Integer applicationUse,
									   String phone, String userPortalScreenUri) {

	private static final int MAX_URL = 500;
	private static final int MAX_CONTACTS = 10;
	private static final int MAX_CONTACT = 256;

	public EspiRegistrationMetadata {
		contacts = contacts == null ? List.of() : List.copyOf(contacts);
	}

	/**
	 * @param claims the registration request's members
	 * @param requireHttps whether {@code http} URLs are refused
	 * @throws InvalidClientMetadataException {@code invalid_client_metadata}, naming the field
	 */
	public static EspiRegistrationMetadata from(Map<String, Object> claims, boolean requireHttps) {
		String notifyUri = url(claims, "thirdPartyNotifyUri", requireHttps, true);
		requireNoUserinfo("thirdPartyNotifyUri", notifyUri);
		// Spring checks and keeps jwks_uri, in client_settings, whose column would not hold a longer one
		Object jwksUri = claims.get(OAuth2ClientMetadataClaimNames.JWKS_URI);
		if (jwksUri != null && jwksUri.toString().length() > MAX_URL) {
			throw error("jwks_uri must be at most " + MAX_URL + " characters");
		}
		return new EspiRegistrationMetadata(
				text(claims, "client_name", 200, true),
				text(claims, "software_id", 256, true),
				text(claims, "software_version", 32, true),
				notifyUri,
				url(claims, "client_uri", requireHttps, false),
				url(claims, "logo_uri", requireHttps, false),
				url(claims, "tos_uri", requireHttps, false),
				url(claims, "policy_uri", requireHttps, false),
				contacts(claims.get("contacts")),
				text(claims, "thirdPartyApplicationDescription", 256, false),
				code(claims, "thirdPartyApplicationStatus", 4),
				code(claims, "thirdPartyApplicationType", 4),
				code(claims, "thirdPartyApplicationUse", 5),
				text(claims, "thirdPartyPhone", 32, false),
				url(claims, "thirdPartyUserPortalScreenURI", requireHttps, false));
	}

	/** The registration's members for what is set, under the names {@link #from} reads. */
	public Map<String, Object> toClaims() {
		Map<String, Object> claims = new LinkedHashMap<>();
		put(claims, "client_name", clientName);
		put(claims, "software_id", softwareId);
		put(claims, "software_version", softwareVersion);
		put(claims, "thirdPartyNotifyUri", thirdPartyNotifyUri);
		put(claims, "client_uri", clientUri);
		put(claims, "logo_uri", logoUri);
		put(claims, "tos_uri", tosUri);
		put(claims, "policy_uri", policyUri);
		put(claims, "contacts", contacts.isEmpty() ? null : contacts);
		put(claims, "thirdPartyApplicationDescription", applicationDescription);
		put(claims, "thirdPartyApplicationStatus", applicationStatus);
		put(claims, "thirdPartyApplicationType", applicationType);
		put(claims, "thirdPartyApplicationUse", applicationUse);
		put(claims, "thirdPartyPhone", phone);
		put(claims, "thirdPartyUserPortalScreenURI", userPortalScreenUri);
		return claims;
	}

	private static void put(Map<String, Object> claims, String name, Object value) {
		if (value != null) {
			claims.put(name, value);
		}
	}

	private static String text(Map<String, Object> claims, String name, int max, boolean required) {
		Object value = claims.get(name);
		if (value == null) {
			if (required) {
				throw error(name + " is required");
			}
			return null;
		}
		if (!(value instanceof String string)) {
			throw error(name + " must be a string");
		}
		if (!StringUtils.hasText(string)) {
			throw error(name + " must not be blank");
		}
		requireWritable(name, string);
		if (string.codePointCount(0, string.length()) > max) {
			throw error(name + " must be at most " + max + " characters");
		}
		return string;
	}

	private static String url(Map<String, Object> claims, String name, boolean requireHttps, boolean required) {
		String value = text(claims, name, MAX_URL, required);
		if (value != null) {
			ClientMetadataValidator.requireValidUri(name, value, requireHttps, INVALID_CLIENT_METADATA);
		}
		return value;
	}

	private static void requireNoUserinfo(String name, String url) {
		try {
			if (new URI(url).getRawUserInfo() != null) {
				throw error(name + " must not have user information");
			}
		} catch (URISyntaxException e) {
			throw error(name + " is not a valid URL");
		}
	}

	private static Integer code(Map<String, Object> claims, String name, int max) {
		Object value = claims.get(name);
		if (value == null) {
			return null;
		}
		boolean integer = value instanceof Integer || value instanceof Long || value instanceof Short
				|| value instanceof Byte;
		long number = integer ? ((Number) value).longValue() : 0;
		if (!integer || number < 1 || number > max) {
			throw error(name + " must be an integer from 1 to " + max);
		}
		return (int) number;
	}

	private static List<String> contacts(Object value) {
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> list)) {
			throw error("contacts must be an array of strings");
		}
		Set<String> contacts = new LinkedHashSet<>();
		for (Object entry : list) {
			if (!(entry instanceof String contact) || !StringUtils.hasText(contact)) {
				throw error("contacts must hold only non-blank strings");
			}
			requireWritable("contacts", contact);
			if (contact.codePointCount(0, contact.length()) > MAX_CONTACT) {
				throw error("each of contacts must be at most " + MAX_CONTACT + " characters");
			}
			contacts.add(contact);
		}
		if (contacts.size() > MAX_CONTACTS) {
			throw error("contacts must hold at most " + MAX_CONTACTS + " entries");
		}
		return new ArrayList<>(contacts);
	}

	/**
	 * What the DC's {@code ExportableText} accepts (XML 1.0 characters), less DEL and the C1 controls, which it
	 * accepts but are control characters: no control character but tab and line breaks, no lone surrogate.
	 */
	private static void requireWritable(String name, String text) {
		boolean writable = text.codePoints().allMatch(c -> c == '\t' || c == '\n' || c == '\r'
				|| c >= 0x20 && c <= 0x7E || c >= 0xA0 && c <= 0xD7FF || c >= 0xE000 && c <= 0xFFFD
				|| c >= 0x10000 && c <= 0x10FFFF);
		if (!writable) {
			throw error(name + " must not contain a control character or an unpaired surrogate");
		}
	}

	private static InvalidClientMetadataException error(String message) {
		return new InvalidClientMetadataException(INVALID_CLIENT_METADATA, message);
	}
}
