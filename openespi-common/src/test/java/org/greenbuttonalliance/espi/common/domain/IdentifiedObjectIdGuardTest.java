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

package org.greenbuttonalliance.espi.common.domain;

import org.greenbuttonalliance.espi.common.domain.common.ServiceCategory;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.test.BaseRepositoryTest;
import org.greenbuttonalliance.espi.common.test.TestIds;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #372: an ESPI resource has no random default id. Its creator derives one with CustodianIdGenerator, and a
 * resource without one cannot be persisted.
 */
class IdentifiedObjectIdGuardTest extends BaseRepositoryTest {

	@Autowired
	private UsagePointRepository usagePointRepository;

	@Test
	void aNewResourceHasNoId() {
		assertThat(new UsagePointEntity().getId()).isNull();
	}

	@Test
	void persistingWithoutAnIdFails() {
		UsagePointEntity usagePoint = new UsagePointEntity();
		usagePoint.setServiceCategory(ServiceCategory.ELECTRICITY);

		assertThatThrownBy(() -> {
			usagePointRepository.save(usagePoint);
			flushAndClear();
		})
				.rootCause()
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("UsagePointEntity id must be assigned before persisting: derive it with CustodianIdGenerator"
						+ " (#372)");
	}

	@Test
	void aPersistedResourceKeepsItsAssignedId() {
		UUID id = TestIds.GENERATOR.usagePointId("sp-guard-" + UUID.randomUUID().toString().substring(0, 8));
		UsagePointEntity usagePoint = new UsagePointEntity();
		usagePoint.setId(id);
		usagePoint.setServiceCategory(ServiceCategory.ELECTRICITY);

		usagePointRepository.save(usagePoint);
		flushAndClear();

		assertThat(usagePointRepository.findById(id)).hasValueSatisfying(saved -> assertThat(saved.getId()).isEqualTo(id));
	}
}
