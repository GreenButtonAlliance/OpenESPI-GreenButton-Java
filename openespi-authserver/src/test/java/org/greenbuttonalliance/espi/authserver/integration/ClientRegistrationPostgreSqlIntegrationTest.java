/*
 * Copyright 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.integration;

import org.greenbuttonalliance.espi.authserver.AuthorizationServerApplication;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;

/** #251: registration in one transaction with the Data Custodian, on PostgreSQL. */
@Tag("testcontainers-it")
@SpringBootTest(classes = AuthorizationServerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("testcontainers")
@DisplayName("#251: client registration and the Data Custodian (PostgreSQL)")
class ClientRegistrationPostgreSqlIntegrationTest implements ClientRegistrationScenarios {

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
	private ApplicationContext context;

	@MockitoBean
	private DataCustodianBackchannelClient backchannelClient;

	@Override
	public ApplicationContext context() {
		return context;
	}

	/** As in {@code application-testcontainers.yml}. */
	@Override
	public String registrarSecret() {
		return "registrar-test-secret";
	}
}
