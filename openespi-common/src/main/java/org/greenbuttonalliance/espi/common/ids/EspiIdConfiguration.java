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

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * Registers {@link EspiIdProperties} and the {@link CustodianIdGenerator}, refusing to start when the
 * properties are unsafe (#368). Messages name the property, never its value.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EspiIdProperties.class)
public class EspiIdConfiguration {

	@Bean
	public CustodianIdGenerator custodianIdGenerator(EspiIdProperties properties, Environment environment) {
		validate(properties, environment.getActiveProfiles());
		return new CustodianIdGenerator(properties);
	}

	/**
	 * Refuses unsafe id properties.
	 *
	 * @throws IllegalStateException naming the property, never its value
	 */
	static void validate(EspiIdProperties properties, String[] activeProfiles) {
		if (isBlank(properties.custodianDomain())) {
			throw new IllegalStateException(
					"espi.ids.custodian-domain is required (set ESPI_IDS_CUSTODIAN_DOMAIN)");
		}
		if (isBlank(properties.nameSecret())) {
			throw new IllegalStateException("espi.ids.name-secret is required (set ESPI_IDS_NAME_SECRET)");
		}
		if (properties.nameSecret().length() < EspiIdProperties.MIN_SECRET_LENGTH) {
			throw new IllegalStateException("espi.ids.name-secret must be at least "
					+ EspiIdProperties.MIN_SECRET_LENGTH + " characters");
		}
		if (!HOST_NAME.matcher(properties.custodianDomain()).matches()) {
			throw new IllegalStateException("espi.ids.custodian-domain must be a bare host name, such as"
					+ " datacustodian.example.com (no scheme, path, port or spaces)");
		}
		if (EspiIdProperties.DEV_NAME_SECRET.equals(properties.nameSecret())) {
			// A jar started without SPRING_PROFILES_ACTIVE has no active profile (the DC and TP set no default in
			// application.yml; only `mvn spring-boot:run` defaults to a dev profile), so it is refused here. A mixed
			// set such as prod,local is still a deployment: every active profile must be a dev one.
			if (activeProfiles.length == 0
					|| !Arrays.stream(activeProfiles).allMatch(EspiIdProperties.DEV_PROFILES::contains)) {
				throw new IllegalStateException("espi.ids.name-secret is the committed dev secret, which is allowed"
						+ " only when every active profile is one of " + EspiIdProperties.DEV_PROFILES
						+ "; set ESPI_IDS_NAME_SECRET");
			}
			if (!properties.custodianDomain().endsWith(EspiIdProperties.DEV_DOMAIN_SUFFIX)) {
				throw new IllegalStateException("espi.ids.custodian-domain must end in "
						+ EspiIdProperties.DEV_DOMAIN_SUFFIX + " while espi.ids.name-secret is the committed dev"
						+ " secret; set ESPI_IDS_NAME_SECRET and ESPI_IDS_CUSTODIAN_DOMAIN");
			}
		}
	}

	/** A bare DNS host name: dot-separated labels of letters, digits and inner hyphens (already lowercased). */
	private static final Pattern HOST_NAME = Pattern.compile(
			"(?=.{1,253}$)[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*");

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}
}
