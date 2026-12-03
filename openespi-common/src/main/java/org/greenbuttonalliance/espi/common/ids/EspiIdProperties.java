/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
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

package org.greenbuttonalliance.espi.common.ids;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Set;

/**
 * The inputs of the GBA persistent-UUID procedure (#368).
 *
 * @param custodianDomain the custodian's own domain; the custodian namespace is its v5 UUID in the DNS
 *                        namespace ({@code ESPI_IDS_CUSTODIAN_DOMAIN})
 * @param nameSecret      a secret mixed into each name so a short party id cannot be found by hashing every
 *                        candidate; kept for life, never rotated ({@code ESPI_IDS_NAME_SECRET}, at least 32
 *                        characters). Never logged.
 */
@ConfigurationProperties("espi.ids")
public record EspiIdProperties(String custodianDomain, String nameSecret) {

	/**
	 * Normalizes the permanent inputs, so a stray newline or a case change in the configuration can never re-key
	 * every id: the secret is trimmed; the domain is trimmed, lowercased (DNS names are case-insensitive) and
	 * loses a trailing dot.
	 */
	public EspiIdProperties {
		nameSecret = nameSecret == null ? null : nameSecret.trim();
		if (custodianDomain != null) {
			custodianDomain = custodianDomain.trim().toLowerCase(java.util.Locale.ROOT);
			if (custodianDomain.endsWith(".")) {
				custodianDomain = custodianDomain.substring(0, custodianDomain.length() - 1);
			}
		}
	}

	/** The committed dev secret: allowed only in {@link #DEV_PROFILES}. */
	public static final String DEV_NAME_SECRET = "dev-only-espi-ids-name-secret-not-for-deployment";

	/** The exact profiles that may run with {@link #DEV_NAME_SECRET} (owner, 2026-12-03; matches #374). */
	public static final Set<String> DEV_PROFILES = Set.of(
			"local", "dev-mysql", "dev-postgresql", "test", "test-mysql", "test-postgresql", "test-postgres");

	/** The dev secret is allowed only with a custodian domain under this reserved TLD (RFC 2606). */
	public static final String DEV_DOMAIN_SUFFIX = ".invalid";

	/** Minimum secret length, the same as the handoff signing key. */
	public static final int MIN_SECRET_LENGTH = 32;

	@Override
	public String toString() {
		return "EspiIdProperties[custodianDomain=" + custodianDomain + ", nameSecret=<redacted>]";
	}
}
