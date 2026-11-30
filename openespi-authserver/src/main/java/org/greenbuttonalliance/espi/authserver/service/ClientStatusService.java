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
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Whether a registered client may use the Authorization Server now (#345): the {@linkplain #statusInForce status in
 * force} of its {@code client_status} and {@code locked_until}, set through
 * {@code PUT /api/v1/oauth2/clients/{clientId}/status}, is {@code active}. Read from the database on every call, so
 * a suspension, a reactivation and the end of a lock take effect on the next request.
 *
 * <p>Asked at client authentication (the token, introspection and revocation endpoints), at the authorization
 * endpoint, and when a token is introspected. A client with no row is not active. A NULL {@code client_status}
 * means the column default, {@code active}. A stored {@code suspended} or {@code revoked} client is not active until
 * it is set active again. A database error is not caught: the request fails rather than letting the client
 * through.</p>
 *
 * <p>The two columns (#345 review): {@code client_status} is what only an administrator's status change ends, and
 * {@code locked_until} is a lock that ends on its own. A lock only ever restricts: it suspends an {@code active}
 * client while it runs and never ends a stored {@code suspended} or {@code revoked} status. A suspension with
 * {@code lock_duration_minutes} is therefore stored as {@code active} with a lock, and a suspension without it as
 * {@code suspended} with none. An administrator's status change is the audited act that sets the state, so it
 * replaces whatever was there before, as setting a client {@code active} does. Nothing else that writes
 * {@code locked_until} can let a client in: anything else that sets a lock, such as a failure lockout (#353), may
 * only extend one, never shorten it, and never writes {@code client_status}.</p>
 */
@Service
public class ClientStatusService {

	public static final String ACTIVE = "active";

	public static final String SUSPENDED = "suspended";

	public static final String REVOKED = "revoked";

	/**
	 * {@link #statusInForce} as SQL over the table alias {@code c}, with one parameter, the current time, for the
	 * client list and its {@code status} filter (#345 review). Every branch is a text literal, so on PostgreSQL the
	 * result is text, which a text parameter can be compared with. {@code ClientStatusServiceTest} checks that it
	 * agrees with {@link #statusInForce}.
	 */
	public static final String STATUS_IN_FORCE_SQL = "(CASE"
			+ " WHEN c.client_status IS NOT NULL AND c.client_status NOT IN ('active', 'suspended') THEN 'revoked'"
			+ " WHEN c.client_status = 'suspended' OR c.locked_until > ? THEN 'suspended'"
			+ " ELSE 'active' END)";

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
		return ACTIVE.equals(statusInForce(status, lockedUntil, now()));
	}

	/** The time the status in force is decided at; client management reports and sets locks by it (#345 review). */
	public Instant now() {
		return clock.instant();
	}

	/**
	 * The status a client has at {@code now}, as the Authorization Server applies it and client management reports
	 * it (#345 review):
	 * <ul>
	 *   <li>{@code revoked} for a stored {@code revoked}, or any stored value other than {@code active} or
	 *       {@code suspended}, until the client is set active again; it never ends on its own;</li>
	 *   <li>{@code suspended} for a stored {@code suspended}, whatever its lock, until the client is set active
	 *       again; or while {@code locked_until} is in the future (a timed suspension, stored as {@code active});</li>
	 *   <li>otherwise {@code active}: the stored status is {@code active} (or NULL, the column default) with no lock
	 *       running.</li>
	 * </ul>
	 */
	public static String statusInForce(String status, Timestamp lockedUntil, Instant now) {
		if (status != null && !ACTIVE.equals(status) && !SUSPENDED.equals(status)) {
			return REVOKED;
		}
		if (SUSPENDED.equals(status) || lockedUntil != null && lockedUntil.toInstant().isAfter(now)) {
			return SUSPENDED;
		}
		return ACTIVE;
	}

	/**
	 * The lock that decides the status at {@code now}, as client management reports it (#345 review): a lock still
	 * running on a client stored {@code active} (or NULL), which ends the suspension when it passes. A lock on a
	 * stored {@code suspended} or {@code revoked}, or one that has passed, decides nothing, so it is not reported.
	 *
	 * @return {@code lockedUntil}, or null when it does not decide the status
	 */
	public static Timestamp lockInForce(String status, Timestamp lockedUntil, Instant now) {
		boolean storedActive = status == null || ACTIVE.equals(status);
		return storedActive && lockedUntil != null && lockedUntil.toInstant().isAfter(now) ? lockedUntil : null;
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
