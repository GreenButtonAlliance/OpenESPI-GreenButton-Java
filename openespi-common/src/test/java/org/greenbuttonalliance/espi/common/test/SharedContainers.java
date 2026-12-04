/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.common.test;

import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One MySQL and one PostgreSQL container for the whole test run (#376).
 *
 * <p>Each starts on first use and runs until the JVM exits, when Ryuk, Testcontainers' reaper, removes it. They are
 * deliberately not JUnit {@code @Container}s, which would stop them after every test class. Tests that commit data
 * must therefore use unique values: the database outlives the class.
 */
public final class SharedContainers {

    public static final String DATABASE = "openespi_test";
    public static final String USERNAME = "test";
    public static final String PASSWORD = "test";

    private SharedContainers() {
    }

    /** The run's MySQL container, started on the first call. */
    public static MySQLContainer mysql() {
        return MySql.CONTAINER;
    }

    /** The run's PostgreSQL container, started on the first call. */
    public static PostgreSQLContainer postgres() {
        return Postgres.CONTAINER;
    }

    // Initialization-on-demand holders: a run with only PostgreSQL tests never starts MySQL, and the reverse
    private static final class MySql {
        static final MySQLContainer CONTAINER = new MySQLContainer("mysql:9.5.0")
                .withDatabaseName(DATABASE)
                .withUsername(USERNAME)
                .withPassword(PASSWORD);

        static {
            CONTAINER.start();
        }
    }

    private static final class Postgres {
        static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres:18")
                .withDatabaseName(DATABASE)
                .withUsername(USERNAME)
                .withPassword(PASSWORD);

        static {
            CONTAINER.start();
        }
    }
}
