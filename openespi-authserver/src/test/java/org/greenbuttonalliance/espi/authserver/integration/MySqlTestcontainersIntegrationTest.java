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

import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Testcontainers integration tests for MySQL database operations
 * 
 * Tests the Authorization Server with a real MySQL database using Testcontainers
 * to verify database schema, client operations, and ESPI-specific functionality.
 * 
 * @author Green Button Alliance
 * @version 1.0.0
 * @since Spring Boot 3.5
 */
@Tag("testcontainers-it") // Docker-backed; selectable alone via -Dgroups=testcontainers-it
@SpringBootTest
@Testcontainers
@ActiveProfiles("testcontainers")
@DisplayName("MySQL Testcontainers Integration Tests")
class MySqlTestcontainersIntegrationTest {

    @Container
    static MySQLContainer<?> mysqlContainer = new MySQLContainer<>("mysql:9.5.0")
            .withDatabaseName("oauth2_authserver")
            .withUsername("test_user")
            .withPassword("test_password")
            .withReuse(true);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysqlContainer::getJdbcUrl);
        registry.add("spring.datasource.username", mysqlContainer::getUsername);
        registry.add("spring.datasource.password", mysqlContainer::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        
        // Flyway configuration for MySQL. AS vendor migrations live at db/vendor/mysql
        // (V1/V2/V7); the old "db/migration/mysql" path does not exist on the classpath, so
        // Flyway silently found 0 migrations and ddl-auto=validate then failed on missing tables.
        // No spring.flyway.schemas here — on MySQL the database is selected by the JDBC URL.
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.flyway.locations", () -> "classpath:db/vendor/mysql");
        registry.add("spring.flyway.baseline-on-migrate", () -> true);
        
        // JPA configuration
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.MySQLDialect");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JdbcRegisteredClientRepository clientRepository;

    @Autowired
    private RegisteredClientAdminDao registeredClientAdminDao;

    @BeforeEach
    void setUp() {
        // Clean up any existing test data: since V11 (#344 review) the database deletes every row that
        // refers to a client with it, so a failed run leaves nothing behind that blocks the next
        jdbcTemplate.execute("DELETE FROM oauth2_registered_client WHERE id LIKE 'test-%'");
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
        @DisplayName("Should have proper indexes on oauth2_registered_client")
        void shouldHaveProperIndexesOnRegisteredClient() {
            // When
            List<String> indexes = jdbcTemplate.queryForList(
                "SELECT INDEX_NAME FROM INFORMATION_SCHEMA.STATISTICS " +
                "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'oauth2_registered_client'",
                String.class
            );

            // Then - client_id is indexed via the UNIQUE KEY declared in V1_0_0 (a unique constraint
            // is backed by an index, so it surfaces in INFORMATION_SCHEMA.STATISTICS under its key name).
            assertThat(indexes).contains("uk_oauth2_registered_client_client_id");
        }

        @Test
        @DisplayName("Should have foreign key constraints")
        void shouldHaveForeignKeyConstraints() {
            // When
            List<String> constraints = jdbcTemplate.queryForList(
                "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE " +
                "WHERE TABLE_SCHEMA = DATABASE() AND REFERENCED_TABLE_NAME = 'oauth2_registered_client'",
                String.class
            );

            // Then
            assertThat(constraints).isNotEmpty();
        }

        private void assertTableExists(String tableName) {
            int count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES " +
                "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?",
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
        @DisplayName("Should handle ESPI scopes correctly")
        void shouldHandleEspiScopesCorrectly() {
            // Given
            RegisteredClient client = RegisteredClient.withId("test-espi-scopes")
                    .clientId("test-espi-client")
                    .clientName("Test ESPI Client")
                    .clientSecret("{noop}secret")
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("https://example.com/callback")
                    .scope("openid")
                    .scope("profile")
                    .scope("FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000")
                    .scope("DataCustodian_Admin_Access")
                    .build();

            // When
            clientRepository.save(client);
            RegisteredClient retrieved = clientRepository.findByClientId("test-espi-client");

            // Then
            assertThat(retrieved.getScopes())
                    .contains("FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000")
                    .contains("DataCustodian_Admin_Access");
        }

        @Test
        @DisplayName("Should persist opaque token format (ESPI standard)")
        void shouldPersistOpaqueTokenFormat() {
            // Given
            RegisteredClient client = RegisteredClient.withId("test-opaque-tokens")
                    .clientId("test-opaque-client")
                    .clientName("Test Opaque Client")
                    .clientSecret("{noop}secret")
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("https://example.com/callback")
                    .scope("openid")
                    .tokenSettings(TokenSettings.builder()
                            .accessTokenFormat(OAuth2TokenFormat.REFERENCE) // ESPI standard
                            .accessTokenTimeToLive(Duration.ofMinutes(360))
                            .build())
                    .build();

            // When
            clientRepository.save(client);
            RegisteredClient retrieved = clientRepository.findByClientId("test-opaque-client");

            // Then
            assertThat(retrieved.getTokenSettings().getAccessTokenFormat())
                    .isEqualTo(OAuth2TokenFormat.REFERENCE);
            assertThat(retrieved.getTokenSettings().getAccessTokenTimeToLive())
                    .isEqualTo(Duration.ofMinutes(360));
        }

        @Test
        @DisplayName("Should find all clients correctly")
        void shouldFindAllClientsCorrectly() {
            // Given
            RegisteredClient client1 = createEspiTestClient("test-client-1", "Test Client 1");
            RegisteredClient client2 = createEspiTestClient("test-client-2", "Test Client 2");

            // When
            clientRepository.save(client1);
            clientRepository.save(client2);
            List<String> allClientIds = jdbcTemplate.queryForList("SELECT client_id FROM oauth2_registered_client", String.class);

            // Then
            assertThat(allClientIds).hasSize(7); // 2 test clients + 5 default clients (incl. datacustodian introspection, espi_registrar)
            assertThat(allClientIds).contains("test-client-1", "test-client-2");
        }

        @Test
        @DisplayName("Should delete client successfully")
        void shouldDeleteClientSuccessfully() {
            // Given
            RegisteredClient client = createEspiTestClient();
            clientRepository.save(client);

            // When
            registeredClientAdminDao.deleteByClientId(client.getClientId());
            RegisteredClient retrieved = clientRepository.findByClientId(client.getClientId());

            // Then
            assertThat(retrieved).isNull();
        }

        @Test
        @DisplayName("#344 review: a client with an authorization, a consent and ESPI info is deleted with all of them")
        void deleteRemovesTheClientsDependentRows() {
            // Given - rows in every table with a foreign key to the client, which cascade since V11
            RegisteredClient client = createEspiTestClient("test-delete-dependents", "Delete Dependents Client");
            clientRepository.save(client);
            // MySQL's espi_application_info has no uuid column (#145)
            jdbcTemplate.update("INSERT INTO espi_application_info (client_id, client_name) VALUES (?, ?)",
                    client.getClientId(), client.getClientName());
            AuthorizationPurgeFixtures.insertAuthorization(jdbcTemplate, false, "test-delete-authz", client.getId(),
                    "customer-344");
            AuthorizationPurgeFixtures.insertConsent(jdbcTemplate, client.getId(), "customer-344");
            // #344 review (round 2): MySQL's daily_metrics_calculation event writes metrics rows; both tables have
            // foreign keys to the client
            jdbcTemplate.update("INSERT INTO oauth2_client_metrics (client_id, metric_date) VALUES (?, CURRENT_DATE)",
                    client.getClientId());
            jdbcTemplate.update("INSERT INTO oauth2_consent_details"
                    + " (consent_id, registered_client_id, principal_name, scopes_consented) VALUES (?, ?, ?, ?)",
                    "consent-" + client.getId(), client.getId(), "customer-344", AuthorizationPurgeFixtures.SCOPES);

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

        private int count(String table, String column, String value) {
            return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?",
                    Integer.class, value);
        }

        @Test
        @DisplayName("Should update existing client")
        void shouldUpdateExistingClient() {
            // Given
            RegisteredClient original = createEspiTestClient();
            clientRepository.save(original);

            RegisteredClient updated = RegisteredClient.from(original)
                    .clientName("Updated Test Client")
                    .scope("additional_scope")
                    .build();

            // When
            clientRepository.save(updated);
            RegisteredClient retrieved = clientRepository.findByClientId(original.getClientId());

            // Then
            assertThat(retrieved.getClientName()).isEqualTo("Updated Test Client");
            assertThat(retrieved.getScopes()).contains("additional_scope");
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
        @DisplayName("Should have default ThirdParty client")
        void shouldHaveDefaultThirdPartyClient() {
            // When
            RegisteredClient thirdParty = clientRepository.findByClientId("third_party");

            // Then
            assertThat(thirdParty).isNotNull();
            assertThat(thirdParty.getClientName()).isEqualTo("ThirdParty Application");
            assertThat(thirdParty.getAuthorizationGrantTypes())
                    .contains(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .contains(AuthorizationGrantType.REFRESH_TOKEN);
            assertThat(thirdParty.getScopes()).contains("openid", "profile");
            assertThat(thirdParty.getTokenSettings().getAccessTokenFormat())
                    .isEqualTo(OAuth2TokenFormat.REFERENCE);
        }

        @Test
        @DisplayName("Should have default ThirdParty admin client")
        void shouldHaveDefaultThirdPartyAdminClient() {
            // When
            RegisteredClient tpAdmin = clientRepository.findByClientId("third_party_admin");

            // Then
            assertThat(tpAdmin).isNotNull();
            assertThat(tpAdmin.getAuthorizationGrantTypes())
                    .contains(AuthorizationGrantType.CLIENT_CREDENTIALS);
            assertThat(tpAdmin.getScopes()).contains("ThirdParty_Admin_Access");
        }
    }

    @Nested
    @DisplayName("Concurrent Access Tests")
    class ConcurrentAccessTests {

        @Test
        @DisplayName("Should handle concurrent client operations")
        void shouldHandleConcurrentClientOperations() {
            // Given
            RegisteredClient client1 = createEspiTestClient("concurrent-1", "Concurrent Client 1");
            RegisteredClient client2 = createEspiTestClient("concurrent-2", "Concurrent Client 2");

            // When - Simulate concurrent saves
            clientRepository.save(client1);
            clientRepository.save(client2);

            // Then
            RegisteredClient retrieved1 = clientRepository.findByClientId("concurrent-1");
            RegisteredClient retrieved2 = clientRepository.findByClientId("concurrent-2");

            assertThat(retrieved1).isNotNull();
            assertThat(retrieved2).isNotNull();
            assertThat(retrieved1.getClientId()).isEqualTo("concurrent-1");
            assertThat(retrieved2.getClientId()).isEqualTo("concurrent-2");
        }
    }

    @Nested
    @DisplayName("Data Integrity Tests")
    class DataIntegrityTests {

        @Test
        @DisplayName("Should enforce unique client_id constraint")
        void shouldEnforceUniqueClientIdConstraint() {
            // Given two distinct rows (different primary-key id) that share a client_id.
            RegisteredClient client1 = createEspiTestClient("duplicate-client", "First Client");
            RegisteredClient client2 = createEspiTestClient("duplicate-client", "Second Client");

            // When
            clientRepository.save(client1);

            // Then - Spring's stock JdbcRegisteredClientRepository upserts by primary-key id, NOT by
            // client_id. A second row with a new id but the same client_id is a constraint violation,
            // not an update, so save() rejects it. (The old custom repo silently upserted by client_id;
            // this assertion documents the behaviour change from the #130 stock-repo swap.)
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> clientRepository.save(client2))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("duplicate client identifier");

            List<String> allClientIds = jdbcTemplate.queryForList("SELECT client_id FROM oauth2_registered_client", String.class);
            long duplicateCount = allClientIds.stream()
                    .filter("duplicate-client"::equals)
                    .count();
            assertThat(duplicateCount).isEqualTo(1);
        }

        @Test
        @DisplayName("Should handle special characters in client data")
        void shouldHandleSpecialCharactersInClientData() {
            // Given
            RegisteredClient client = RegisteredClient.withId("test-special-chars")
                    .clientId("test-special@client.com")
                    .clientName("Test Client with Special Characters: åäö éñü")
                    .clientSecret("{noop}secret!@#$%")
                    .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("https://example.com/callback?param=value&other=test")
                    .scope("scope:with:colons")
                    .build();

            // When
            clientRepository.save(client);
            RegisteredClient retrieved = clientRepository.findByClientId("test-special@client.com");

            // Then
            assertThat(retrieved).isNotNull();
            assertThat(retrieved.getClientName()).contains("åäö éñü");
            assertThat(retrieved.getRedirectUris()).contains("https://example.com/callback?param=value&other=test");
            assertThat(retrieved.getScopes()).contains("scope:with:colons");
        }

        @Test
        @DisplayName("Should handle null values appropriately")
        void shouldHandleNullValuesAppropriately() {
            // Given
            RegisteredClient client = RegisteredClient.withId("test-nulls")
                    .clientId("test-null-values")
                    .clientName("Test Null Values")
                    .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("https://example.com/callback")
                    .scope("openid")
                    .build();

            // When
            clientRepository.save(client);
            RegisteredClient retrieved = clientRepository.findByClientId("test-null-values");

            // Then
            assertThat(retrieved).isNotNull();
            assertThat(retrieved.getClientSecret()).isNull();
            assertThat(retrieved.getClientSecretExpiresAt()).isNull();
        }
    }

    @Nested
    @DisplayName("Performance Tests")
    class PerformanceTests {

        @Test
        @DisplayName("Should handle bulk operations efficiently")
        void shouldHandleBulkOperationsEfficiently() {
            // Given
            long startTime = System.currentTimeMillis();
            int clientCount = 50;

            // When - Create and save multiple clients
            for (int i = 0; i < clientCount; i++) {
                RegisteredClient client = createEspiTestClient("bulk-client-" + i, "Bulk Client " + i);
                clientRepository.save(client);
            }

            // Retrieve all clients
            List<String> allClientIds = jdbcTemplate.queryForList("SELECT client_id FROM oauth2_registered_client", String.class);
            long endTime = System.currentTimeMillis();

            // Then
            assertThat(allClientIds.size()).isGreaterThanOrEqualTo(clientCount + 3); // + default clients
            assertThat(endTime - startTime).isLessThan(5000); // Should complete within 5 seconds
        }
    }

    @Nested
    @DisplayName("Refresh-token columns (#415)")
    class RefreshTokenColumnTests {

        @Test
        @DisplayName("a refresh token expiring in 2100 (a long grant term) is saved and read back unchanged")
        void refreshTokenAfter2038RoundTrips() {
            RegisteredClient client = createEspiTestClient("test-refresh-2100", "Refresh 2100 Client");
            clientRepository.save(client);
            JdbcOAuth2AuthorizationService authorizations = new JdbcOAuth2AuthorizationService(jdbcTemplate, clientRepository);
            Instant issuedAt = Instant.parse("2026-12-29T12:00:00Z");
            Instant expiresAt = Instant.parse("2100-01-01T00:00:00Z"); // past TIMESTAMP's 2038-01-19 end
            OAuth2Authorization authorization = OAuth2Authorization.withRegisteredClient(client)
                    .id("test-refresh-2100-" + UUID.randomUUID())
                    .principalName("customer")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .refreshToken(new OAuth2RefreshToken("refresh-2100-" + UUID.randomUUID(), issuedAt, expiresAt))
                    .build();

            authorizations.save(authorization);

            OAuth2Authorization stored = authorizations.findById(authorization.getId());
            assertThat(stored).isNotNull().extracting(a -> a.getRefreshToken().getToken())
                    .returns(authorization.getRefreshToken().getToken().getTokenValue(), OAuth2RefreshToken::getTokenValue)
                    .returns(issuedAt, OAuth2RefreshToken::getIssuedAt)
                    .returns(expiresAt, OAuth2RefreshToken::getExpiresAt);
        }
    }

    // Helper methods

    private RegisteredClient createEspiTestClient() {
        return createEspiTestClient("test-espi-client", "Test ESPI Client");
    }

    private RegisteredClient createEspiTestClient(String clientId, String clientName) {
        // Unique secret per client: Spring's stock JdbcRegisteredClientRepository (adopted in #130)
        // rejects a save whose client_secret duplicates an existing row ("Found duplicate client
        // secret"). The previous shared "{noop}secret" broke every test that persists >1 client.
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