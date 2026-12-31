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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** #251: registration in one transaction with the Data Custodian, on the H2 {@code local} profile (no Docker). */
@SpringBootTest(classes = AuthorizationServerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("local")
@TestPropertySource(properties = {
		"spring.datasource.url=jdbc:h2:mem:client-registration-251;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
		"spring.jpa.show-sql=false",
		"logging.file.name=",
		"logging.level.org.hibernate.SQL=INFO",
		"logging.level.org.hibernate.orm.jdbc.bind=INFO",
		"espi.authserver.grant-revocation.enabled=false",
		"espi.authserver.registrar.client-secret=" + ClientRegistrationH2Test.REGISTRAR_SECRET})
@DisplayName("#251: client registration and the Data Custodian (H2)")
class ClientRegistrationH2Test implements ClientRegistrationScenarios {

	static final String REGISTRAR_SECRET = "it-registrar-secret-251";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private DataCustodianBackchannelClient backchannelClient;

	@Override
	public MockMvc mvc() {
		return mockMvc;
	}

	@Override
	public JdbcTemplate jdbc() {
		return jdbcTemplate;
	}

	@Override
	public DataCustodianBackchannelClient dataCustodian() {
		return backchannelClient;
	}

	@Override
	public String registrarSecret() {
		return REGISTRAR_SECRET;
	}
}
