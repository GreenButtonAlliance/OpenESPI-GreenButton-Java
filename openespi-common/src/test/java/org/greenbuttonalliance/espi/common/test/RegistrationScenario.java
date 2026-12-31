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

import jakarta.persistence.LockModeType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.scope.RegistrationAccessTokenScope;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.data.domain.Pageable;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/**
 * What the registration back-channel (#251) asks of the database, one scenario each, run on H2, MySQL and
 * PostgreSQL. Unique values, as the containers' databases outlive a test class.
 */
public final class RegistrationScenario {

	private static final String SCOPE = RegistrationAccessTokenScope.VALUE;

	private RegistrationScenario() {
	}

	/**
	 * {@link AuthorizationRepository#revokeActiveByApplicationInformationIdAndScope}: revokes the client's ACTIVE
	 * Authorization with that scope, and none with another scope, of another client, of a customer, or not ACTIVE. The row is locked
	 * first with {@link ApplicationInformationRepository#findWithLockByClientId}, as a renewal does, and an entity
	 * loaded before the update does not keep its old status.
	 */
	public static void verifyRevocation(AuthorizationRepository authorizations,
										ApplicationInformationRepository applications,
										RetailCustomerRepository customers, TestEntityManager entityManager) {
		ApplicationInformationEntity application = applications.save(TestDataBuilders.createValidApplicationInformation());
		ApplicationInformationEntity other = applications.save(TestDataBuilders.createValidApplicationInformation());
		RetailCustomerEntity customer = customers.save(TestDataBuilders.createValidRetailCustomer());
		UUID former = authorization(authorizations, application, null, SCOPE, AuthorizationEntity.STATUS_ACTIVE);
		UUID expired = authorization(authorizations, application, null, SCOPE, AuthorizationEntity.STATUS_EXPIRED);
		UUID bulk = authorization(authorizations, application, null, "FB=34_35", AuthorizationEntity.STATUS_ACTIVE);
		UUID ofCustomer = authorization(authorizations, application, customer, SCOPE, AuthorizationEntity.STATUS_ACTIVE);
		UUID ofOther = authorization(authorizations, other, null, SCOPE, AuthorizationEntity.STATUS_ACTIVE);
		entityManager.flush();
		entityManager.clear();

		assertThat(applications.findWithLockByClientId(application.getClientId()))
				.hasValueSatisfying(locked -> assertThat(locked)
						.returns(application.getId(), ApplicationInformationEntity::getId)
						.returns(LockModeType.PESSIMISTIC_WRITE, entityManager.getEntityManager()::getLockMode));
		assertThat(authorizations.findById(former)).isPresent();

		assertThat(authorizations.revokeActiveByApplicationInformationIdAndScope(application.getId(), SCOPE)).isEqualTo(1);

		assertThat(authorizations.findAllById(Set.of(former, expired, bulk, ofCustomer, ofOther)))
				.extracting(AuthorizationEntity::getId, AuthorizationEntity::getStatus)
				.containsExactlyInAnyOrder(
						tuple(former, AuthorizationEntity.STATUS_REVOKED),
						tuple(expired, AuthorizationEntity.STATUS_EXPIRED),
						tuple(bulk, AuthorizationEntity.STATUS_ACTIVE),
						tuple(ofCustomer, AuthorizationEntity.STATUS_ACTIVE),
						tuple(ofOther, AuthorizationEntity.STATUS_ACTIVE));
	}

	/** Every value espi.xsd allows fits its column: 256 characters for the String256 elements. */
	public static void verifySchemaLengthsFit(ApplicationInformationRepository applications,
											  TestEntityManager entityManager) {
		String longest = "é".repeat(256);
		ApplicationInformationEntity application = TestDataBuilders.createValidApplicationInformation();
		application.setClientName(longest);
		application.setSoftwareId(longest);
		application.setThirdPartyApplicationDescription(longest);
		application.setScope(Set.of(longest));
		application.setContacts(Set.of(longest));
		applications.save(application);
		entityManager.flush();
		entityManager.clear();

		assertThat(applications.findById(application.getId()))
				.hasValueSatisfying(stored -> assertThat(stored)
						.returns(longest, ApplicationInformationEntity::getClientName)
						.returns(longest, ApplicationInformationEntity::getSoftwareId)
						.returns(longest, ApplicationInformationEntity::getThirdPartyApplicationDescription)
						.returns(Set.of(longest), a -> Set.copyOf(a.getScope()))
						.returns(Set.of(longest), a -> Set.copyOf(a.getContacts())));
	}

	/**
	 * A {@code client_id} is compared exactly, as in Java: one that differs only in case is another client, found by no
	 * lookup, its Authorizations included, and it can be recorded beside the first; a trailing space counts too.
	 */
	public static void verifyClientIdIsCaseSensitive(ApplicationInformationRepository applications,
													 AuthorizationRepository authorizations,
													 TestEntityManager entityManager) {
		String lower = "case-" + UUID.randomUUID();
		String upper = lower.toUpperCase(Locale.ROOT);
		ApplicationInformationEntity first = TestDataBuilders.createValidApplicationInformation();
		first.setClientId(lower);
		UUID ofFirst = authorization(authorizations, applications.save(first), null, SCOPE,
				AuthorizationEntity.STATUS_ACTIVE);
		entityManager.flush();
		entityManager.clear();

		assertThat(applications.existsByClientId(upper)).isFalse();
		assertThat(applications.findByClientId(upper)).isEmpty();
		assertThat(applications.findByClientId(lower + " ")).isEmpty();
		assertThat(applications.findWithLockByClientId(upper)).isEmpty();
		assertThat(authorizations.findAllByApplicationClientId(upper, Pageable.unpaged())).isEmpty();
		assertThat(authorizations.findAllByApplicationClientId(lower, Pageable.unpaged()))
				.extracting(AuthorizationEntity::getId).containsExactly(ofFirst);

		ApplicationInformationEntity second = TestDataBuilders.createValidApplicationInformation();
		second.setClientId(upper);
		applications.save(second);
		entityManager.flush();
		entityManager.clear();

		assertThat(applications.findByClientId(lower)).get()
				.returns(first.getId(), ApplicationInformationEntity::getId);
		assertThat(applications.findByClientId(upper)).get()
				.returns(second.getId(), ApplicationInformationEntity::getId);
	}

	/**
	 * Encryption at rest (#251): with {@code espi.field.encryption.key} set (the container profiles), the stored
	 * {@code client_secret}, {@code registration_access_token} and {@code access_token} are neither the plaintext nor
	 * contain it, and the entities read back equal. Run only where the profile has the key: the H2 repository tests
	 * have none.
	 */
	public static void verifyEncryptedAtRest(ApplicationInformationRepository applications,
											 AuthorizationRepository authorizations, TestEntityManager entityManager) {
		String unique = UUID.randomUUID().toString();
		String clientSecret = "client-secret-" + unique;
		String registrationToken = "registration-token-" + unique;
		String accessToken = "access-token-" + unique;
		ApplicationInformationEntity application = TestDataBuilders.createValidApplicationInformation();
		application.setClientSecret(clientSecret);
		application.setRegistrationAccessToken(registrationToken);
		applications.save(application);
		AuthorizationEntity authorization = TestDataBuilders.createValidAuthorization();
		authorization.setAccessToken(accessToken);
		authorization.setCorrelationId("encrypted-" + unique);
		authorizations.save(authorization);
		entityManager.flush();
		entityManager.clear();

		Object[] applicationRow = (Object[]) entityManager.getEntityManager()
				.createNativeQuery("SELECT client_secret, registration_access_token FROM application_information"
						+ " WHERE client_id = ?1")
				.setParameter(1, application.getClientId()).getSingleResult();
		Object storedToken = entityManager.getEntityManager()
				.createNativeQuery("SELECT access_token FROM authorizations WHERE correlation_id = ?1")
				.setParameter(1, authorization.getCorrelationId()).getSingleResult();

		assertThat(applicationRow).hasSize(2).allSatisfy(value -> assertThat(value.toString())
				.isNotBlank().doesNotContain(unique));
		assertThat(storedToken.toString()).isNotBlank().doesNotContain(unique);
		assertThat(applications.findById(application.getId()))
				.hasValueSatisfying(stored -> assertThat(stored)
						.returns(clientSecret, ApplicationInformationEntity::getClientSecret)
						.returns(registrationToken, ApplicationInformationEntity::getRegistrationAccessToken));
		assertThat(authorizations.findById(authorization.getId()))
				.hasValueSatisfying(stored -> assertThat(stored)
						.returns(accessToken, AuthorizationEntity::getAccessToken));
	}

	private static UUID authorization(AuthorizationRepository authorizations, ApplicationInformationEntity application,
									  RetailCustomerEntity customer, String scope, String status) {
		AuthorizationEntity authorization = TestDataBuilders.createValidAuthorization();
		authorization.setApplicationInformation(application);
		authorization.setRetailCustomer(customer);
		authorization.setScope(scope);
		authorization.setStatus(status);
		return authorizations.save(authorization).getId();
	}
}
