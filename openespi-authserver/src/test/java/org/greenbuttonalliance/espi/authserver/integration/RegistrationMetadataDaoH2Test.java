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

import org.flywaydb.core.Flyway;
import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.greenbuttonalliance.espi.authserver.repository.RegistrationMetadataDao;
import org.greenbuttonalliance.espi.authserver.revocation.GrantRevocations;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.oauth2.server.authorization.client.JdbcRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/** #251: the registration metadata on the H2 schema ({@code db/vendor/h2}). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Registration metadata on H2 (#251)")
class RegistrationMetadataDaoH2Test implements RegistrationMetadataScenarios {

	private TransactionTemplate transaction;
	private RegistrationMetadataDao dao;
	private RegisteredClientAdminDao adminDao;
	private RegisteredClientRepository clients;

	@BeforeAll
	void migrate() {
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
				"jdbc:h2:mem:registration-metadata-251;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
		Flyway.configure().dataSource(dataSource).locations("classpath:db/vendor/h2").load().migrate();
		JdbcTemplate jdbc = new JdbcTemplate(dataSource);
		transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
		clients = new JdbcRegisteredClientRepository(jdbc);
		dao = new RegistrationMetadataDao(jdbc);
		adminDao = new RegisteredClientAdminDao(jdbc, org.mockito.Mockito.mock(GrantRevocations.class));
	}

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
		return transaction.execute(status -> work.get());
	}
}
