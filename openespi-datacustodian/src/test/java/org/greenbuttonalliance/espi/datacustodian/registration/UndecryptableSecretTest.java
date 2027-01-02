/*
 * Copyright (c) 2027 Green Button Alliance, Inc.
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
import org.assertj.core.util.Throwables;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.utils.encryption.FieldEncryptionConverter;
import org.greenbuttonalliance.espi.common.utils.encryption.StoredSecretsCheck;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_ID;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_SECRET;

/**
 * #455: a stored secret that the configured key cannot decrypt never reaches a Third Party as if it were the secret.
 * The read fails, and the Data Custodian does not start when its key reads none of the stored secrets.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("A stored secret that cannot be decrypted is refused (#455)")
class UndecryptableSecretTest {

	/** A throwaway key made for this test; not a deployment value. */
	private static final String OTHER_KEY = Base64.getEncoder().encodeToString(new byte[32]);

	@Autowired private ApplicationRegistrationService registration;
	@Autowired private ApplicationInformationRepository applications;
	@Autowired private CustodianIdGenerator ids;
	@Autowired private EntityManager entityManager;
	@Autowired private JdbcClient jdbcClient;
	@Autowired private FieldEncryptionConverter converter;

	private UUID applicationId;

	@BeforeEach
	void register() {
		registration.register(RegistrationRequests.as(RegistrationRequests.application(),
				ApplicationInformationRequest.class));
		applicationId = ids.applicationInformationId(CLIENT_ID);
		entityManager.flush();
		entityManager.clear();
	}

	private static FieldEncryptionConverter converterWithAnotherKey() {
		FieldEncryptionConverter other = new FieldEncryptionConverter();
		ReflectionTestUtils.setField(other, "encryptionKeyBase64", OTHER_KEY);
		return other;
	}

	private void store(String column, String value) {
		jdbcClient.sql("UPDATE application_information SET " + column + " = ? WHERE id = ?")
				.params(value, applicationId.toString()).update();
	}

	@ParameterizedTest
	@ValueSource(strings = {"client_secret", "registration_access_token"})
	@DisplayName("reading the ApplicationInformation fails, and no message holds the stored text")
	void theReadFails(String column) {
		String stored = converterWithAnotherKey().convertToDatabaseColumn(CLIENT_SECRET);
		store(column, stored);

		assertThatThrownBy(() -> applications.findById(applicationId))
				.isInstanceOf(DataAccessException.class)
				.hasStackTraceContaining("A stored field could not be decrypted with espi.field.encryption.key")
				.satisfies(e -> assertThat(Throwables.getStackTrace(e)).doesNotContain(stored));
	}

	@Test
	@DisplayName("the startup check passes with the key that stored the secrets")
	void theRightKeyStarts() {
		assertThatCode(() -> new StoredSecretsCheck(jdbcClient, converter).afterSingletonsInstantiated())
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("the startup check refuses a key that reads none of the stored secrets, naming the setting only")
	void anotherKeyDoesNotStart() {
		assertThatIllegalStateException()
				.isThrownBy(() -> new StoredSecretsCheck(jdbcClient, converterWithAnotherKey())
						.afterSingletonsInstantiated())
				.withMessageContaining("espi.field.encryption.key")
				.withMessageContaining("ESPI_FIELD_ENCRYPTION_KEY")
				.withMessageNotContaining(OTHER_KEY);
	}

	@Test
	@DisplayName("one damaged secret does not stop the Data Custodian from starting while another is readable")
	void oneDamagedSecretStillStarts() {
		store("client_secret", converterWithAnotherKey().convertToDatabaseColumn(CLIENT_SECRET));

		assertThatCode(() -> new StoredSecretsCheck(jdbcClient, converter).afterSingletonsInstantiated())
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("with no stored secret any key starts")
	void nothingStoredStarts() {
		jdbcClient.sql("UPDATE application_information SET client_secret = NULL, registration_access_token = ''")
				.update();

		assertThatCode(() -> new StoredSecretsCheck(jdbcClient, converterWithAnotherKey()).afterSingletonsInstantiated())
				.doesNotThrowAnyException();
	}
}
