/*
 *
 *    Copyright (c) 2018-2026 Green Button Alliance, Inc.
 *
 *    Portions (c) 2013-2018 EnergyOS.org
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

package org.greenbuttonalliance.espi.authserver.repository;

import org.greenbuttonalliance.espi.authserver.registration.EspiRegistrationMetadata;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;

/**
 * A self-registered client's ESPI metadata in {@code espi_application_info} (#251), a row the admin API
 * ({@link RegisteredClientAdminDao}) also writes. The three codes are stored as their digits in the
 * {@code VARCHAR} columns the admin API's application type already uses, so they read back as integers on H2, MySQL
 * and PostgreSQL alike; a value that is not digits (the admin API's {@code WEB}) reads back as null. Contacts are a
 * JSON array in {@code contacts}. Nothing written here is logged.
 */
@Repository
public class RegistrationMetadataDao {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
	};

	static final String INSERT_SQL = "INSERT INTO espi_application_info (client_id, client_name, software_id,"
			+ " software_version, third_party_notify_uri, client_uri, logo_uri, tos_uri, policy_uri, contacts,"
			+ " third_party_application_description, third_party_application_status, third_party_application_type,"
			+ " third_party_application_use, third_party_phone, third_party_user_portal_screen_uri)"
			+ " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

	static final String FIND_SQL = "SELECT client_name, software_id, software_version, third_party_notify_uri,"
			+ " client_uri, logo_uri, tos_uri, policy_uri, contacts, third_party_application_description,"
			+ " third_party_application_status, third_party_application_type, third_party_application_use,"
			+ " third_party_phone, third_party_user_portal_screen_uri FROM espi_application_info WHERE client_id = ?";

	private final JdbcTemplate jdbcTemplate;

	public RegistrationMetadataDao(JdbcTemplate jdbcTemplate) {
		this.jdbcTemplate = jdbcTemplate;
	}

	/**
	 * Stores the metadata of a client already saved. Must run in the registration's transaction.
	 *
	 * @throws org.springframework.dao.DuplicateKeyException if the client already has a row
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void insert(String clientId, EspiRegistrationMetadata metadata) {
		jdbcTemplate.update(INSERT_SQL, clientId, metadata.clientName(), metadata.softwareId(),
				metadata.softwareVersion(), metadata.thirdPartyNotifyUri(), metadata.clientUri(), metadata.logoUri(),
				metadata.tosUri(), metadata.policyUri(), contactsJson(metadata.contacts()),
				metadata.applicationDescription(), digits(metadata.applicationStatus()),
				digits(metadata.applicationType()), digits(metadata.applicationUse()), metadata.phone(),
				metadata.userPortalScreenUri());
	}

	/** The client's metadata, or empty if it has no application info row. */
	public Optional<EspiRegistrationMetadata> find(String clientId) {
		return jdbcTemplate.query(FIND_SQL, (rs, row) -> new EspiRegistrationMetadata(rs.getString(1),
				rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
				rs.getString(7), rs.getString(8), contacts(rs.getString(9)), rs.getString(10),
				integer(rs.getString(11)), integer(rs.getString(12)), integer(rs.getString(13)),
				rs.getString(14), rs.getString(15)), clientId).stream().findFirst();
	}

	private static String digits(Integer code) {
		return code == null ? null : code.toString();
	}

	private static Integer integer(String digits) {
		try {
			return digits == null ? null : Integer.valueOf(digits);
		}
		catch (NumberFormatException e) {
			return null;
		}
	}

	private static String contactsJson(List<String> contacts) {
		return contacts.isEmpty() ? null : JSON.writeValueAsString(contacts);
	}

	private static List<String> contacts(String json) {
		if (json == null) {
			return List.of();
		}
		try {
			return JSON.readValue(json, STRINGS);
		}
		catch (JacksonException e) {
			// the stored text is not quoted: it is the client's own
			throw new IllegalStateException("espi_application_info.contacts is not a JSON array of strings", e);
		}
	}
}
