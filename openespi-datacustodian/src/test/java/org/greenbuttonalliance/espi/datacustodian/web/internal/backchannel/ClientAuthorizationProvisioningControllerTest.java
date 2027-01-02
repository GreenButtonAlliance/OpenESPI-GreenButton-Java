/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel;

import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationCommand;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationResult;
import org.greenbuttonalliance.espi.common.service.ProvisioningRefusedException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code POST /internal/backchannel/v1/client-authorizations} (#202): the AS asks the DC for a Third Party client
 * access token's Authorization and Bulk Subscription(s). The service is mocked; these tests cover the wire shape,
 * the refusals (each with only the service's fixed message, never the request's values) and the back-channel
 * credential.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Client-authorizations back-channel (#202)")
class ClientAuthorizationProvisioningControllerTest {

	private static final String PATH = "/internal/backchannel/v1/client-authorizations";
	private static final String CLIENT_ID = "as-backchannel";
	private static final String CLIENT_SECRET = "dev-only-backchannel-secret-not-for-deployment";
	private static final String RESOURCE_BASE = "https://dc.example.com/DataCustodian/espi/1_1/resource";

	private static final String GRANT_KEY = "4d1f6a3c-9b2e-5c7d-8e1f-2a3b4c5d6e7f";
	private static final UUID AUTHORIZATION_ID = UUID.fromString("0b7e2c4d-6f81-5a93-b5c7-d9e1f3a5b7c9");
	private static final UUID BULK_ID = UUID.fromString("1c8f3d5e-7a92-5ba4-86d8-eaf2a4b6c8da");
	private static final UUID CUSTOMER_BULK_ID = UUID.fromString("2d904e6f-8ba3-5cb5-97e9-fb03b5c7d9eb");

	@Autowired private MockMvc mockMvc;
	@Autowired private ObjectMapper objectMapper;

	@MockitoBean private ClientAuthorizationProvisioningService provisioningService;

	@ParameterizedTest(name = "{0}")
	@CsvSource({"FB=34_35, true, false", "FB=66_67, false, true", "FB=34_35_66_67, true, true"})
	@DisplayName("201 with the Authorization id and the URIs the scope needs; the request reaches the service as sent")
	void provisionsEachScope(String scope, boolean energy, boolean customer) throws Exception {
		String resourceUri = energy ? RESOURCE_BASE + "/Batch/Bulk/" + BULK_ID : null;
		String customerResourceUri = customer ? RESOURCE_BASE + "/Batch/Bulk/" + CUSTOMER_BULK_ID : null;
		String authorizationUri = RESOURCE_BASE + "/Authorization/" + AUTHORIZATION_ID;
		when(provisioningService.provision(any(ClientAuthorizationCommand.class))).thenReturn(
				new ClientAuthorizationResult(AUTHORIZATION_ID, authorizationUri, resourceUri, customerResourceUri));

		mockMvc.perform(request(body(GRANT_KEY, "third_party", scope, "2030-01-01T00:00:00Z")))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.authorization_id").value(AUTHORIZATION_ID.toString()))
				.andExpect(jsonPath("$.authorization_uri").value(authorizationUri))
				.andExpect(energy ? jsonPath("$.resource_uri").value(resourceUri) : jsonPath("$.resource_uri").isEmpty())
				.andExpect(customer ? jsonPath("$.customer_resource_uri").value(customerResourceUri)
						: jsonPath("$.customer_resource_uri").isEmpty());

		ArgumentCaptor<ClientAuthorizationCommand> command = ArgumentCaptor.forClass(ClientAuthorizationCommand.class);
		verify(provisioningService).provision(command.capture());
		assertThat(command.getValue()).isEqualTo(new ClientAuthorizationCommand(GRANT_KEY, "third_party", scope,
				Instant.parse("2030-01-01T00:00:00Z")));
	}

	@Test
	@DisplayName("a service refusal is 400 invalid_request with the service's fixed message only")
	void serviceRefusalIs400WithItsFixedMessage() throws Exception {
		when(provisioningService.provision(any(ClientAuthorizationCommand.class)))
				.thenThrow(new ProvisioningRefusedException("client_id is not registered"));

		String response = mockMvc.perform(request(body(GRANT_KEY, "secret-looking-client", "FB=34_35",
						"2030-01-01T00:00:00Z")))
				.andExpect(status().isBadRequest())
				.andExpect(content().json("""
						{"error":"invalid_request","error_description":"client_id is not registered"}""", true))
				.andReturn().getResponse().getContentAsString();

		assertThat(response).doesNotContain("secret-looking-client", GRANT_KEY);
	}

	@Test
	@DisplayName("two first calls with one grant key: the losing save is 409, with a fixed message and no exception text")
	void aConcurrentDuplicateIs409() throws Exception {
		when(provisioningService.provision(any(ClientAuthorizationCommand.class)))
				.thenThrow(new DataIntegrityViolationException("Duplicate entry '" + GRANT_KEY + "' for key correlation_id"));

		String response = mockMvc.perform(request(body(GRANT_KEY, "third_party", "FB=34_35", "2030-01-01T00:00:00Z")))
				.andExpect(status().isConflict())
				.andExpect(content().json("""
						{"error":"invalid_request","error_description":"grant_key is already bound to another grant"}""",
						true))
				.andReturn().getResponse().getContentAsString();

		assertThat(response).doesNotContain(GRANT_KEY, "Duplicate", "correlation_id");
	}

	@Test
	@DisplayName("any other database failure is 500, not 409, with a fixed body and no exception text")
	void anotherDatabaseFailureIs500() throws Exception {
		when(provisioningService.provision(any(ClientAuthorizationCommand.class)))
				.thenThrow(new CannotAcquireLockException("lock wait timeout on authorizations for " + GRANT_KEY));

		String response = mockMvc.perform(request(body(GRANT_KEY, "third_party", "FB=34_35", "2030-01-01T00:00:00Z")))
				.andExpect(status().isInternalServerError())
				.andExpect(content().json("""
						{"error":"server_error","error_description":"The request could not be recorded"}""",
						true))
				.andReturn().getResponse().getContentAsString();

		assertThat(response).doesNotContain(GRANT_KEY, "lock", "authorizations");
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({"grant_key, grantKey", "client_id, clientId", "scope, scope", "expires_at, expiresAt"})
	@DisplayName("a missing field fails bean validation on that field (not JSON parsing): 400, the service is not called")
	void aMissingFieldIs400(String field, String property) throws Exception {
		Map<String, String> fields = new LinkedHashMap<>(Map.of("grant_key", GRANT_KEY, "client_id", "third_party",
				"scope", "FB=34_35", "expires_at", "2030-01-01T00:00:00Z"));
		fields.remove(field);

		Exception resolved = mockMvc.perform(request(objectMapper.writeValueAsString(fields)))
				.andExpect(status().isBadRequest())
				.andReturn().getResolvedException();

		assertThat(resolved).isInstanceOfSatisfying(MethodArgumentNotValidException.class, invalid ->
				assertThat(invalid.getBindingResult().getFieldErrors())
						.singleElement()
						.returns(property, FieldError::getField));
		verifyNoInteractions(provisioningService);
	}

	@Test
	@DisplayName("a blank or over-64-character grant_key is 400 and the service is not called")
	void aBlankOrLongGrantKeyIs400() throws Exception {
		mockMvc.perform(request(body("", "third_party", "FB=34_35", "2030-01-01T00:00:00Z")))
				.andExpect(status().isBadRequest());
		mockMvc.perform(request(body("g".repeat(65), "third_party", "FB=34_35", "2030-01-01T00:00:00Z")))
				.andExpect(status().isBadRequest());
		verifyNoInteractions(provisioningService);
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {"+10000-01-01T00:00:00Z", "+1000000000-12-31T23:59:59Z"})
	@DisplayName("an expires_at after year 9999 is 400, as on the other endpoints, and the service is not called")
	void anExpiryAfterYear9999Is400(String expiresAt) throws Exception {
		mockMvc.perform(request(body(GRANT_KEY, "third_party", "FB=34_35", expiresAt)))
				.andExpect(status().isBadRequest())
				.andExpect(content().json("""
						{"error":"invalid_request","error_description":"The request is not valid"}""", true));
		verifyNoInteractions(provisioningService);
	}

	@Test
	@DisplayName("an expires_at at the last second of year 9999 reaches the service")
	void anExpiryAtTheEndOfYear9999IsAccepted() throws Exception {
		when(provisioningService.provision(any(ClientAuthorizationCommand.class))).thenReturn(
				new ClientAuthorizationResult(AUTHORIZATION_ID, RESOURCE_BASE + "/Authorization/" + AUTHORIZATION_ID,
						RESOURCE_BASE + "/Batch/Bulk/" + BULK_ID, null));

		mockMvc.perform(request(body(GRANT_KEY, "third_party", "FB=34_35", "9999-12-31T23:59:59Z")))
				.andExpect(status().isCreated());
	}

	@Test
	@DisplayName("without the back-channel credential, or with a wrong one, 401 and the service is not called")
	void withoutCredentialsIs401() throws Exception {
		String body = body(GRANT_KEY, "third_party", "FB=34_35", "2030-01-01T00:00:00Z");

		mockMvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(post(PATH).with(httpBasic(CLIENT_ID, "nope")).contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(provisioningService);
	}

	private static MockHttpServletRequestBuilder request(String body) {
		return post(PATH).with(httpBasic(CLIENT_ID, CLIENT_SECRET)).contentType(MediaType.APPLICATION_JSON).content(body);
	}

	private static String body(String grantKey, String clientId, String scope, String expiresAt) {
		return """
				{
				  "grant_key": "%s",
				  "client_id": "%s",
				  "scope": "%s",
				  "expires_at": "%s"
				}""".formatted(grantKey, clientId, scope, expiresAt);
	}
}
