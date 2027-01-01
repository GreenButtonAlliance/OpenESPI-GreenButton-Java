/*
 * Copyright 2027 Green Button Alliance, Inc.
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

package org.greenbuttonalliance.espi.authserver.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.greenbuttonalliance.espi.authserver.AuthorizationServerApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The AS starts on an empty MySQL database with each MySQL profile's own {@code spring.flyway.*} settings, and every
 * migration is applied (#390). The other MySQL tests set their own Flyway properties, so a profile that stops before a
 * migration the AS needs, as {@code prod} and {@code dev-mysql} did with {@code spring.flyway.target}, passes them.
 *
 * <p>Everything else comes from the {@code testcontainers} profile: a profile such as {@code prod} needs certificates
 * and secrets that have nothing to do with its migrations.</p>
 */
@Testcontainers
@Tag("testcontainers-it")
@DisplayName("Every MySQL profile applies every migration (#390)")
class MySqlProfileMigrationTest {

	private static final String FLYWAY = "spring.flyway.";
	private static final String MYSQL_SCRIPTS = "classpath:db/vendor/mysql";
	/** The profiles' {@code spring.flyway.schemas}. */
	private static final String DATABASE = "oauth2_authserver";
	/** Which database Flyway connects to: here always the container. */
	private static final Set<String> CONNECTION = Set.of(FLYWAY + "url", FLYWAY + "user", FLYWAY + "password");

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0").withDatabaseName(DATABASE);

	static List<String> mySqlProfiles() throws IOException {
		List<String> profiles = ProfileConfigLoadsTest.profiles().stream()
				.filter(profile -> MYSQL_SCRIPTS.equals(
						ProfileConfigLoadsTest.load(profile).getProperty(FLYWAY + "locations")))
				.toList();
		assertThat(profiles).as("profiles that use the MySQL scripts").contains("prod", "dev-mysql", "docker");
		return profiles;
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("mySqlProfiles")
	@DisplayName("the AS starts on an empty database and no migration is left out")
	void everyMigrationIsApplied(String profile) throws SQLException {
		emptyTheDatabase();

		try (ConfigurableApplicationContext context = new SpringApplicationBuilder(AuthorizationServerApplication.class)
				.profiles("testcontainers").run(arguments(profile))) {
			assertThat(context.getBean(Flyway.class).info().all())
					.isNotEmpty()
					.allSatisfy(migration -> assertThat(migration).extracting(MigrationInfo::getState)
							.as("V%s %s", migration.getVersion(), migration.getDescription())
							.matches(state -> state.isApplied(), "is applied"));
		}
	}

	private static String[] arguments(String profile) {
		Map<String, String> properties = flywayProperties(ProfileConfigLoadsTest.load(profile));
		properties.put("spring.datasource.url", MYSQL.getJdbcUrl());
		properties.put("spring.datasource.username", MYSQL.getUsername());
		properties.put("spring.datasource.password", MYSQL.getPassword());
		properties.put("spring.datasource.driver-class-name", MYSQL.getDriverClassName());
		return properties.entrySet().stream()
				.map(property -> "--" + property.getKey() + "=" + property.getValue()).toArray(String[]::new);
	}

	private static Map<String, String> flywayProperties(StandardEnvironment environment) {
		Map<String, String> properties = new TreeMap<>();
		environment.getPropertySources().stream()
				.filter(EnumerablePropertySource.class::isInstance)
				.flatMap(source -> Arrays.stream(((EnumerablePropertySource<?>) source).getPropertyNames()))
				.filter(name -> name.startsWith(FLYWAY) && !CONNECTION.contains(name))
				.forEach(name -> properties.put(name, environment.getProperty(name)));
		return properties;
	}

	private static void emptyTheDatabase() throws SQLException {
		try (Connection connection = DriverManager.getConnection(
				MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
				Statement statement = connection.createStatement()) {
			statement.execute("DROP DATABASE " + DATABASE);
			statement.execute("CREATE DATABASE " + DATABASE);
		}
	}
}
