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

import org.greenbuttonalliance.espi.authserver.repository.RegisteredClientAdminDao;
import org.greenbuttonalliance.espi.authserver.repository.RegistrationMetadataDao;
import org.junit.jupiter.api.DisplayName;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/** #251: the registration metadata on MySQL, through the application's own beans and migrations. */
@DisplayName("Registration metadata on MySQL (#251)")
class RegistrationMetadataDaoMySqlIntegrationTest extends AbstractAuthserverIntegrationTest
		implements RegistrationMetadataScenarios {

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
