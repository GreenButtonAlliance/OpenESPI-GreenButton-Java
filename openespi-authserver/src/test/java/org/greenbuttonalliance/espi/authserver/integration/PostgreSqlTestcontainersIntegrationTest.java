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

package org.greenbuttonalliance.espi.authserver.integration;

import org.greenbuttonalliance.espi.authserver.repository.AuditLogDao;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Testcontainers integration tests for PostgreSQL database operations
 * 
 * Tests the Authorization Server with a real PostgreSQL database using Testcontainers
 * to verify database schema, client operations, and ESPI-specific functionality.
 * 
 * @author Green Button Alliance
 * @version 1.0.0
 * @since Spring Boot 3.5
 */
@SpringBootTest
@Testcontainers
@ActiveProfiles("testcontainers")
@DisplayName("PostgreSQL Testcontainers Integration Tests")
@Tag("testcontainers-it") // Docker-backed; selectable alone via -Dgroups=testcontainers-it
class PostgreSqlTestcontainersIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgresContainer = new PostgreSQLContainer<>("postgres:18")
            .withDatabaseName("oauth2_authserver")
            .withUsername("test_user")
            .withPassword("test_password")
            .withReuse(true);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgresContainer::getJdbcUrl);
        registry.add("spring.datasource.username", postgresContainer::getUsername);
        registry.add("spring.datasource.password", postgresContainer::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        
        // Flyway configuration for PostgreSQL. AS vendor migrations live at db/vendor/postgresql;
        // the old "db/migration/postgresql" path does not exist on the classpath. `schemas: public`
        // is required here (and is set locally, not in the shared testcontainers profile, because it
        // is fatal on MySQL).
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.flyway.locations", () -> "classpath:db/vendor/postgresql");
        registry.add("spring.flyway.baseline-on-migrate", () -> true);
        registry.add("spring.flyway.schemas", () -> "public");
        
        // JPA configuration
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.PostgreSQLDialect");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JdbcRegisteredClientRepository clientRepository;

    @Autowired
    private RegisteredClientAdminDao registeredClientAdminDao;

    @Autowired
    private AuditLogDao auditLogDao;

    @BeforeEach
    void setUp() {
        // Clean up the clients these tests create (ids "test-..."). test-development-client, a former V3 demo
        // client, shares the prefix and is left alone, so that v3RegistersNoneOfItsFormerDemoClients still fails
        // if a migration registers it again (GHSA-3cmg-wcwf-cfx7).
        String createdByTests = "SELECT id FROM oauth2_registered_client"
                + " WHERE id LIKE 'test-%' AND id <> 'test-development-client'";
        // Since V11 (#344 review) the database deletes every row that refers to a client with it, so a
        // failed run leaves nothing behind that blocks the next.
        jdbcTemplate.execute("DELETE FROM oauth2_registered_client WHERE id IN (" + createdByTests + ")");
    }

    @Nested
    @DisplayName("Database Schema Tests")
    class DatabaseSchemaTests {

        @Test
        @DisplayName("Should have all required OAuth2 tables")
        void shouldHaveAllRequiredOAuth2Tables() {
            // When & Then
            assertTableExists("oauth2_registered_client");
            assertTableExists("oauth2_authorization");
            assertTableExists("oauth2_authorization_consent");
        }

        @Test
        @DisplayName("Should have ESPI application info table")
        void shouldHaveEspiApplicationInfoTable() {
            // When & Then
            assertTableExists("espi_application_info");
        }

        @Test
        @DisplayName("#407, #388: no Data Custodian integration or OIDC UserInfo objects, so no customer id outlives its authorization")
        void hasNoDataCustodianIntegrationOrUserInfoObjects() {
            List<String> leftovers = jdbcTemplate.queryForList("""
                    SELECT table_name || '.' || column_name FROM information_schema.columns
                    WHERE table_schema = 'public'
                      AND (table_name LIKE '%datacustodian%' OR column_name LIKE 'datacustodian%'
                           OR table_name LIKE '%user_info%' OR table_name = 'oidc_claims_mapping')
                    """, String.class);

            assertThat(leftovers).isEmpty();
        }

        @Test
        @DisplayName("Should have proper indexes on oauth2_registered_client")
        void shouldHaveProperIndexesOnRegisteredClient() {
            // When
            List<String> indexes = jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes " +
                "WHERE schemaname = 'public' AND tablename = 'oauth2_registered_client'",
                String.class
            );

            // Then
            assertThat(indexes).contains("idx_oauth2_registered_client_client_id");
        }

        @Test
        @DisplayName("Should have foreign key constraints")
        void shouldHaveForeignKeyConstraints() {
            // When
            List<String> constraints = jdbcTemplate.queryForList(
                "SELECT conname FROM pg_constraint " +
                "WHERE contype = 'f' AND confrelid = " +
                "(SELECT oid FROM pg_class WHERE relname = 'oauth2_registered_client')",
                String.class
            );

            // Then
            assertThat(constraints).isNotEmpty();
        }

        @Test
        @DisplayName("Should have proper UUID generation function")
        void shouldHaveProperUuidGenerationFunction() {
            // When
            List<String> functions = jdbcTemplate.queryForList(
                "SELECT proname FROM pg_proc WHERE proname = 'update_updated_at_column'",
                String.class
            );

            // Then
            assertThat(functions).contains("update_updated_at_column");
        }

        @Test
        @DisplayName("Should have proper triggers on espi_application_info")
        void shouldHaveProperTriggersOnEspiApplicationInfo() {
            // When
            List<String> triggers = jdbcTemplate.queryForList(
                "SELECT tgname FROM pg_trigger " +
                "WHERE tgrelid = (SELECT oid FROM pg_class WHERE relname = 'espi_application_info')",
                String.class
            );

            // Then
            assertThat(triggers).contains("update_espi_application_info_updated_at");
        }

        private void assertTableExists(String tableName) {
            int count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables " +
                "WHERE table_schema = 'public' AND table_name = ?",
                Integer.class, tableName
            );
            assertThat(count).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("Client Repository Integration Tests")
    @Transactional
    class ClientRepositoryIntegrationTests {

        @Test
        @DisplayName("#344 review: a client with consents, authorizations and ESPI info is deleted with all of them")
        void deleteRemovesTheClientsDependentRows() {
            // Given - rows in every table with a foreign key to the client, which cascade since V11
            RegisteredClient client = createEspiTestClient("test-delete-dependents", "Delete Dependents Client");
            clientRepository.save(client);
            jdbcTemplate.update("INSERT INTO espi_application_info (uuid, client_id, client_name) VALUES (?, ?, ?)",
                    UUID.randomUUID().toString(), client.getClientId(), client.getClientName());
            AuthorizationPurgeFixtures.insertAuthorization(jdbcTemplate, true, "test-delete-authz", client.getId(),
                    "customer-344");
            AuthorizationPurgeFixtures.insertConsent(jdbcTemplate, client.getId(), "customer-344");
            insertMetricsAndConsentDetails(client);

            // When
            RegisteredClientAdminDao.Deleted deleted = registeredClientAdminDao.deleteByClientId(client.getClientId());

            // Then
            assertThat(List.of(deleted.clients(), deleted.authorizations(),
                    count("oauth2_registered_client", "id", client.getId()),
                    count("oauth2_authorization", "registered_client_id", client.getId()),
                    count("oauth2_authorization_consent", "registered_client_id", client.getId()),
                    count("espi_application_info", "client_id", client.getClientId()),
                    count("oauth2_client_metrics", "client_id", client.getClientId()),
                    count("oauth2_consent_details", "registered_client_id", client.getId())))
                    .containsExactly(1, 1, 0, 0, 0, 0, 0, 0);
        }

        /** #344 review (round 2): metrics and consent details also have foreign keys to the client. */
        private void insertMetricsAndConsentDetails(RegisteredClient client) {
            jdbcTemplate.update("INSERT INTO oauth2_client_metrics (client_id, metric_date) VALUES (?, CURRENT_DATE)",
                    client.getClientId());
            jdbcTemplate.update("INSERT INTO oauth2_consent_details"
                    + " (consent_id, registered_client_id, principal_name, scopes_consented) VALUES (?, ?, ?, ?)",
                    "consent-" + client.getId(), client.getId(), "customer-344", AuthorizationPurgeFixtures.SCOPES);
        }

        @Test
        @DisplayName("#344 review (round 2): an administrator's audit event is written to the JSONB column")
        void auditEventIsWrittenOnPostgreSql() {
            String clientId = "test-audit-" + UUID.randomUUID();

            auditLogDao.record("client_status_update", clientId, "admin-1", true, java.util.Map.of("new_status",
                    "suspended"));

            assertThat(jdbcTemplate.queryForObject("SELECT additional_data ->> 'new_status' FROM oauth2_audit_log"
                    + " WHERE client_id = ? AND principal_name = 'admin-1'", String.class, clientId))
                    .isEqualTo("suspended");
        }

        private int count(String table, String column, String value) {
            return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?",
                    Integer.class, value);
        }

        @Test
        @DisplayName("Should save and retrieve ESPI client successfully")
        void shouldSaveAndRetrieveEspiClientSuccessfully() {
            // Given
            RegisteredClient espiClient = createEspiTestClient();

            // When
            clientRepository.save(espiClient);
            RegisteredClient retrieved = clientRepository.findByClientId(espiClient.getClientId());

            // Then
            assertThat(retrieved).isNotNull();
            assertThat(retrieved.getClientId()).isEqualTo(espiClient.getClientId());
            assertThat(retrieved.getClientName()).isEqualTo(espiClient.getClientName());
            assertThat(retrieved.getScopes()).containsAll(espiClient.getScopes());
            assertThat(retrieved.getAuthorizationGrantTypes()).containsAll(espiClient.getAuthorizationGrantTypes());
            assertThat(retrieved.getClientAuthenticationMethods()).containsAll(espiClient.getClientAuthenticationMethods());
        }

        @Test
        @DisplayName("Should handle PostgreSQL-specific features correctly")
        void shouldHandlePostgreSqlSpecificFeaturesCorrectly() {
            // Given
            RegisteredClient client = createEspiTestClient("test-postgres-client", "PostgreSQL Test Client");

            // When
            clientRepository.save(client);
            RegisteredClient retrieved = clientRepository.findByClientId("test-postgres-client");

            // Then
            assertThat(retrieved).isNotNull()
                    .extracting(RegisteredClient::getClientName)
                    .isEqualTo("PostgreSQL Test Client");

            // ESPI application info can only reference a registered client: the V1 foreign key
            // fk_espi_application_info_client_id rejects an unknown client_id. (Saving a client creates
            // no application info row and the uuid column has no default, so nothing is generated, #152.)
            assertThatThrownBy(() -> jdbcTemplate.update(
                "INSERT INTO espi_application_info (uuid, client_id, client_name) VALUES (?, ?, ?)",
                UUID.randomUUID().toString(), "no-such-client", "Orphan"))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("fk_espi_application_info_client_id");
        }

        @Test
        @DisplayName("Should handle JSON serialization correctly in PostgreSQL")
        void shouldHandleJsonSerializationCorrectlyInPostgreSQL() {
            // Given
            RegisteredClient client = RegisteredClient.withId("test-json-serialization")
                    .clientId("test-json-client")
                    .clientName("JSON Test Client")
                    .clientSecret("{noop}secret")
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("https://example.com/callback")
                    .scope("openid")
                    .scope("profile")
                    .scope("FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000")
                    .clientSettings(ClientSettings.builder()
                            .requireAuthorizationConsent(true)
                            .requireProofKey(false)
                            .build())
                    .tokenSettings(TokenSettings.builder()
                            .accessTokenFormat(OAuth2TokenFormat.REFERENCE)
                            .accessTokenTimeToLive(Duration.ofMinutes(360))
                            .refreshTokenTimeToLive(Duration.ofMinutes(3600))
                            .reuseRefreshTokens(true)
                            .build())
                    .build();

            // When
            clientRepository.save(client);
            RegisteredClient retrieved = clientRepository.findByClientId("test-json-client");

            // Then
            assertThat(retrieved).isNotNull();
            assertThat(retrieved.getClientSettings().isRequireAuthorizationConsent()).isTrue();
            assertThat(retrieved.getClientSettings().isRequireProofKey()).isFalse();
            assertThat(retrieved.getTokenSettings().getAccessTokenFormat()).isEqualTo(OAuth2TokenFormat.REFERENCE);
            assertThat(retrieved.getTokenSettings().isReuseRefreshTokens()).isTrue();
        }

        @Test
        @DisplayName("Should handle large text fields correctly")
        void shouldHandleLargeTextFieldsCorrectly() {
            // Given - Create a client with large text fields. Each scope is added on its own: an OAuth2
            // scope token cannot contain a space, so RegisteredClient rejects one space-separated string.
            List<String> largeScopes = List.of(
                    "scope1", "scope2", "scope3", "scope4", "scope5", "scope6", "scope7", "scope8", "scope9", "scope10",
                    "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
                    "FB=4_5_16;IntervalDuration=900;BlockDuration=daily;HistoryLength=604800",
                    "DataCustodian_Admin_Access", "ThirdParty_Admin_Access", "Customer_Data_Access");

            RegisteredClient client = RegisteredClient.withId("test-large-text")
                    .clientId("test-large-text-client")
                    .clientName("Large Text Test Client with Very Long Name That Tests Field Limits")
                    .clientSecret("{noop}verylongsecretthatexceedstheusuallengthlimitstoensureitishandledproperly")
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("https://example.com/callback?with=very&long=query&parameters=that&test=field&limits=properly")
                    .scopes(scopes -> scopes.addAll(largeScopes))
                    .build();

            // When
            clientRepository.save(client);
            RegisteredClient retrieved = clientRepository.findByClientId("test-large-text-client");

            // Then
            assertThat(retrieved).isNotNull()
                    .extracting(RegisteredClient::getScopes)
                    .isEqualTo(Set.copyOf(largeScopes)); // all 15 scopes are preserved
        }

        @Test
        @DisplayName("Should handle concurrent access with PostgreSQL properly")
        void shouldHandleConcurrentAccessWithPostgreSqlProperly() {
            // Given
            RegisteredClient client1 = createEspiTestClient("concurrent-pg-1", "Concurrent PostgreSQL Client 1");
            RegisteredClient client2 = createEspiTestClient("concurrent-pg-2", "Concurrent PostgreSQL Client 2");

            // When - Simulate concurrent operations
            clientRepository.save(client1);
            clientRepository.save(client2);

            // Then
            RegisteredClient retrieved1 = clientRepository.findByClientId("concurrent-pg-1");
            RegisteredClient retrieved2 = clientRepository.findByClientId("concurrent-pg-2");

            assertThat(retrieved1).isNotNull();
            assertThat(retrieved2).isNotNull();
            assertThat(retrieved1.getClientId()).isEqualTo("concurrent-pg-1");
            assertThat(retrieved2.getClientId()).isEqualTo("concurrent-pg-2");
        }

        @Test
        @DisplayName("Should handle timestamp fields correctly")
        void shouldHandleTimestampFieldsCorrectly() {
            // Given - PostgreSQL timestamps hold microseconds, so the test's instants carry no finer digits
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            Instant futureExpiry = now.plus(Duration.ofDays(365));
            
            RegisteredClient client = RegisteredClient.withId("test-timestamps")
                    .clientId("test-timestamp-client")
                    .clientName("Timestamp Test Client")
                    .clientSecret("{noop}secret")
                    .clientIdIssuedAt(now)
                    .clientSecretExpiresAt(futureExpiry)
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("https://example.com/callback")
                    .scope("openid")
                    .build();

            // When
            clientRepository.save(client);
            RegisteredClient retrieved = clientRepository.findByClientId("test-timestamp-client");

            // Then
            assertThat(retrieved).isNotNull();
            assertThat(retrieved.getClientIdIssuedAt()).isNotNull();
            assertThat(retrieved.getClientSecretExpiresAt()).isNotNull();
            
            // PostgreSQL should preserve timestamp precision
            assertThat(retrieved.getClientIdIssuedAt()).isEqualTo(now);
            assertThat(retrieved.getClientSecretExpiresAt()).isEqualTo(futureExpiry);
        }
    }

    @Nested
    @DisplayName("ESPI Application Info Tests")
    class EspiApplicationInfoTests {

        @Test
        @DisplayName("Should populate ESPI application info for new clients")
        void shouldPopulateEspiApplicationInfoForNewClients() {
            // Given - a client and its ESPI application info row. Saving a RegisteredClient does not
            // create the row (only the client management API inserts it), so the test inserts it (#152).
            clientRepository.save(createEspiTestClient("test-espi-info", "ESPI Info Test Client"));
            jdbcTemplate.update(
                "INSERT INTO espi_application_info (uuid, client_id, client_name, updated_at) " +
                "VALUES (?, ?, ?, TIMESTAMP '2000-01-01 00:00:00')",
                UUID.randomUUID().toString(), "test-espi-info", "ESPI Info Test Client");

            // When
            jdbcTemplate.update("UPDATE espi_application_info SET client_description = ? WHERE client_id = ?",
                "updated", "test-espi-info");

            // Then - the V1 trigger update_espi_application_info_updated_at has moved updated_at forward
            Instant updatedAt = jdbcTemplate.queryForObject(
                "SELECT updated_at FROM espi_application_info WHERE client_id = ?",
                java.sql.Timestamp.class, "test-espi-info"
            ).toInstant();
            assertThat(updatedAt).isAfter(Instant.parse("2001-01-01T00:00:00Z"));
        }

        @Test
        @DisplayName("Should handle ESPI metadata correctly")
        void shouldHandleEspiMetadataCorrectly() {
            // Given
            RegisteredClient client = createEspiTestClient("test-espi-metadata", "ESPI Metadata Test");

            // When
            clientRepository.save(client);

            // Insert ESPI metadata
            jdbcTemplate.update(
                "INSERT INTO espi_application_info " +
                "(uuid, client_id, client_name, client_description, scope, grant_types, response_types, " +
                "token_endpoint_auth_method, third_party_application_type) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(),
                "test-espi-metadata",
                "ESPI Metadata Test",
                "Test client for ESPI metadata handling",
                "openid profile FB=4_5_15",
                "authorization_code refresh_token",
                "code",
                "client_secret_basic",
                "WEB"
            );

            // Then
            String description = jdbcTemplate.queryForObject(
                "SELECT client_description FROM espi_application_info WHERE client_id = ?",
                String.class, "test-espi-metadata"
            );
            assertThat(description).isEqualTo("Test client for ESPI metadata handling");
        }

        @Test
        @DisplayName("Should handle ESPI scope validation correctly")
        void shouldHandleEspiScopeValidationCorrectly() {
            // Given
            RegisteredClient client = RegisteredClient.withId("test-espi-scopes")
                    .clientId("test-espi-scope-validation")
                    .clientName("ESPI Scope Validation Test")
                    .clientSecret("{noop}secret")
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("https://example.com/callback")
                    .scope("openid")
                    .scope("profile")
                    .scope("FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000")
                    .scope("FB=4_5_16;IntervalDuration=900;BlockDuration=daily;HistoryLength=604800")
                    .scope("DataCustodian_Admin_Access")
                    .build();

            // When
            clientRepository.save(client);
            RegisteredClient retrieved = clientRepository.findByClientId("test-espi-scope-validation");

            // Then
            assertThat(retrieved.getScopes())
                    .contains("FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000")
                    .contains("FB=4_5_16;IntervalDuration=900;BlockDuration=daily;HistoryLength=604800")
                    .contains("DataCustodian_Admin_Access");
        }
    }

    @Nested
    @DisplayName("Default Clients Tests")
    class DefaultClientsTests {

        @Test
        @DisplayName("Should have default DataCustodian admin client")
        void shouldHaveDefaultDataCustodianAdminClient() {
            // When
            RegisteredClient dcAdmin = clientRepository.findByClientId("data_custodian_admin");

            // Then
            assertThat(dcAdmin).isNotNull();
            assertThat(dcAdmin.getClientName()).isEqualTo("DataCustodian Admin");
            assertThat(dcAdmin.getAuthorizationGrantTypes())
                    .contains(AuthorizationGrantType.CLIENT_CREDENTIALS);
            assertThat(dcAdmin.getScopes()).contains("DataCustodian_Admin_Access");
            assertThat(dcAdmin.getTokenSettings().getAccessTokenFormat())
                    .isEqualTo(OAuth2TokenFormat.REFERENCE);
        }

        @Test
        @DisplayName("Should have default ThirdParty client with ESPI scopes")
        void shouldHaveDefaultThirdPartyClientWithEspiScopes() {
            // When
            RegisteredClient thirdParty = clientRepository.findByClientId("third_party");

            // Then
            assertThat(thirdParty).isNotNull();
            assertThat(thirdParty.getClientName()).isEqualTo("ThirdParty Application");
            assertThat(thirdParty.getAuthorizationGrantTypes())
                    .contains(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .contains(AuthorizationGrantType.REFRESH_TOKEN);
            assertThat(thirdParty.getScopes())
                    .contains("openid", "profile")
                    .contains("FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000");
            assertThat(thirdParty.getTokenSettings().getAccessTokenFormat())
                    .isEqualTo(OAuth2TokenFormat.REFERENCE);
        }

        @Test
        @DisplayName("Should have corresponding ESPI application info for default clients")
        void shouldHaveCorrespondingEspiApplicationInfoForDefaultClients() {
            // When
            int dcAdminCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM espi_application_info WHERE client_id = 'data_custodian_admin'",
                Integer.class
            );
            int thirdPartyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM espi_application_info WHERE client_id = 'third_party'",
                Integer.class
            );

            // Then
            assertThat(dcAdminCount).isEqualTo(1);
            assertThat(thirdPartyCount).isEqualTo(1);
        }

        /**
         * GHSA-3cmg-wcwf-cfx7: V3_0_0 used to register five demo clients with published {noop} secrets, and
         * sample rows for them; it registers none of them now. (The clients seeded in code are governed by
         * espi.authserver.seed.demo-clients, which this test profile turns on, so the check is for V3_0_0's
         * clients, secrets and rows; a general check of stored secrets is GHSA-4h4v-hh24-64hj's startup guard.)
         */
        @Test
        @DisplayName("V3 registers none of its former demo clients, their published secrets or sample rows")
        void v3RegistersNoneOfItsFormerDemoClients() {
            String demoClients = "'green_button_connect_mydata', 'utility_admin_portal', 'third_party_admin_portal',"
                    + " 'mobile_espi_customer_app', 'test_development_client'";

            assertThat(List.of(
                    "SELECT COUNT(*) FROM oauth2_registered_client WHERE client_secret IN ("
                            + "'{noop}gbconnect_secret_2024', '{noop}utility_admin_secret_secure',"
                            + " '{noop}tp_admin_secret_secure', '{noop}test_secret_dev_only')",
                    "SELECT COUNT(*) FROM oauth2_registered_client WHERE client_id IN (" + demoClients + ")",
                    "SELECT COUNT(*) FROM espi_application_info WHERE client_id IN (" + demoClients + ")",
                    "SELECT COUNT(*) FROM oauth2_client_metrics WHERE client_id IN (" + demoClients + ")",
                    "SELECT COUNT(*) FROM oauth2_audit_log WHERE event_type = 'client_registration'"
                            + " AND client_id IN (" + demoClients + ")",
                    "SELECT COUNT(*) FROM oauth2_consent_details"
                            + " WHERE consent_id IN ('consent_001_gb_connect', 'consent_002_mobile_app')"))
                    .allSatisfy(sql -> assertThat(jdbcTemplate.queryForObject(sql, Integer.class))
                            .as(sql)
                            .isZero());
        }
    }

    @Nested
    @DisplayName("Performance Tests")
    class PerformanceTests {

        @Test
        @DisplayName("Should handle bulk operations efficiently with PostgreSQL")
        void shouldHandleBulkOperationsEfficientlyWithPostgreSQL() {
            // Given
            long startTime = System.currentTimeMillis();
            int clientCount = 25; // Smaller count for PostgreSQL as it's typically slower to start

            // When - Create and save multiple clients
            for (int i = 0; i < clientCount; i++) {
                RegisteredClient client = createEspiTestClient("bulk-pg-client-" + i, "Bulk PostgreSQL Client " + i);
                clientRepository.save(client);
            }

            // Retrieve all clients
            List<String> allClientIds = jdbcTemplate.queryForList("SELECT client_id FROM oauth2_registered_client", String.class);
            long endTime = System.currentTimeMillis();

            // Then
            assertThat(allClientIds.size()).isGreaterThanOrEqualTo(clientCount + 2); // + default clients
            assertThat(endTime - startTime).isLessThan(8000); // Should complete within 8 seconds for PostgreSQL
        }

        @Test
        @DisplayName("Should handle complex queries efficiently")
        void shouldHandleComplexQueriesEfficiently() {
            // Given
            createMultipleTestClients(10);

            // When
            long startTime = System.currentTimeMillis();
            List<String> clientIds = jdbcTemplate.queryForList("SELECT client_id FROM oauth2_registered_client", String.class);
            long endTime = System.currentTimeMillis();

            // Then
            assertThat(clientIds).hasSizeGreaterThan(10);
            assertThat(endTime - startTime).isLessThan(1000); // Should be fast
        }

        private void createMultipleTestClients(int count) {
            for (int i = 0; i < count; i++) {
                RegisteredClient client = createEspiTestClient("perf-client-" + i, "Performance Client " + i);
                clientRepository.save(client);
            }
        }
    }

    // Helper methods

    private RegisteredClient createEspiTestClient() {
        return createEspiTestClient("test-espi-client", "Test ESPI Client");
    }

    private RegisteredClient createEspiTestClient(String clientId, String clientName) {
        // Unique secret per client, as in MySqlTestcontainersIntegrationTest: Spring's stock
        // JdbcRegisteredClientRepository rejects a save whose client_secret duplicates an existing row
        // ("Found duplicate client secret"), which broke every test that persists more than one client.
        String unique = UUID.randomUUID().toString();
        return RegisteredClient.withId("test-" + unique)
                .clientId(clientId)
                .clientName(clientName)
                .clientSecret("{noop}secret-" + unique)
                .clientIdIssuedAt(Instant.now())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("https://example.com/callback")
                .postLogoutRedirectUri("https://example.com/logout")
                .scope("openid")
                .scope("profile")
                .scope("FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000")
                .clientSettings(ClientSettings.builder()
                        .requireAuthorizationConsent(true)
                        .build())
                .tokenSettings(TokenSettings.builder()
                        .accessTokenFormat(OAuth2TokenFormat.REFERENCE) // ESPI standard
                        .accessTokenTimeToLive(Duration.ofMinutes(360))
                        .refreshTokenTimeToLive(Duration.ofMinutes(3600))
                        .build())
                .build();
    }
}