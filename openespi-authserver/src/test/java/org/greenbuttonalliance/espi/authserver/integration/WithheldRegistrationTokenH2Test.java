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
import org.greenbuttonalliance.espi.authserver.backchannel.ApplicationInformationBackchannelRequest;
import org.greenbuttonalliance.espi.authserver.backchannel.ApplicationInformationBackchannelResponse;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** #251: registration where the Data Custodian withholds the registration access token (H2, no Docker). */
@SpringBootTest(classes = AuthorizationServerApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("local")
@TestPropertySource(properties = {
		"spring.datasource.url=jdbc:h2:mem:withheld-registration-token-251;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE",
		"spring.jpa.show-sql=false",
		"logging.file.name=",
		"logging.level.org.hibernate.SQL=INFO",
		"logging.level.org.hibernate.orm.jdbc.bind=INFO",
		"espi.authserver.grant-revocation.enabled=false",
		"espi.authserver.registrar.client-secret=" + WithheldRegistrationTokenH2Test.REGISTRAR_SECRET,
		"espi.authserver.registration.return-registration-access-token=false"})
@DisplayName("#251: registration with the registration access token withheld (H2)")
class WithheldRegistrationTokenH2Test {

	static final String REGISTRAR_SECRET = "it-registrar-secret-251";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private DataCustodianBackchannelClient backchannelClient;

	@Test
	@DisplayName("no token in the response, in the Data Custodian's request or in the AS's store")
	void noTokenAnywhere() throws Exception {
		String uri = ClientRegistrationScenarios.APPLICATION_INFORMATION_URI;
		when(backchannelClient.registerApplication(any()))
				.thenReturn(new ApplicationInformationBackchannelResponse(uri, null));
		String initial = (String) ClientRegistrationScenarios.body(mockMvc.perform(post("/oauth2/token")
				.with(httpBasic("espi_registrar", REGISTRAR_SECRET))
				.param("grant_type", "client_credentials")
				.param("scope", "client.create")).andReturn().getResponse()).get("access_token");

		MockHttpServletResponse response = mockMvc.perform(post("/oauth2/register")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + initial)
				.contentType(MediaType.APPLICATION_JSON)
				.content(ClientRegistrationScenarios.registration("Withheld"))).andReturn().getResponse();

		assertThat(response.getStatus()).isEqualTo(201);
		assertThat(ClientRegistrationScenarios.body(response))
				.containsKeys("client_id", "client_secret", "registration_client_uri")
				.containsEntry("resourceURI", uri)
				.doesNotContainKey("registration_access_token");
		ArgumentCaptor<ApplicationInformationBackchannelRequest> request =
				ArgumentCaptor.forClass(ApplicationInformationBackchannelRequest.class);
		verify(backchannelClient).registerApplication(request.capture());
		assertThat(request.getValue().registration()).isNull();
		assertThat(jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM oauth2_authorization WHERE authorized_scopes = 'FB=36_40'", Integer.class))
				.isZero();
	}
}
