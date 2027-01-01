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

import org.greenbuttonalliance.espi.authserver.grant.EspiGrantScopePolicy;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService;
import org.greenbuttonalliance.espi.authserver.grant.GrantContextEnrichingAuthorizationService.StoredAuthorizationLock;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocationReason;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocations;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The admin client API's writes to {@code oauth2_registered_client} and {@code espi_application_info} that are not
 * part of the {@link org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository}
 * interface (#344): the ESPI columns and application info, the status, the row lock, and deleting a client or its
 * authorizations. Used by {@code ClientAdminService} and {@code OAuth2ClientManagementController}, and by
 * {@code RegistrationTokenRenewal} (#251) for the client's lock and its registration access tokens.
 *
 * <p>Kept narrow on purpose: the standard {@code RegisteredClientRepository} (Spring's stock
 * {@code JdbcRegisteredClientRepository}) saves and finds the client itself.
 *
 * <p>{@link #deleteByClientId}, {@link #deleteAuthorizations} and {@link #deleteOtherRegistrationTokens} delete the
 * client's {@code oauth2_authorization} rows directly in SQL, not through {@code OAuth2AuthorizationService}. That is
 * safe only because the authorizations are kept in those database rows by the JDBC authorization service, with no cache
 * in front of it. A caching service or another authorization store would need the delete to go through it instead (#344
 * review). Before deleting, the first two queue the revocation at the Data Custodian of every customer grant they end,
 * in the same transaction (#429).
 *
 * <p>Every column written here exists on H2, MySQL and PostgreSQL (#351: H2 V13, and PostgreSQL V13 gives
 * {@code espi_application_info.uuid} a default). The columns that are enums on PostgreSQL are written through
 * {@link EnumParameters}.
 */
@Repository
public class RegisteredClientAdminDao {

    private static final Logger log = LoggerFactory.getLogger(RegisteredClientAdminDao.class);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String ID_COLUMN = "id";

    static final String LOCK_BY_CLIENT_ID_SQL =
            "SELECT " + ID_COLUMN + " FROM oauth2_registered_client WHERE client_id = ? FOR UPDATE";

    static final String RENAME_APPLICATION_INFO_SQL =
            "UPDATE espi_application_info SET client_name = ? WHERE client_id = ?";

    static final String SELECT_ATTRIBUTES_SQL =
            "SELECT id, attributes FROM oauth2_authorization WHERE registered_client_id = ?";

    static final String DELETE_AUTHORIZATIONS_SQL =
            "DELETE FROM oauth2_authorization WHERE registered_client_id = ?";

    static final String SELECT_OTHER_REGISTRATION_TOKENS_SQL =
            "SELECT id FROM oauth2_authorization WHERE registered_client_id = ? AND authorization_grant_type = ?"
                    + " AND authorized_scopes = ? AND id <> ? ORDER BY id";

    static final String DELETE_AUTHORIZATION_SQL = "DELETE FROM oauth2_authorization WHERE id = ?";

    static final String DELETE_BY_ID_SQL =
            "DELETE FROM oauth2_registered_client WHERE " + ID_COLUMN + " = ?";

    /** The ESPI version a client created through the admin API is recorded with. */
    static final String ESPI_VERSION = "4.0";

    /** What {@link #deleteByClientId} removed: the client rows (0 or 1) and the authorizations (its grants). */
    public record Deleted(int clients, int authorizations) {
    }

    /**
     * A new client's {@code espi_application_info} row (#351): only columns every database has. The description is
     * {@code third_party_application_description}, which H2, MySQL and PostgreSQL all have.
     */
    public record ApplicationInfo(String clientId, String clientName, String description,
                                  String authenticationMethod, String applicationType, String securityClassification,
                                  String certificationStatus, String businessCategory, String serviceTerritory) {
    }

    /**
     * A client's ESPI limits and security level. On create every value is given; on update a null value is left as
     * it is.
     */
    public record Compliance(String securityLevel, Integer rateLimitPerMinute, Integer maxConcurrentSessions) {
    }

    /** One of the client's authorizations as stored: its id and its serialized {@code attributes} (null if none). */
    record StoredAttributes(String id, String attributes) {
    }

    private final JdbcTemplate jdbcTemplate;
    private final GrantRevocations revocations;
    private final String insertApplicationInfoSql;
    private final String setCreatedSql;
    private final String securityLevelParameter;
    private final String updateStatusSql;

    @Autowired
    public RegisteredClientAdminDao(JdbcTemplate jdbcTemplate, GrantRevocations revocations) {
        this(jdbcTemplate, EnumParameters.forDatabase(jdbcTemplate), revocations);
    }

    public RegisteredClientAdminDao(JdbcTemplate jdbcTemplate, EnumParameters enums, GrantRevocations revocations) {
        this.jdbcTemplate = jdbcTemplate;
        this.revocations = revocations;
        this.insertApplicationInfoSql = "INSERT INTO espi_application_info"
                + " (client_id, client_name, third_party_application_description, token_endpoint_auth_method,"
                + " third_party_application_type, espi_version, security_classification, certification_status,"
                + " business_category, service_territory)"
                + " VALUES (?, ?, ?, ?, ?, ?, " + enums.of(EnumParameters.SECURITY_CLASSIFICATION_TYPE) + ", "
                + enums.of(EnumParameters.CERTIFICATION_STATUS_TYPE) + ", ?, ?)";
        this.setCreatedSql = "UPDATE oauth2_registered_client SET espi_version = ?, security_level = "
                + enums.of(EnumParameters.SECURITY_LEVEL_TYPE) + ", client_status = "
                + enums.of(EnumParameters.CLIENT_STATUS_TYPE)
                + ", rate_limit_per_minute = ?, max_concurrent_sessions = ?, created_by = ? WHERE client_id = ?";
        this.securityLevelParameter = enums.of(EnumParameters.SECURITY_LEVEL_TYPE);
        this.updateStatusSql = "UPDATE oauth2_registered_client SET client_status = "
                + enums.of(EnumParameters.CLIENT_STATUS_TYPE) + ", updated_by = ?, locked_until = ? WHERE client_id = ?";
    }

    /**
     * Locks the client's row until the transaction ends, so that no other administrator's update, token revocation
     * or delete of the same client runs meanwhile (#348, #349). Must run in the caller's transaction, and as its
     * <b>first</b> statement (#344 review): on MySQL (InnoDB, REPEATABLE READ) the first plain read of a
     * transaction fixes the snapshot every later plain read sees, so a client read before the lock would be read
     * again, after it, as it was before another administrator's committed change.
     *
     * @param clientId the OAuth2 {@code client_id}
     * @return the client's primary-key {@code id}, or empty if there is no such client
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<String> lockByClientId(String clientId) {
        return jdbcTemplate.queryForList(LOCK_BY_CLIENT_ID_SQL, String.class, clientId).stream().findFirst();
    }

    /**
     * Records a client's name in its ESPI application info as well (#344 review), so an update through the admin
     * API leaves the two the same. Must run in the transaction that updated the client. A client with no
     * application info (one not created through the admin API) changes nothing. The seeded default clients' names
     * are reset at startup in {@code oauth2_registered_client} only ({@code AuthorizationServerConfig.reconcile}),
     * so an admin rename of one of them can differ there after a restart.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void renameApplicationInfo(String clientId, String clientName) {
        jdbcTemplate.update(RENAME_APPLICATION_INFO_SQL, clientName, clientId);
    }

    /**
     * Deletes the client's authorizations, so that none of its access or refresh tokens works any longer (#349).
     * Must run in the caller's transaction, after {@link #lockByClientId}.
     *
     * @return how many authorizations were deleted
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int deleteAuthorizations(String id) {
        revokeCustomerGrants(id, GrantRevocationReason.CLIENT_TOKENS_REVOKED);
        return jdbcTemplate.update(DELETE_AUTHORIZATIONS_SQL, id);
    }

    /**
     * Whether the authorization is stored (#251). Its row stays locked until the transaction ends: an administrator
     * who revokes one token does not lock the client, and a later save would otherwise insert the removed row again.
     * Must run in the caller's transaction, after {@link #lockByClientId}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean authorizationExists(String id) {
        return StoredAuthorizationLock.jdbc(jdbcTemplate).lock(id);
    }

    /**
     * Deletes the client's registration access tokens but one (#251). None is a customer grant, so no revocation is
     * queued. Must run in the caller's transaction, after {@link #lockByClientId}.
     *
     * @param registeredClientId  the client's primary-key {@code id}
     * @param keepAuthorizationId the authorization of the token that stays
     * @return how many authorizations were deleted
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int deleteOtherRegistrationTokens(String registeredClientId, String keepAuthorizationId) {
        // Not one DELETE: MySQL locks every row a DELETE scans, other clients' tokens too, so two clients' renewals
        // would deadlock. A plain read locks nothing, and sees every token saved before the client was locked as long
        // as it is the transaction's first one.
        // In id order, as the purge job deletes, so that the two cannot deadlock.
        List<String> others = jdbcTemplate.queryForList(SELECT_OTHER_REGISTRATION_TOKENS_SQL, String.class,
                registeredClientId, AuthorizationGrantType.CLIENT_CREDENTIALS.getValue(),
                EspiGrantScopePolicy.REGISTRATION_RENEWAL_SCOPE, keepAuthorizationId);
        int deleted = 0;
        for (String id : others) {
            deleted += jdbcTemplate.update(DELETE_AUTHORIZATION_SQL, id);
        }
        return deleted;
    }

    /**
     * #429: queues, in the caller's transaction, the revocation at the Data Custodian of every customer grant among
     * the client's authorizations, before they are deleted. This delete bypasses {@code OAuth2AuthorizationService}
     * (see the class comment), so the correlation id is read here from the serialized {@code attributes}. A client
     * access token (no grant context) gets nothing; an {@code attributes} value that does not parse is logged by
     * authorization id and skipped, never failing the delete.
     *
     * <p>Deliberately, a row is queued even for a grant already ended at the AS (its refresh token already
     * invalidated, or its term ended but not yet purged), unless one is still pending for it: the DC answers a grant
     * it already revoked with {@code 204} and one it does not know with its fixed {@code 404}, and both delete the
     * row. Telling those grants apart here would add a rule that could only ever skip a revocation.</p>
     */
    private void revokeCustomerGrants(String id, GrantRevocationReason reason) {
        // Each row is parsed as it is read and only its correlation id is kept (about 100 bytes per customer grant),
        // never the serialized attributes text (1-3 KB per row). All are read before queueing: no insert runs while
        // the result set is open.
        List<Optional<String>> correlationIds = jdbcTemplate.query(SELECT_ATTRIBUTES_SQL,
                (rs, rowNum) -> customerGrantCorrelationId(
                        new StoredAttributes(rs.getString(ID_COLUMN), text(rs.getObject("attributes")))), id);
        for (Optional<String> correlationId : correlationIds) {
            correlationId.ifPresent(value -> revocations.revoke(value, reason));
        }
    }

    /** The column as text: a BLOB on H2 and MySQL, TEXT on PostgreSQL. */
    private static String text(Object value) throws SQLException {
        return switch (value) {
            case null -> null;
            case byte[] bytes -> new String(bytes, StandardCharsets.UTF_8);
            case Blob blob -> new String(blob.getBytes(1, Math.toIntExact(blob.length())), StandardCharsets.UTF_8);
            case Clob clob -> clob.getSubString(1, Math.toIntExact(clob.length()));
            default -> value.toString();
        };
    }

    private static Optional<String> customerGrantCorrelationId(StoredAttributes row) {
        if (row.attributes() == null) {
            return Optional.empty();
        }
        JsonNode attributes;
        try {
            attributes = JSON.readTree(row.attributes());
        }
        catch (JacksonException e) {
            log.warn("Authorization id={}: attributes do not parse; no grant revocation queued for it", row.id());
            return Optional.empty();
        }
        return GrantContextEnrichingAuthorizationService.customerGrantCorrelationId(
                stringAttribute(attributes, GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE),
                stringAttribute(attributes, GrantContextEnrichingAuthorizationService.ATTR_CORRELATION_ID));
    }

    private static String stringAttribute(JsonNode attributes, String name) {
        JsonNode value = attributes.path(name);
        return value.isString() ? value.asString() : null;
    }

    /** Records a new client's ESPI application info. Must run in the transaction that saved the client. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void insertApplicationInfo(ApplicationInfo info) {
        jdbcTemplate.update(insertApplicationInfoSql, info.clientId(), info.clientName(), info.description(),
                info.authenticationMethod(), info.applicationType(), ESPI_VERSION, info.securityClassification(),
                info.certificationStatus(), info.businessCategory(), info.serviceTerritory());
    }

    /**
     * Sets a new client's ESPI columns: version, security level, status {@code active}, limits and who created it.
     * Must run in the transaction that saved the client.
     *
     * @return the rows changed: 1, or 0 if the client is not there
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int setCreated(String clientId, Compliance compliance, String createdBy) {
        return jdbcTemplate.update(setCreatedSql, ESPI_VERSION, compliance.securityLevel(), "active",
                compliance.rateLimitPerMinute(), compliance.maxConcurrentSessions(), createdBy, clientId);
    }

    /**
     * Updates the ESPI columns given (a null value is left as it is) and who updated the client.
     *
     * @return the rows changed: 1, or 0 if the client is not there
     */
    public int updateCompliance(String clientId, Compliance compliance, String updatedBy) {
        List<String> set = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (compliance.securityLevel() != null) {
            set.add("security_level = " + securityLevelParameter);
            params.add(compliance.securityLevel());
        }
        if (compliance.rateLimitPerMinute() != null) {
            set.add("rate_limit_per_minute = ?");
            params.add(compliance.rateLimitPerMinute());
        }
        if (compliance.maxConcurrentSessions() != null) {
            set.add("max_concurrent_sessions = ?");
            params.add(compliance.maxConcurrentSessions());
        }
        set.add("updated_by = ?");
        params.add(updatedBy);
        params.add(clientId);
        return jdbcTemplate.update("UPDATE oauth2_registered_client SET " + String.join(", ", set)
                + " WHERE client_id = ?", params.toArray());
    }

    /**
     * Stores a client's status, who changed it, and its lock (null for none), replacing the earlier ones (#345).
     *
     * @return the rows changed: 1, or 0 if the client is not there
     */
    public int updateStatus(String clientId, String status, String updatedBy, Timestamp lockedUntil) {
        return jdbcTemplate.update(updateStatusSql, status, updatedBy, lockedUntil, clientId);
    }

    /**
     * Deletes a registered client by its OAuth2 {@code client_id}, with its authorizations, so its tokens no
     * longer work. Step 2 below deletes the authorizations; the database deletes every other row that refers to
     * the client (V11 {@code cascade_client_deletes}, #344 review): its consents and ESPI application info, on
     * MySQL and PostgreSQL its consent details and metrics, and on H2 any authorization added between steps 2
     * and 3.
     *
     * <p>Must run in a transaction, which {@link Transactional} gives it when called through the Spring
     * bean. Outside one each statement commits on its own, the lock ends at once, and a second delete of the
     * same client could leave this one reporting authorizations deleted but 0 clients, which the controller
     * answers with 404 and audits nowhere.
     *
     * <p>In one transaction: (1) the client is locked by {@code client_id}, as {@link #lockByClientId} does, and
     * if there is none (deleted meanwhile) nothing else runs; (2) its authorizations are deleted explicitly, and
     * the rows deleted are the audit record's count; (3) the client row is deleted, and the cascade removes the
     * rest. On MySQL and PostgreSQL a new authorization's foreign-key check waits on the client row's lock, so
     * no token issued during the delete is missed by the count or outlives the client. H2 (test and local only)
     * takes no such lock, so there a token issued between steps 2 and 3 is removed by the cascade but not
     * counted. Step 2 can meet the purge job on the same rows, as the cascade alone would: the database then
     * cancels one of the two, and the delete can be retried (#344 review).
     *
     * <p><b>Lock order (#344 review):</b> every writer of a client locks it by {@code client_id} first. On MySQL
     * that locking read takes the {@code client_id} index record, then the row; the delete's step 3 needs the
     * same index record. A delete that locked the row by {@code id} first would take the two in the opposite
     * order from an update or token revocation, and the two would deadlock.
     */
    @Transactional
    public Deleted deleteByClientId(String clientId) {
        List<String> locked = jdbcTemplate.queryForList(LOCK_BY_CLIENT_ID_SQL, String.class, clientId);
        if (locked.isEmpty()) {
            return new Deleted(0, 0);
        }
        String id = locked.getFirst();
        revokeCustomerGrants(id, GrantRevocationReason.CLIENT_DELETED);
        int authorizations = jdbcTemplate.update(DELETE_AUTHORIZATIONS_SQL, id);
        return new Deleted(jdbcTemplate.update(DELETE_BY_ID_SQL, id), authorizations);
    }
}
