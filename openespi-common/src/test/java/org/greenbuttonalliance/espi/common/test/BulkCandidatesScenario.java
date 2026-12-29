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

package org.greenbuttonalliance.espi.common.test;

import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AuthorizationRepository#findActiveCustomerGrants} (#256: the candidates of a Third Party's Bulk), one
 * scenario run on H2, MySQL and PostgreSQL. In: the application's ACTIVE grants with a RetailCustomer, an expired
 * one included (the caller checks expiry). Out: REVOKED and PENDING grants, a client access token's own
 * Authorization (no RetailCustomer), and another application's grant. Unique values, as the containers' databases
 * outlive a test class.
 */
public final class BulkCandidatesScenario {

	private BulkCandidatesScenario() {
	}

	public static void verify(AuthorizationRepository authorizations, ApplicationInformationRepository applications,
							  RetailCustomerRepository customers, TestEntityManager entityManager) {
		ApplicationInformationEntity application = applications.save(TestDataBuilders.createValidApplicationInformation());
		ApplicationInformationEntity other = applications.save(TestDataBuilders.createValidApplicationInformation());

		AuthorizationEntity active = grant(authorizations, customers, application, AuthorizationEntity.STATUS_ACTIVE);
		AuthorizationEntity expired = grant(authorizations, customers, application, AuthorizationEntity.STATUS_ACTIVE);
		expired.setExpiresIn(System.currentTimeMillis() - 60_000L);
		grant(authorizations, customers, application, AuthorizationEntity.STATUS_REVOKED);
		grant(authorizations, customers, application, AuthorizationEntity.STATUS_PENDING);
		grant(authorizations, customers, other, AuthorizationEntity.STATUS_ACTIVE);
		AuthorizationEntity clientToken = TestDataBuilders.createValidAuthorization();
		clientToken.setApplicationInformation(application);
		clientToken.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		authorizations.save(clientToken);
		entityManager.flush();
		entityManager.clear();

		assertThat(authorizations.findActiveCustomerGrants(application.getId()))
				.extracting(AuthorizationEntity::getId)
				.containsExactlyInAnyOrder(active.getId(), expired.getId());
	}

	private static AuthorizationEntity grant(AuthorizationRepository authorizations, RetailCustomerRepository customers,
											 ApplicationInformationEntity application, String status) {
		RetailCustomerEntity customer = customers.save(TestDataBuilders.createValidRetailCustomer());
		AuthorizationEntity authorization = TestDataBuilders.createValidAuthorization();
		authorization.setRetailCustomer(customer);
		authorization.setApplicationInformation(application);
		authorization.setScope("FB=1_3_4_5_35");
		authorization.setStatus(status);
		return authorizations.save(authorization);
	}
}
