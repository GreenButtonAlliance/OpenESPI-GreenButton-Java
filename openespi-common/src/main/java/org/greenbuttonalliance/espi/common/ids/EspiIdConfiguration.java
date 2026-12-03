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

/**
 * Registers {@link EspiIdProperties} and the {@link CustodianIdGenerator}, refusing to start when the
 * properties are unsafe (#368). Messages name the property, never its value.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EspiIdProperties.class)
public class EspiIdConfiguration {

	@Bean
	public CustodianIdGenerator custodianIdGenerator(EspiIdProperties properties, Environment environment) {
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
		if (EspiIdProperties.DEV_NAME_SECRET.equals(properties.nameSecret())
				&& Arrays.stream(environment.getActiveProfiles()).noneMatch(EspiIdProperties.DEV_PROFILES::contains)) {
			throw new IllegalStateException("espi.ids.name-secret is the committed dev secret, which is allowed only"
					+ " in the profiles " + EspiIdProperties.DEV_PROFILES + "; set ESPI_IDS_NAME_SECRET");
		}
		return new CustodianIdGenerator(properties);
	}

	private static boolean isBlank(String value) {
		return value == null || value.isBlank();
	}
}
