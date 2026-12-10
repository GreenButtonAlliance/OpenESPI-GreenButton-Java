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

package org.greenbuttonalliance.espi.authserver.integration;

import org.greenbuttonalliance.espi.authserver.AuthorizationServerApplication;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * #345 client suspension and the #344 admin client API on PostgreSQL, whose {@code client_status},
 * {@code security_level}, {@code security_classification} and {@code certification_status} are named enum types
 * (#351). A container of its own, started once for this class.
 */
@Tag("testcontainers-it")
@SpringBootTest(classes = AuthorizationServerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("testcontainers")
@DisplayName("#344/#345 client administration and suspension (PostgreSQL)")
class ClientSuspensionPostgreSqlIntegrationTest implements ClientSuspensionScenarios, ClientAdminScenarios {

	private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:18")
			.withDatabaseName("oauth2_authserver")
			.withUsername("test_user")
			.withPassword("test_password");

	static {
		POSTGRES.start();
	}

	@DynamicPropertySource
	static void datasourceProperties(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
		registry.add("spring.datasource.username", POSTGRES::getUsername);
		registry.add("spring.datasource.password", POSTGRES::getPassword);
		registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
		registry.add("spring.flyway.enabled", () -> true);
		registry.add("spring.flyway.locations", () -> "classpath:db/vendor/postgresql");
		registry.add("spring.flyway.baseline-on-migrate", () -> true);
		registry.add("spring.flyway.schemas", () -> "public");
		registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
		registry.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.PostgreSQLDialect");
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private RegisteredClientRepository registeredClientRepository;

	@Override
	public MockMvc mockMvc() {
		return mockMvc;
	}

	@Override
	public JdbcTemplate jdbcTemplate() {
		return jdbcTemplate;
	}

	@Override
	public RegisteredClientRepository registeredClientRepository() {
		return registeredClientRepository;
	}

	@MockitoBean
	private DataCustodianBackchannelClient backchannelClient;

	@Override
	public DataCustodianBackchannelClient backchannelClient() {
		return backchannelClient;
	}

	/**
	 * #355: the reporting objects that took the stored client_status for the status in force, and so counted a
	 * client on a timed suspension as active, are dropped (V14); the status in force is ClientStatusService's alone.
	 */
	@org.junit.jupiter.api.Test
	@DisplayName("#355: the stored-status reporting views, function and index are gone")
	void storedStatusReportingIsGone() {
		org.assertj.core.api.Assertions.assertThat(java.util.List.of(
						count("SELECT COUNT(*) FROM information_schema.views WHERE table_schema = 'public'"
								+ " AND table_name IN ('v_active_clients', 'v_security_monitoring',"
								+ " 'v_active_client_certificates')"),
						count("SELECT COUNT(*) FROM pg_proc WHERE proname = 'check_security_violations'"),
						count("SELECT COUNT(*) FROM pg_indexes WHERE indexname = 'idx_v_active_clients_status'")))
				.containsExactly(0, 0, 0);
	}

	private int count(String sql) {
		Integer count = jdbcTemplate.queryForObject(sql, Integer.class);
		return count == null ? -1 : count;
	}
}
