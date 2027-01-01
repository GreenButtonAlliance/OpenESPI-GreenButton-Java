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
import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.greenbuttonalliance.espi.authserver.integration.RegistrationRequests.body;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
class WithheldRegistrationTokenH2Test implements RegistrationRequests {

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

	@Test
	@DisplayName("no token in the response, in the Data Custodian's request or in the AS's store; FB=36_40 then gets the"
			+ " client its first")
	void noTokenUntilTheClientAsksForOne() throws Exception {
		String uri = ClientRegistrationScenarios.APPLICATION_INFORMATION_URI;
		when(backchannelClient.registerApplication(any()))
				.thenReturn(new ApplicationInformationBackchannelResponse(uri, null));

		MockHttpServletResponse response =
				postRegistration(initialToken(), ClientRegistrationScenarios.registration("Withheld"));

		assertThat(response.getStatus()).isEqualTo(201);
		Map<String, Object> registered = body(response);
		assertThat(registered)
				.containsKeys("client_id", "client_secret", "registration_client_uri")
				.containsEntry("resourceURI", uri)
				.doesNotContainKey("registration_access_token");
		ArgumentCaptor<ApplicationInformationBackchannelRequest> request =
				ArgumentCaptor.forClass(ApplicationInformationBackchannelRequest.class);
		verify(backchannelClient).registerApplication(request.capture());
		assertThat(request.getValue().registration()).isNull();
		assertThat(registrationTokens()).isZero();

		when(backchannelClient.replaceRegistrationToken(any())).thenReturn(ClientRegistrationScenarios.DC_ANSWER);
		MockHttpServletResponse first = requestToken((String) registered.get("client_id"),
				(String) registered.get("client_secret"), "FB=36_40");

		assertThat(first.getStatus()).isEqualTo(200);
		assertThat(body(first)).containsEntry("resourceURI", uri)
				.containsEntry("authorizationURI", ClientRegistrationScenarios.DC_ANSWER.authorizationUri());
		assertThat(introspect((String) body(first).get("access_token")))
				.containsEntry("active", true).containsEntry("resourceURI", uri);
		assertThat(registrationTokens()).isEqualTo(1);
	}

	private int registrationTokens() {
		return jdbc().queryForObject(
				"SELECT COUNT(*) FROM oauth2_authorization WHERE authorized_scopes = 'FB=36_40'", Integer.class);
	}
}
