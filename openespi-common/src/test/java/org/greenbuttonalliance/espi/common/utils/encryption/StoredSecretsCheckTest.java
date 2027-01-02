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

package org.greenbuttonalliance.espi.common.utils.encryption;

import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.test.BaseRepositoryTest;
import org.greenbuttonalliance.espi.common.test.TestDataBuilders;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

/** #455, #453: neither application starts with a field encryption key that reads none of its stored secrets. */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("StoredSecretsCheck: the configured key must read what is stored")
class StoredSecretsCheckTest extends BaseRepositoryTest {

	/** A throwaway key made for this test; not a deployment value. */
	private static final String OTHER_KEY = Base64.getEncoder().encodeToString(new byte[32]);

	/** More rows than the check looks at first. */
	private static final int ROWS = 12;

	@Autowired private DataSource dataSource;
	@Value("${espi.field.encryption.key}") private String key;

	private JdbcClient jdbcClient;

	@BeforeEach
	void emptyTables() {
		jdbcClient = JdbcClient.create(dataSource);
		jdbcClient.sql("UPDATE authorizations SET access_token = NULL, refresh_token = NULL, code = NULL").update();
		jdbcClient.sql("UPDATE application_information SET client_secret = NULL, registration_access_token = NULL")
				.update();
	}

	private static FieldEncryptionConverter converter(String key) {
		FieldEncryptionConverter converter = new FieldEncryptionConverter();
		ReflectionTestUtils.setField(converter, "encryptionKeyBase64", key);
		return converter;
	}

	private void check(String withKey) {
		new StoredSecretsCheck(jdbcClient, converter(withKey)).afterSingletonsInstantiated();
	}

	private void saveAuthorizations(int count) {
		for (int i = 0; i < count; i++) {
			AuthorizationEntity authorization = TestDataBuilders.createValidAuthorization();
			authorization.setAccessToken(null);
			entityManager.persist(authorization);
		}
		entityManager.flush();
	}

	@ParameterizedTest
	@CsvSource({"authorizations, access_token", "authorizations, refresh_token", "authorizations, code",
			"application_information, client_secret", "application_information, registration_access_token"})
	@DisplayName("a secret in any encrypted column stops a wrong key and accepts the right one")
	void everyEncryptedColumnIsChecked(String table, String column) {
		saveAuthorizations(1);
		ApplicationInformationEntity application = TestDataBuilders.createValidApplicationInformation();
		application.setClientSecret(null);
		application.setRegistrationAccessToken(null);
		entityManager.persist(application);
		entityManager.flush();
		String stored = converter(key).convertToDatabaseColumn("a-stored-secret");
		jdbcClient.sql("UPDATE " + table + " SET " + column + " = ?").param(stored).update();

		assertThatCode(() -> check(key)).doesNotThrowAnyException();
		assertThatIllegalStateException()
				.isThrownBy(() -> check(OTHER_KEY))
				.withMessage("espi.field.encryption.key decrypts none of the secrets stored in the database:\n"
						+ "  " + table + "." + column + ": 1 stored, 0 readable, 1 look encrypted\n"
						+ "Likely cause: another key. Set ESPI_FIELD_ENCRYPTION_KEY to the key these values were"
						+ " encrypted with. If there are only a few, they may be damaged instead.\n"
						+ "See \"Field encryption key\" in README.md.");
	}

	@Test
	@DisplayName("values stored as readable text are counted as such, and the message holds none of them")
	void readableTextIsNamedAsTheCause() {
		saveAuthorizations(ROWS);
		// The second is valid Base64, but too short to be an encrypted value
		jdbcClient.sql("UPDATE authorizations SET access_token = 'a-readable-token', refresh_token = 'c2hvcnQ='").update();

		assertThatIllegalStateException()
				.isThrownBy(() -> check(key))
				.withMessageContaining("  authorizations.access_token: " + ROWS + " stored, 0 readable, 0 look encrypted\n"
						+ "  authorizations.refresh_token: " + ROWS + " stored, 0 readable, 0 look encrypted\n"
						+ "Likely cause: the values were stored as readable text or are damaged.")
				.withMessageNotContaining("application_information")
				.withMessageNotContaining("a-readable-token")
				.withMessageNotContaining("c2hvcnQ=");
	}

	@Test
	@DisplayName("encrypted values beside readable text are named as damaged or partly converted data")
	void aMixtureIsNamedAsTheCause() {
		saveAuthorizations(ROWS);
		String stored = converter(OTHER_KEY).convertToDatabaseColumn("a-stored-token");
		jdbcClient.sql("UPDATE authorizations SET access_token = ?, refresh_token = 'a-readable-token'")
				.param(stored).update();

		assertThatIllegalStateException()
				.isThrownBy(() -> check(key))
				.withMessageContaining("  authorizations.access_token: " + ROWS + " stored, 0 readable, " + ROWS
						+ " look encrypted\n"
						+ "  authorizations.refresh_token: " + ROWS + " stored, 0 readable, 0 look encrypted\n"
						+ "Likely cause: damaged or only partly encrypted data, or another key.")
				.withMessageNotContaining(stored);
	}

	@Test
	@DisplayName("the right key starts when the rows read first are unreadable and only the last one is readable")
	void oneReadableSecretAmongManyIsFound() {
		saveAuthorizations(ROWS);
		jdbcClient.sql("UPDATE authorizations SET access_token = 'stored as plaintext'").update();
		List<String> ids = jdbcClient.sql("SELECT id FROM authorizations WHERE access_token <> ''")
				.query(String.class).list();
		jdbcClient.sql("UPDATE authorizations SET access_token = ? WHERE id = ?")
				.params(converter(key).convertToDatabaseColumn("a-stored-token"), ids.getLast()).update();

		assertThat(ids).hasSizeGreaterThanOrEqualTo(ROWS);
		assertThatCode(() -> check(key)).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a refusal does not write a log line for each stored value")
	void aRefusalDoesNotFloodTheLog(CapturedOutput output) {
		saveAuthorizations(ROWS);
		jdbcClient.sql("UPDATE authorizations SET access_token = 'stored as plaintext'").update();

		assertThatIllegalStateException().isThrownBy(() -> check(key));
		assertThat(output.getAll()).doesNotContain("could not be decrypted").doesNotContain("stored as plaintext");
	}

	@Test
	@DisplayName("with nothing stored any key starts")
	void nothingStoredStarts() {
		saveAuthorizations(1);

		assertThatCode(() -> check(OTHER_KEY)).doesNotThrowAnyException();
	}
}
