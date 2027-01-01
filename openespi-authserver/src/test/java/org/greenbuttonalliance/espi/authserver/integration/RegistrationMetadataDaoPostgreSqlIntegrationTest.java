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
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.greenbuttonalliance.espi.authserver.repository.RegistrationMetadataDao;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.function.Supplier;

/** #251: the registration metadata on PostgreSQL, through the application's own beans and migrations. */
@Tag("testcontainers-it")
@SpringBootTest(classes = AuthorizationServerApplication.class)
@ActiveProfiles("testcontainers")
@DisplayName("Registration metadata on PostgreSQL (#251)")
class RegistrationMetadataDaoPostgreSqlIntegrationTest implements RegistrationMetadataScenarios {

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
	private RegistrationMetadataDao dao;

	@Autowired
	private RegisteredClientAdminDao adminDao;

	@Autowired
	private RegisteredClientRepository clients;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Override
	public RegistrationMetadataDao registrationMetadataDao() {
		return dao;
	}

	@Override
	public RegisteredClientAdminDao adminDao() {
		return adminDao;
	}

	@Override
	public RegisteredClientRepository registeredClients() {
		return clients;
	}

	@Override
	public <T> T inTransaction(Supplier<T> work) {
		return new TransactionTemplate(transactionManager).execute(status -> work.get());
	}
}
