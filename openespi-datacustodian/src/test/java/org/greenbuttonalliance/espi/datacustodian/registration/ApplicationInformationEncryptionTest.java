/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.registration;

import jakarta.persistence.EntityManager;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_ID;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_SECRET;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.TOKEN;

/**
 * #251: with {@code espi.field.encryption.key} set (the {@code test} profile has the dev key), a Third Party's client
 * secret and registration access token, and an Authorization's access token, are stored encrypted and read back
 * equal. The same check runs on MySQL and PostgreSQL in openespi-common ({@code RegistrationScenario}).
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("Secrets are encrypted at rest (#251)")
class ApplicationInformationEncryptionTest {

	private static final String ACCESS_TOKEN = "example-access-token-not-for-deployment";
	private static final String GRANT_KEY = "a4b3f4c5-2f4b-5a52-9c3e-1e5a4a6bb1f0";

	@Autowired private ApplicationRegistrationService registration;
	@Autowired private ApplicationInformationRepository applications;
	@Autowired private AuthorizationRepository authorizations;
	@Autowired private CustodianIdGenerator ids;
	@Autowired private EntityManager entityManager;
	@Autowired private JdbcTemplate jdbcTemplate;

	@Test
	@DisplayName("client_secret, registration_access_token and access_token are not stored as plaintext")
	void storesNoPlaintext() {
		UUID applicationId = save();

		assertThat(jdbcTemplate.queryForMap(
				"SELECT client_secret, registration_access_token FROM application_information WHERE id = ?",
				applicationId.toString()).values())
				.hasSize(2)
				.allSatisfy(stored -> assertThat(stored.toString()).isNotBlank()
						.doesNotContain(CLIENT_SECRET, TOKEN, "example"));
		assertThat(jdbcTemplate.queryForObject(
				"SELECT access_token FROM authorizations WHERE correlation_id = ?", String.class, GRANT_KEY))
				.isNotBlank()
				.doesNotContain(ACCESS_TOKEN, "example");
	}

	@Test
	@DisplayName("the entities read back the plaintext")
	void readsBackEqual() {
		UUID applicationId = save();

		assertThat(applications.findById(applicationId))
				.hasValueSatisfying(application -> assertThat(application)
						.returns(CLIENT_SECRET, ApplicationInformationEntity::getClientSecret)
						.returns(TOKEN, ApplicationInformationEntity::getRegistrationAccessToken));
		assertThat(authorizations.findById(ids.authorizationId(GRANT_KEY)))
				.hasValueSatisfying(authorization -> assertThat(authorization)
						.returns(ACCESS_TOKEN, AuthorizationEntity::getAccessToken));
	}

	/** Registers the example Third Party (secret and registration token) and stores one more Authorization. */
	private UUID save() {
		registration.register(RegistrationRequests.as(RegistrationRequests.application(),
				ApplicationInformationRequest.class));
		AuthorizationEntity authorization = new AuthorizationEntity(null, null, "FB=34_35");
		authorization.setId(ids.authorizationId(GRANT_KEY));
		authorization.setCorrelationId(GRANT_KEY);
		authorization.setAccessToken(ACCESS_TOKEN);
		authorization.setStatus(AuthorizationEntity.STATUS_ACTIVE);
		authorizations.save(authorization);
		entityManager.flush();
		entityManager.clear();
		return ids.applicationInformationId(CLIENT_ID);
	}
}
