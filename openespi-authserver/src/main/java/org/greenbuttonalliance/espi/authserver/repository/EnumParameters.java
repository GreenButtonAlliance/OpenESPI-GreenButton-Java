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

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;

import java.sql.DatabaseMetaData;
import java.util.Locale;
import java.util.Objects;

/**
 * The bind parameter for a column whose PostgreSQL type is an enum (#351). PostgreSQL refuses a text parameter for
 * an enum column, in a write and in a comparison, so there the text is cast to the enum type. MySQL's ENUM columns
 * and H2's text columns take the text as it is. The database is read once, when the caller is created, as
 * {@code AuthorizationPurgeService.jsonParameterFor} is (#344 review).
 */
public final class EnumParameters {

	/** PostgreSQL V2's type of {@code oauth2_registered_client.client_status}. */
	public static final String CLIENT_STATUS_TYPE = "client_status_type";

	/** PostgreSQL V2's type of {@code oauth2_registered_client.security_level}. */
	public static final String SECURITY_LEVEL_TYPE = "security_level_type";

	/** PostgreSQL V2's type of {@code espi_application_info.security_classification}. */
	public static final String SECURITY_CLASSIFICATION_TYPE = "security_classification_type";

	/** PostgreSQL V2's type of {@code espi_application_info.certification_status}. */
	public static final String CERTIFICATION_STATUS_TYPE = "certification_status_type";

	private final boolean postgres;

	private EnumParameters(boolean postgres) {
		this.postgres = postgres;
	}

	/** For the database with this product name ({@link DatabaseMetaData#getDatabaseProductName()}). */
	public static EnumParameters forDatabase(String databaseProductName) {
		String product = databaseProductName == null ? "" : databaseProductName.toLowerCase(Locale.ROOT);
		return new EnumParameters(product.contains("postgres"));
	}

	/**
	 * For the database {@code jdbcTemplate} uses.
	 *
	 * @throws IllegalStateException if the database product cannot be read
	 */
	public static EnumParameters forDatabase(JdbcTemplate jdbcTemplate) {
		try {
			return forDatabase(JdbcUtils.extractDatabaseMetaData(
					Objects.requireNonNull(jdbcTemplate.getDataSource(), "dataSource"),
					DatabaseMetaData::getDatabaseProductName));
		} catch (Exception e) {
			throw new IllegalStateException("Could not determine the database product for enum parameters", e);
		}
	}

	/**
	 * The parameter for a column of the PostgreSQL enum type {@code postgresType}: {@code CAST(? AS postgresType)} on
	 * PostgreSQL, {@code ?} elsewhere. Only the constants of this class are passed, never request text.
	 */
	public String of(String postgresType) {
		return postgres ? "CAST(? AS " + postgresType + ")" : "?";
	}
}
