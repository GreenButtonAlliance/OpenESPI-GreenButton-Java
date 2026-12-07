/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.datacustodian;

import org.greenbuttonalliance.espi.common.domain.common.IdentifiedObject;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.ids.EspiIdProperties;
import org.greenbuttonalliance.espi.common.service.EspiIdGeneratorService;

import java.util.UUID;

/**
 * Ids for Data Custodian tests (#372): resources have no random default id, so a test assigns one. openespi-common's
 * test classes are not shared with this module, so this mirrors its {@code TestIds}.
 */
public final class TestIds {

	/** The Data Custodian's dev custodian (the {@code test} profiles' domain and secret). */
	public static final CustodianIdGenerator GENERATOR = new CustodianIdGenerator(
			new EspiIdProperties("datacustodian.dev.invalid", EspiIdProperties.DEV_NAME_SECRET));

	private TestIds() {
	}

	/**
	 * A fresh v5 id in the test custodian's namespace, for a row committed to a database shared by several tests.
	 * Its name holds a random key: test-only, never published.
	 */
	public static UUID unique(String type) {
		return EspiIdGeneratorService.uuid5(GENERATOR.custodianNamespace(), type + ":" + UUID.randomUUID());
	}

	/** The resource with a {@link #unique} id of its type: for a test that builds and persists it inline. */
	public static <T extends IdentifiedObject> T withUniqueId(T resource) {
		resource.setId(unique(resource.getClass().getSimpleName()));
		return resource;
	}
}
