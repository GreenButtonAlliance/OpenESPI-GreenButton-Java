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

package org.greenbuttonalliance.espi.thirdparty;

import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.ids.EspiIdProperties;
import org.greenbuttonalliance.espi.common.service.RetailCustomerFactory;

/**
 * Third Party test accounts, built as the application builds them (#368): through {@link RetailCustomerFactory}
 * over the Third Party's dev id derivation (application-test.yml), so a test row has the same id the running
 * application would give it.
 */
public final class TestAccounts {

	/** The Third Party's dev id derivation, as application-test.yml configures it. */
	public static final CustodianIdGenerator IDS = new CustodianIdGenerator(new EspiIdProperties(
			"thirdparty.dev.invalid", "dev-only-espi-ids-name-secret-not-for-deployment"));

	public static final RetailCustomerFactory FACTORY = new RetailCustomerFactory(IDS);

	private TestAccounts() {
	}

	/** A Third Party user keyed by {@code "user:" + username}, with an {@code example.local} e-mail. */
	public static RetailCustomerEntity account(String username, String firstName, String lastName, String role) {
		return FACTORY.account(username, firstName, lastName, username + "@example.local", role);
	}
}
