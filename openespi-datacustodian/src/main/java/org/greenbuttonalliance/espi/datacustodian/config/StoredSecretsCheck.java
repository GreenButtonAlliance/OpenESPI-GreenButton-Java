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

package org.greenbuttonalliance.espi.datacustodian.config;

import org.greenbuttonalliance.espi.common.utils.encryption.FieldEncryptionConverter;
import org.greenbuttonalliance.espi.common.utils.encryption.FieldEncryptionKey;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Stream;

/**
 * Refuses to start when {@code espi.field.encryption.key} is a valid key but not the one the stored secrets were
 * encrypted with (#455). Otherwise every Third Party's read would fail, and new secrets would be stored under a
 * second key.
 *
 * <p>It reads a few stored client secrets and registration access tokens, and refuses only when there are some and
 * none can be decrypted: one damaged value must not stop the Data Custodian. Runs once every bean exists, so after
 * Flyway, and before the web server accepts requests. The message names the setting, never a value.</p>
 */
@Component
public class StoredSecretsCheck implements SmartInitializingSingleton {

	private static final int SAMPLES_PER_COLUMN = 5;

	private final JdbcClient jdbcClient;
	private final FieldEncryptionConverter converter;

	public StoredSecretsCheck(JdbcClient jdbcClient, FieldEncryptionConverter converter) {
		this.jdbcClient = jdbcClient;
		this.converter = converter;
	}

	@Override
	public void afterSingletonsInstantiated() {
		// Plain SQL: read through JPA, the first undecryptable value would fail the query
		List<String> stored = Stream.concat(
				samples("SELECT client_secret FROM application_information WHERE client_secret <> ''"),
				samples("SELECT registration_access_token FROM application_information"
						+ " WHERE registration_access_token <> ''")).toList();
		if (!stored.isEmpty() && stored.stream().noneMatch(this::isReadable)) {
			throw new IllegalStateException(FieldEncryptionKey.PROPERTY + " cannot decrypt the secrets"
					+ " stored in the database: it is not the key they were encrypted with (set "
					+ FieldEncryptionKey.ENV_VAR + " to that key)");
		}
	}

	private Stream<String> samples(String sql) {
		return jdbcClient.sql(sql).withMaxRows(SAMPLES_PER_COLUMN).query(String.class).list().stream();
	}

	private boolean isReadable(String stored) {
		try {
			converter.convertToEntityAttribute(stored);
			return true;
		}
		catch (IllegalStateException e) {
			return false;
		}
	}
}
