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

import com.jayway.jsonpath.JsonPath;
import org.greenbuttonalliance.espi.authserver.backchannel.DataCustodianBackchannelClient;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The requests to the AS that the registration and renewal scenarios (#251) share. */
interface RegistrationRequests {

	/** The AS, with {@link DataCustodianBackchannelClient} mocked. */
	ApplicationContext context();

	String registrarSecret();

	default MockMvc mvc() {
		return context().getBean(MockMvc.class);
	}

	default JdbcTemplate jdbc() {
		return context().getBean(JdbcTemplate.class);
	}

	default DataCustodianBackchannelClient dataCustodian() {
		return context().getBean(DataCustodianBackchannelClient.class);
	}

	default MockHttpServletResponse postRegistration(String bearer, String json) throws Exception {
		return mvc().perform(post("/oauth2/register")
				.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json)).andReturn().getResponse();
	}

	default String initialToken() throws Exception {
		return (String) body(requestToken("espi_registrar", registrarSecret(), "client.create")).get("access_token");
	}

	/** The token endpoint's answer to {@code client_credentials}. */
	default MockHttpServletResponse requestToken(String clientId, String clientSecret, String scope) throws Exception {
		return mvc().perform(post("/oauth2/token")
				.with(httpBasic(clientId, clientSecret))
				.param("grant_type", "client_credentials")
				.param("scope", scope)).andReturn().getResponse();
	}

	default Map<String, Object> introspect(String token) throws Exception {
		return body(mvc().perform(post("/oauth2/introspect")
				.with(httpBasic("datacustodian", "datacustodian-secret"))
				.param("token", token)).andReturn().getResponse());
	}

	static Map<String, Object> body(MockHttpServletResponse response) throws Exception {
		return JsonPath.read(response.getContentAsString(StandardCharsets.UTF_8), "$");
	}
}
