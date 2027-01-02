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

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Stream;

/**
 * Refuses to start the Data Custodian (#455) or the Third Party (#453) when {@code espi.field.encryption.key} is a
 * valid key but reads none of the stored secrets. Otherwise every read of a stored secret would fail, and new ones
 * would be stored under a second key, after which no one key reads the whole table.
 *
 * <p>It looks at every column that {@link FieldEncryptionConverter} encrypts; an application that stores nothing in one
 * has nothing to check there. One readable value is enough to start, so a damaged value does not stop the application
 * while another is readable. A few values are tried first, and the rest only when none of those is readable. When the
 * only stored values are damaged, the key cannot be told from a wrong one, and the application does not start.</p>
 *
 * <p>Runs once every bean exists, so after Flyway, and before the web server accepts requests. The message names the
 * setting, never a value.</p>
 */
@Component
public class StoredSecretsCheck implements SmartInitializingSingleton {

	private static final int FIRST_SAMPLES_PER_COLUMN = 5;

	// Plain SQL: read through JPA, the first undecryptable value would fail the query
	private static final List<String> STORED_SECRETS = List.of(
			"SELECT client_secret FROM application_information WHERE client_secret <> ''",
			"SELECT registration_access_token FROM application_information WHERE registration_access_token <> ''",
			"SELECT access_token FROM authorizations WHERE access_token <> ''",
			"SELECT refresh_token FROM authorizations WHERE refresh_token <> ''",
			"SELECT code FROM authorizations WHERE code <> ''");

	private final JdbcClient jdbcClient;
	private final FieldEncryptionConverter converter;

	public StoredSecretsCheck(JdbcClient jdbcClient, FieldEncryptionConverter converter) {
		this.jdbcClient = jdbcClient;
		this.converter = converter;
	}

	@Override
	public void afterSingletonsInstantiated() {
		List<String> samples = STORED_SECRETS.stream().flatMap(this::firstSamples).toList();
		if (samples.isEmpty() || samples.stream().anyMatch(converter::canDecrypt)
				|| STORED_SECRETS.stream().anyMatch(this::holdsAReadableValue)) {
			return;
		}
		throw new IllegalStateException(FieldEncryptionKey.PROPERTY + " decrypts none of the secrets stored in the"
				+ " database: it is not the key they were encrypted with (set " + FieldEncryptionKey.ENV_VAR
				+ " to that key), or the stored values are damaged or were stored as readable text (see \"Field"
				+ " encryption key\" in README.md)");
	}

	private Stream<String> firstSamples(String sql) {
		return jdbcClient.sql(sql).withMaxRows(FIRST_SAMPLES_PER_COLUMN).query(String.class).list().stream();
	}

	private boolean holdsAReadableValue(String sql) {
		// Holds a connection until closed; stops at the first readable value
		try (Stream<String> stored = jdbcClient.sql(sql).query(String.class).stream()) {
			return stored.anyMatch(converter::canDecrypt);
		}
	}
}
