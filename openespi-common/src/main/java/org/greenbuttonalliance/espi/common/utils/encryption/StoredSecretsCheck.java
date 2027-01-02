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

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Refuses to start the Data Custodian (#455) or the Third Party (#453) when {@code espi.field.encryption.key} is a
 * valid key but reads none of the stored secrets. Otherwise every read of a stored secret would fail, and new ones
 * would be stored under a second key, after which no one key reads the whole table.
 *
 * <p>It looks at every column that {@link FieldEncryptionConverter} encrypts; an application that stores nothing in one
 * has nothing to check there. One readable value is enough to start, so a damaged value does not stop the application
 * while another is readable. A few values are tried first, and all of them only when none of those is readable. When
 * the only stored values are damaged, the key cannot be told from a wrong one, and the application does not start.</p>
 *
 * <p>The message says, for each column, how many values are stored and how many look encrypted, and the likely cause.
 * It holds column names and counts, never a value or the key.</p>
 *
 * <p>Runs once every bean exists, so after Flyway, and before the web server accepts requests.</p>
 */
@Component
public class StoredSecretsCheck implements SmartInitializingSingleton {

	private static final int FIRST_SAMPLES_PER_COLUMN = 5;

	private static final List<Column> ENCRYPTED_COLUMNS = List.of(
			new Column("application_information", "client_secret"),
			new Column("application_information", "registration_access_token"),
			new Column("authorizations", "access_token"),
			new Column("authorizations", "refresh_token"),
			new Column("authorizations", "code"));

	private final JdbcClient jdbcClient;
	private final FieldEncryptionConverter converter;

	public StoredSecretsCheck(JdbcClient jdbcClient, FieldEncryptionConverter converter) {
		this.jdbcClient = jdbcClient;
		this.converter = converter;
	}

	@Override
	public void afterSingletonsInstantiated() {
		List<String> samples = ENCRYPTED_COLUMNS.stream().flatMap(this::firstSamples).toList();
		if (samples.isEmpty() || samples.stream().anyMatch(converter::canDecrypt)) {
			return;
		}
		List<Tally> tallies = new ArrayList<>();
		for (Column column : ENCRYPTED_COLUMNS) {
			Tally tally = tally(column);
			if (tally.readable()) {
				return;
			}
			if (tally.stored() > 0) {
				tallies.add(tally);
			}
		}
		throw new IllegalStateException(refusal(tallies));
	}

	private Stream<String> firstSamples(Column column) {
		return jdbcClient.sql(column.select()).withMaxRows(FIRST_SAMPLES_PER_COLUMN).query(String.class).list().stream();
	}

	/** Counts the column's values up to the first readable one. */
	private Tally tally(Column column) {
		int stored = 0;
		int looksEncrypted = 0;
		// Holds a connection until closed
		try (Stream<String> values = jdbcClient.sql(column.select()).query(String.class).stream()) {
			for (Iterator<String> it = values.iterator(); it.hasNext();) {
				String value = it.next();
				if (converter.canDecrypt(value)) {
					return new Tally(column, stored, looksEncrypted, true);
				}
				stored++;
				if (FieldEncryptionConverter.looksEncrypted(value)) {
					looksEncrypted++;
				}
			}
		}
		return new Tally(column, stored, looksEncrypted, false);
	}

	private static String refusal(List<Tally> tallies) {
		return FieldEncryptionKey.PROPERTY + " decrypts none of the secrets stored in the database:\n"
				+ tallies.stream().map(tally -> "  " + tally.column().table() + "." + tally.column().name() + ": "
						+ tally.stored() + " stored, 0 readable, " + tally.looksEncrypted() + " look encrypted\n")
						.collect(Collectors.joining())
				+ "Likely cause: " + likelyCause(tallies) + "\nSee \"Field encryption key\" in README.md.";
	}

	private static String likelyCause(List<Tally> tallies) {
		if (tallies.stream().allMatch(tally -> tally.looksEncrypted() == tally.stored())) {
			return "another key. Set " + FieldEncryptionKey.ENV_VAR + " to the key these values were encrypted with."
					+ " If there are only a few, they may be damaged instead.";
		}
		if (tallies.stream().allMatch(tally -> tally.looksEncrypted() == 0)) {
			return "the values were stored as readable text or are damaged.";
		}
		return "damaged or only partly encrypted data, or another key.";
	}

	private record Column(String table, String name) {

		/** Plain SQL: read through JPA, the first undecryptable value would fail the query. */
		String select() {
			return "SELECT " + name + " FROM " + table + " WHERE " + name + " <> ''";
		}
	}

	private record Tally(Column column, int stored, int looksEncrypted, boolean readable) {
	}
}
