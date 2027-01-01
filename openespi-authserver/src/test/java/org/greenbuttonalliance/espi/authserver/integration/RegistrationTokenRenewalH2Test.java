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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** #251: renewal of the registration access token, on the H2 {@code local} profile (no Docker). */
@SpringBootTest(classes = AuthorizationServerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("local")
@TestPropertySource(properties = {
		"spring.datasource.url=jdbc:h2:mem:registration-renewal-251;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
		"spring.jpa.show-sql=false",
		"logging.file.name=",
		"logging.level.org.hibernate.SQL=INFO",
		"logging.level.org.hibernate.orm.jdbc.bind=INFO",
		"espi.authserver.grant-revocation.enabled=false",
		"espi.authserver.registrar.client-secret=" + RegistrationTokenRenewalH2Test.REGISTRAR_SECRET})
@DisplayName("#251: renewal of the registration access token (H2)")
class RegistrationTokenRenewalH2Test implements RegistrationTokenRenewalScenarios {

	static final String REGISTRAR_SECRET = "it-registrar-secret-251";

	@Autowired
	private ApplicationContext context;

	@MockitoBean
	private DataCustodianBackchannelClient backchannelClient;

	@Override
	public ApplicationContext context() {
		return context;
	}

	@Override
	public String registrarSecret() {
		return REGISTRAR_SECRET;
	}
}
