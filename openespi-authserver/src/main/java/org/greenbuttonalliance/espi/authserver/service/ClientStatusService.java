/*
 * Copyright 2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.authserver.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Service;

import java.sql.DatabaseMetaData;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Whether a registered client may use the Authorization Server now (#345): its {@code client_status}, set through
 * {@code PUT /api/v1/oauth2/clients/{clientId}/status}, is {@code active}, and its {@code locked_until}, if set, has
 * passed. Read from the database on every call, so a suspension, a reactivation and the end of a lock take effect
 * on the next request.
 *
 * <p>Asked at client authentication (the token, introspection and revocation endpoints), at the authorization
 * endpoint, and when a token is introspected. A client with no row is not active. A NULL {@code client_status}
 * means the column default, {@code active}. A {@code suspended} client is not active until it is set active again or,
 * if it was suspended with {@code lock_duration_minutes}, until its {@code locked_until} passes. A {@code revoked}
 * client is not active until it is set active again. A database error is not caught: the request fails rather than
 * letting the client through.</p>
 */
@Service
public class ClientStatusService {

	public static final String ACTIVE = "active";

	public static final String SUSPENDED = "suspended";

	static final String BY_CLIENT_ID_SQL =
			"SELECT client_status, locked_until FROM oauth2_registered_client WHERE client_id = ?";

	static final String BY_ID_SQL =
			"SELECT client_status, locked_until FROM oauth2_registered_client WHERE id = ?";

	private final JdbcTemplate jdbcTemplate;
	private final Clock clock;

	@Autowired
	public ClientStatusService(JdbcTemplate jdbcTemplate, ObjectProvider<Clock> clock) {
		this(jdbcTemplate, clock.getIfAvailable(Clock::systemUTC));
	}

	public ClientStatusService(JdbcTemplate jdbcTemplate, Clock clock) {
		this.jdbcTemplate = jdbcTemplate;
		this.clock = clock;
	}

	/** By the OAuth2 {@code client_id}. */
	public boolean isActiveClientId(String clientId) {
		return isActive(BY_CLIENT_ID_SQL, clientId);
	}

	/** By the primary-key {@code id} ({@code RegisteredClient.getId()}, an authorization's registered client id). */
	public boolean isActiveId(String id) {
		return isActive(BY_ID_SQL, id);
	}

	private boolean isActive(String sql, String key) {
		if (key == null) {
			return false;
		}
		List<Boolean> rows = jdbcTemplate.query(sql,
				(rs, rowNum) -> allows(rs.getString("client_status"), rs.getTimestamp("locked_until")), key);
		return rows.size() == 1 && rows.getFirst();
	}

	private boolean allows(String status, Timestamp lockedUntil) {
		boolean lockRunning = lockedUntil != null && lockedUntil.toInstant().isAfter(clock.instant());
		if (status == null || ACTIVE.equals(status)) {
			return !lockRunning;
		}
		// A suspension with lock_duration_minutes ends when its lock does (#345 review); one without stays until
		// the client is set active again. A revocation never ends on its own.
		return SUSPENDED.equals(status) && lockedUntil != null && !lockRunning;
	}

	/**
	 * The parameter that writes {@code client_status} on the database {@code jdbcTemplate} uses. Read once, when the
	 * caller is created, as {@code AuthorizationPurgeService.jsonParameterFor} is (#344 review).
	 *
	 * @throws IllegalStateException if the database product cannot be read
	 */
	public static String statusParameterFor(JdbcTemplate jdbcTemplate) {
		try {
			return statusParameterFor(JdbcUtils.extractDatabaseMetaData(
					Objects.requireNonNull(jdbcTemplate.getDataSource(), "dataSource"),
					DatabaseMetaData::getDatabaseProductName));
		} catch (Exception e) {
			throw new IllegalStateException("Could not determine the database product for client_status", e);
		}
	}

	/**
	 * PostgreSQL's {@code client_status} is the enum type {@code client_status_type} (V2), which refuses a text
	 * parameter, so the text is cast to it (#345). MySQL's ENUM and H2's text column take the text as it is.
	 */
	public static String statusParameterFor(String databaseProductName) {
		String product = databaseProductName == null ? "" : databaseProductName.toLowerCase(Locale.ROOT);
		return product.contains("postgres") ? "CAST(? AS client_status_type)" : "?";
	}
}
