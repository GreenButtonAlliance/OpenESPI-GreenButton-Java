/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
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

package org.greenbuttonalliance.espi.common.migration;

import org.greenbuttonalliance.espi.common.TestApplication;
import org.greenbuttonalliance.espi.common.test.SharedContainers;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration test for the OpenESPI Data Custodian Spring Boot application with MySQL Test Container.
 * 
 * This test verifies that the application context loads successfully with a real MySQL database
 * running in a Docker container, and that Flyway migrations execute correctly with the new
 * vendor-specific migration structure.
 */
//@Disabled //JT - temp until flyway migration is fixed
@SpringBootTest(classes = { TestApplication.class })
@ActiveProfiles("test-mysql")
@DisplayName("MySQL Test Container Integration Tests")
class DataCustodianApplicationMysqlTest {

    // The run's one MySQL container, shared with the repository tests (#376). A method, not a field: no test class
    // holds a container field of its own (ContainerLifecycleGuardTest)
    private static MySQLContainer mysqlContainer() {
        return SharedContainers.mysql();
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysqlContainer()::getJdbcUrl);
        registry.add("spring.datasource.username", mysqlContainer()::getUsername);
        registry.add("spring.datasource.password", mysqlContainer()::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        
        // Configure Flyway locations for MySQL vendor-specific migrations
        registry.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/vendor/mysql");
        registry.add("spring.flyway.baseline-on-migrate", () -> "true");
        registry.add("spring.flyway.validate-on-migrate", () -> "true");
        
        // JPA/Hibernate configuration for MySQL
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.MySQLDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.show-sql", () -> "true");
    }

    /**
     * Test that the Spring Boot application context loads successfully with MySQL Test Container.
     * This verifies that all configuration classes, beans, and dependencies
     * are properly configured and can be instantiated with a real MySQL database.
     */
    @Test
    @DisplayName("Application context loads with MySQL container")
    void contextLoads() {
        // The shared MySQL container is running, with the expected configuration
        assertThat(mysqlContainer())
                .returns(true, MySQLContainer::isRunning)
                .returns(SharedContainers.DATABASE, MySQLContainer::getDatabaseName)
                .returns(SharedContainers.USERNAME, MySQLContainer::getUsername)
                .returns(SharedContainers.PASSWORD, MySQLContainer::getPassword);
        
        // This test passes if the application context loads without errors
        // It validates the entire Spring Boot configuration including:
        // - MySQL Test Container configuration
        // - JPA configuration with MySQL dialect
        // - Flyway migration configuration
        // - Service layer beans
        // - Repository layer beans
    }

    /**
     * Test that database migrations execute successfully with the new vendor-specific structure.
     * This verifies that both base migrations and MySQL-specific migrations created the expected tables.
     */
    @Test
    @DisplayName("party_id is compared case-sensitively on MySQL, as in Java and PostgreSQL (#368)")
    void partyIdUniquenessIsCaseSensitive() throws SQLException {
        String lower = "case-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        String upper = lower.toUpperCase(java.util.Locale.ROOT);
        try (Connection connection = mysqlContainer().createConnection("");
             java.sql.PreparedStatement insert = connection.prepareStatement(
                     "INSERT INTO retail_customers (id, party_id) VALUES (?, ?)")) {
            for (String partyId : new String[] {lower, upper}) {
                insert.setString(1, java.util.UUID.randomUUID().toString());
                insert.setString(2, partyId);
                insert.executeUpdate();
            }
            try (java.sql.Statement count = connection.createStatement();
                 ResultSet rows = count.executeQuery("SELECT COUNT(*) FROM retail_customers WHERE party_id IN ('"
                         + lower + "', '" + upper + "')")) {
                rows.next();
                assertEquals(2, rows.getInt(1), "two party ids that differ only in case are two rows");
            }
        }
    }

    @Test
    @DisplayName("Database migrations execute successfully")
    void databaseMigrationsExecute() throws SQLException {
        // Verify that the MySQL container is running
        assertTrue(mysqlContainer().isRunning(), "MySQL container should be running");
        
        // Connect to the database and verify that expected tables exist
        try (Connection connection = mysqlContainer().createConnection("")) {
            
            // Verify base migration tables exist (from V1__Create_Base_Tables.sql)
            assertTrue(tableExists(connection, "application_information"), 
                "application_information table should exist from base migration");
            assertTrue(tableExists(connection, "retail_customers"), 
                "retail_customers table should exist from base migration");
            assertTrue(tableExists(connection, "reading_types"), 
                "reading_types table should exist from base migration");
            assertTrue(tableExists(connection, "subscriptions"), 
                "subscriptions table should exist from base migration");
            assertTrue(tableExists(connection, "batch_lists"), 
                "batch_lists table should exist from base migration");
            
            // Verify MySQL-specific migration tables exist (from V2__MySQL_Specific_Tables.sql)
            assertTrue(tableExists(connection, "time_configurations"), 
                "time_configurations table should exist from MySQL-specific migration");
            assertTrue(tableExists(connection, "usage_points"), 
                "usage_points table should exist from MySQL-specific migration");
            assertTrue(tableExists(connection, "meter_readings"), 
                "meter_readings table should exist from MySQL-specific migration");
            assertTrue(tableExists(connection, "interval_blocks"), 
                "interval_blocks table should exist from MySQL-specific migration");
            
            // Verify that BLOB columns exist in MySQL-specific tables
            assertTrue(columnExists(connection, "time_configurations", "dst_end_rule"), 
                "dst_end_rule BLOB column should exist in time_configurations");
            assertTrue(columnExists(connection, "time_configurations", "dst_start_rule"), 
                "dst_start_rule BLOB column should exist in time_configurations");
            assertTrue(columnExists(connection, "usage_points", "role_flags"), 
                "role_flags BLOB column should exist in usage_points");
        }
    }
    
    /**
     * Helper method to check if a table exists in the database.
     */
    private boolean tableExists(Connection connection, String tableName) throws SQLException {
        try (ResultSet rs = connection.getMetaData().getTables(null, null, tableName, null)) {
            return rs.next();
        }
    }
    
    /**
     * Helper method to check if a column exists in a table.
     */
    private boolean columnExists(Connection connection, String tableName, String columnName) throws SQLException {
        try (ResultSet rs = connection.getMetaData().getColumns(null, null, tableName, columnName.toUpperCase())) {
            return rs.next();
        }
    }
}