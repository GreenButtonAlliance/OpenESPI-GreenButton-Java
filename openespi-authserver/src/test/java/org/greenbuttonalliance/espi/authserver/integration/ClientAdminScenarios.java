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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.greenbuttonalliance.espi.authserver.integration.AdminMfaTestSupport.adminWithBothFactors;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #344: the admin client API end to end, on MySQL ({@link ClientSuspensionMySqlIntegrationTest}) and PostgreSQL
 * ({@link ClientSuspensionPostgreSqlIntegrationTest}): create, suspend, reactivate, update, revoke the client's
 * tokens, delete. PostgreSQL's enum columns (#351) and the row lock of an update (#348) and a token revocation
 * (#349) are exercised against the real databases.
 */
interface ClientAdminScenarios {

	String CLIENTS = "/admin/oauth2/clients";

	MockMvc mockMvc();

	JdbcTemplate jdbcTemplate();

	RegisteredClientRepository registeredClientRepository();

	/** A client created through the API: its id and its secret, returned once. */
	record Created(String clientId, String secret) {
	}

	/** The ESPI columns the create and update write (#351), read back as text on every database. */
	record EspiColumns(String securityLevel, String status, int rateLimitPerMinute, String securityClassification,
					   String certificationStatus, String description) {
	}

	private ResultActions asAdmin(MockHttpServletRequestBuilder request) throws Exception {
		return mockMvc().perform(request.with(csrf()).with(adminWithBothFactors("client-admin-344", "ROLE_ADMIN"))
				.contentType(MediaType.APPLICATION_JSON));
	}

	private static JsonNode json(ResultActions result) throws Exception {
		return new ObjectMapper().readTree(result.andReturn().getResponse().getContentAsString());
	}

	private Created create(String name) throws Exception {
		JsonNode body = json(asAdmin(post(CLIENTS).content("""
				{"client_name":"%s","client_name_prefix":"it344",
				 "client_description":"#344 integration test client",
				 "grant_types":["client_credentials"],"scopes":["FB=34_35"],
				 "security_level":"high","security_classification":"confidential",
				 "certification_status":"gba_certified","business_category":"Energy Data Platform",
				 "rate_limit_per_minute":200}
				""".formatted(name))).andExpect(status().isCreated()));
		return new Created(body.get("client_id").asString(), body.get("client_secret").asString());
	}

	private EspiColumns espiColumns(String clientId) {
		return jdbcTemplate().queryForObject("""
				SELECT c.security_level, c.client_status, c.rate_limit_per_minute, e.security_classification,
				       e.certification_status, e.third_party_application_description
				FROM oauth2_registered_client c JOIN espi_application_info e ON e.client_id = c.client_id
				WHERE c.client_id = ?""",
				(rs, row) -> new EspiColumns(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4),
						rs.getString(5), rs.getString(6)),
				clientId);
	}

	private ResultActions requestToken(Created client) throws Exception {
		return mockMvc().perform(post("/oauth2/token").with(httpBasic(client.clientId(), client.secret()))
				.param("grant_type", "client_credentials").param("scope", "FB=34_35"));
	}

	private String token(Created client) throws Exception {
		return json(requestToken(client).andExpect(status().isOk())).get("access_token").asString();
	}

	/** A client that only introspects, so the tokens checked are not its own. */
	private Created introspector() {
		String clientId = "introspector-344-" + UUID.randomUUID().toString().substring(0, 8);
		registeredClientRepository().save(RegisteredClient.withId(UUID.randomUUID().toString())
				.clientId(clientId)
				.clientSecret("{noop}" + clientId + "-secret")
				.clientIdIssuedAt(Instant.now())
				.clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
				.authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
				.scope("DataCustodian_Admin_Access")
				.clientSettings(ClientSettings.builder().build())
				.tokenSettings(TokenSettings.builder().accessTokenFormat(OAuth2TokenFormat.REFERENCE).build())
				.build());
		return new Created(clientId, clientId + "-secret");
	}

	private boolean active(Created introspector, String token) throws Exception {
		return json(mockMvc().perform(post("/oauth2/introspect")
						.with(httpBasic(introspector.clientId(), introspector.secret())).param("token", token))
				.andExpect(status().isOk())).get("active").asBoolean();
	}

	private void setStatus(String clientId, String status) throws Exception {
		asAdmin(put(CLIENTS + "/" + clientId + "/status").content("{\"status\":\"" + status + "\"}"))
				.andExpect(status().isOk());
	}

	@Test
	@DisplayName("#344: create, suspend, reactivate, update, revoke the tokens of and delete a client through the API")
	default void clientLifecycle() throws Exception {
		Created client = create("Lifecycle 344");
		Created introspector = introspector();
		// #351: every ESPI column the create writes is stored, on PostgreSQL's enum columns too
		assertThat(espiColumns(client.clientId())).isEqualTo(new EspiColumns("high", "active", 200, "confidential",
				"gba_certified", "#344 integration test client"));
		String first = token(client);

		setStatus(client.clientId(), "suspended");
		requestToken(client).andExpect(status().isUnauthorized());
		setStatus(client.clientId(), "active");
		String second = token(client);

		// #351: the update's security level, on PostgreSQL's enum column too, and the list filtered by it
		asAdmin(put(CLIENTS + "/" + client.clientId())
				.content("{\"security_level\":\"maximum\",\"rate_limit_per_minute\":50}"))
				.andExpect(status().isOk());
		assertThat(espiColumns(client.clientId())).returns("maximum", EspiColumns::securityLevel)
				.returns(50, EspiColumns::rateLimitPerMinute);
		asAdmin(get(CLIENTS).queryParam("securityLevel", "maximum").queryParam("search", client.clientId()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.total_elements").value(1))
				.andExpect(jsonPath("$.clients[0].client_id").value(client.clientId()));

		// #349: both tokens' authorizations are deleted, so neither introspects as active; the client stays
		asAdmin(delete(CLIENTS + "/" + client.clientId() + "/tokens"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.authorizations_deleted").value(2));
		assertThat(new boolean[] {active(introspector, first), active(introspector, second)})
				.containsExactly(false, false);
		assertThat(jdbcTemplate().queryForObject(
				"SELECT COUNT(*) FROM oauth2_audit_log WHERE event_type = 'client_tokens_revoked' AND client_id = ?",
				Integer.class, client.clientId())).isEqualTo(1);
		requestToken(client).andExpect(status().isOk());

		asAdmin(delete(CLIENTS + "/" + client.clientId())).andExpect(status().isOk());
		asAdmin(get(CLIENTS + "/" + client.clientId())).andExpect(status().isNotFound());
		assertThat(jdbcTemplate().queryForObject("SELECT COUNT(*) FROM espi_application_info WHERE client_id = ?",
				Integer.class, client.clientId())).isZero();
	}

	@Test
	@DisplayName("#348: an update, status change or token revocation of a deleted client is 404, and brings nothing back")
	default void deletedClientIsNotFound() throws Exception {
		Created client = create("Deleted 344");
		asAdmin(delete(CLIENTS + "/" + client.clientId())).andExpect(status().isOk());

		asAdmin(put(CLIENTS + "/" + client.clientId()).content("{\"client_name\":\"Back\"}"))
				.andExpect(status().isNotFound());
		asAdmin(put(CLIENTS + "/" + client.clientId() + "/status").content("{\"status\":\"active\"}"))
				.andExpect(status().isNotFound());
		asAdmin(delete(CLIENTS + "/" + client.clientId() + "/tokens")).andExpect(status().isNotFound());
		assertThat(registeredClientRepository().findByClientId(client.clientId())).isNull();
	}
}
