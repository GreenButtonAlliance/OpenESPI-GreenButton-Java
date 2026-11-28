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
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Admin-only operations on the {@code oauth2_registered_client} table that are
 * not part of the {@link org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository}
 * interface — currently {@code findAll()} (for listing) and {@code deleteById()}
 * (for revocation). Used by {@code OAuthAdminController}.
 *
 * <p>Kept narrow on purpose: the standard {@code RegisteredClientRepository}
 * (Spring's stock {@code JdbcRegisteredClientRepository}) handles save / find,
 * and any operation that touches OAuth2 client state should go through that
 * abstraction. This DAO only exposes the small set of read-all / delete-by-id
 * operations the admin UI needs.
 */
@Repository
public class RegisteredClientAdminDao {

    private static final String CLIENT_ID_COLUMN = "client_id";
    private static final String ID_COLUMN = "id";

    private static final String FIND_ALL_CLIENT_IDS_SQL =
            "SELECT " + CLIENT_ID_COLUMN + " FROM oauth2_registered_client ORDER BY " + CLIENT_ID_COLUMN;

    static final String LOCK_BY_ID_SQL =
            "SELECT " + ID_COLUMN + " FROM oauth2_registered_client WHERE " + ID_COLUMN + " = ? FOR UPDATE";

    static final String DELETE_AUTHORIZATIONS_SQL =
            "DELETE FROM oauth2_authorization WHERE registered_client_id = ?";

    static final String DELETE_BY_ID_SQL =
            "DELETE FROM oauth2_registered_client WHERE " + ID_COLUMN + " = ?";

    /** What {@link #deleteById} removed: the client rows (0 or 1) and the authorizations (its grants). */
    public record Deleted(int clients, int authorizations) {
    }

    private final JdbcTemplate jdbcTemplate;

    public RegisteredClientAdminDao(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Returns all registered client_id values, alphabetically ordered.
     * Callers should resolve each through {@code RegisteredClientRepository.findByClientId(...)}
     * to get the full {@code RegisteredClient} — that path goes through Spring's
     * tested deserialization and avoids the row-mapping bugs we hit with the
     * earlier custom repo.
     */
    public List<String> findAllClientIds() {
        return jdbcTemplate.queryForList(FIND_ALL_CLIENT_IDS_SQL, String.class);
    }

    /**
     * Deletes a registered client by its primary-key {@code id} (not its OAuth2 {@code client_id}). The
     * database deletes every row that refers to it (V11 {@code cascade_client_deletes}, #344 review): its
     * authorizations, so its tokens no longer work, its consents and ESPI application info, and on MySQL and
     * PostgreSQL its consent details and metrics.
     *
     * <p>In one transaction: (1) the client row is locked, and if there is none (deleted meanwhile) nothing
     * else runs; (2) its authorizations are deleted explicitly, and the rows deleted are the audit record's
     * count; (3) the client row is deleted, and the cascade removes the rest. On MySQL and PostgreSQL a new
     * authorization's foreign-key check waits on the client row's lock, so no token issued during the delete
     * is missed by the count or outlives the client. H2 (test and local only) takes no such lock, so there
     * a token issued between steps 2 and 3 is removed by the cascade but not counted. Step 2 can meet
     * the purge job on the same rows, as the cascade alone would: the database then cancels one
     * of the two, and the delete can be retried (#344 review).
     */
    @Transactional
    public Deleted deleteById(String id) {
        if (jdbcTemplate.queryForList(LOCK_BY_ID_SQL, String.class, id).isEmpty()) {
            return new Deleted(0, 0);
        }
        int authorizations = jdbcTemplate.update(DELETE_AUTHORIZATIONS_SQL, id);
        return new Deleted(jdbcTemplate.update(DELETE_BY_ID_SQL, id), authorizations);
    }
}
