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

import org.greenbuttonalliance.espi.common.service.ProvisioningRefusedException;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService.SubscriptionProvisionCommand;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService.SubscriptionProvisionResult;
import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockMvc tests for the AS&harr;DC back-channel endpoint and its dedicated security chain.
 * Verifies auth gating (HTTP Basic with the dedicated back-channel credential), happy-path
 * serialization, validation errors, and a service-level {@link ProvisioningRefusedException}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SubscriptionProvisioningControllerTest {

	private static final String CLIENT_ID = "as-backchannel";
	private static final String CLIENT_SECRET = "dev-only-backchannel-secret-not-for-deployment";
	/** The DC dev id of billing party id 4800000000001 (#368). */
	private static final UUID RETAIL_CUSTOMER_ID = UUID.fromString("89b48a80-4453-5af4-beec-f80e151886f9");

	@Autowired private MockMvc mockMvc;
	@Autowired private ObjectMapper objectMapper;

	@MockitoBean private SubscriptionProvisioningService provisioningService;

	@Test
	void provision_withValidCredentialsAndBody_returns201AndCanonicalUris() throws Exception {
		UUID authId = UUID.randomUUID();
		UUID subId = UUID.randomUUID();
		UUID upId = UUID.randomUUID();
		String resourceUri = "https://dc.example.com/espi/1_1/resource/Subscription/" + subId;
		String authUri = "https://dc.example.com/espi/1_1/resource/Authorization/" + authId;

		when(provisioningService.provisionFromGrant(any(SubscriptionProvisionCommand.class)))
				.thenReturn(new SubscriptionProvisionResult(
						authId, subId, null, resourceUri, authUri, null));

		String body = """
				{
				  "correlation_id": "corr-1",
				  "client_id": "test-tp",
				  "granted_scope": "FB=4_5_15",
				  "retail_customer_id": "89b48a80-4453-5af4-beec-f80e151886f9",
				  "selected_usage_point_ids": ["%s"],
				  "authorized_period": { "start": 1801476000, "duration": 31536000 },
				  "expires_at": "2027-02-01T11:00:00Z"
				}
				""".formatted(upId);

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.authorization_id").value(authId.toString()))
				.andExpect(jsonPath("$.resource_subscription_id").value(subId.toString()))
				.andExpect(jsonPath("$.resource_uri").value(resourceUri))
				.andExpect(jsonPath("$.authorization_uri").value(authUri))
				.andExpect(jsonPath("$.customer_subscription_id").doesNotExist())
				.andExpect(jsonPath("$.customer_resource_uri").doesNotExist());

		verify(provisioningService).provisionFromGrant(any(SubscriptionProvisionCommand.class));
	}

	@Test
	void provision_withAnUnsupportedContentType_isTheFixed400Body() throws Exception {
		String body = mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.TEXT_PLAIN).content("{}"))
				.andExpect(status().isBadRequest())
				.andReturn().getResponse().getContentAsString();

		assertThat(objectMapper.readTree(body)).isEqualTo(objectMapper.readTree(
				"{\"error\":\"invalid_request\",\"error_description\":\"The request is not valid\"}"));
		verifyNoInteractions(provisioningService);
	}

	@Test
	void provision_withoutCredentials_returns401AndDoesNotCallService() throws Exception {
		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(provisioningService);
	}

	@Test
	void provision_withWrongPassword_returns401() throws Exception {
		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, "nope"))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(provisioningService);
	}

	@Test
	void provision_withBlankRequiredField_returns400() throws Exception {
		String body = """
				{
				  "correlation_id": "",
				  "client_id": "test-tp",
				  "granted_scope": "FB=4_5_15",
				  "retail_customer_id": "89b48a80-4453-5af4-beec-f80e151886f9",
				  "selected_usage_point_ids": []
				}
				""";

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isBadRequest());
		verifyNoInteractions(provisioningService);
	}

	@Test
	void provision_withMissingRequiredField_returns400() throws Exception {
		String body = """
				{
				  "correlation_id": "corr-1",
				  "client_id": "test-tp",
				  "granted_scope": "FB=4_5_15",
				  "selected_usage_point_ids": []
				}
				""";

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isBadRequest());
		verifyNoInteractions(provisioningService);
	}

	/** #372: the Authorization id is derived from the correlation id, so a request without one is refused. */
	@Test
	void aMissingCorrelationIdIs400() throws Exception {
		String body = """
				{
				  "client_id": "test-tp",
				  "granted_scope": "FB=4_5_15",
				  "retail_customer_id": "89b48a80-4453-5af4-beec-f80e151886f9",
				  "selected_usage_point_ids": []
				}
				""";

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isBadRequest());
		verifyNoInteractions(provisioningService);
	}

	/** #372 checkpoint 2: the correlation id is the Authorization id's key, at most 64 characters. */
	@Test
	void aCorrelationIdLongerThan64CharactersIs400() throws Exception {
		String body = """
				{
				  "correlation_id": "%s",
				  "client_id": "test-tp",
				  "granted_scope": "FB=4_5_15",
				  "retail_customer_id": "89b48a80-4453-5af4-beec-f80e151886f9",
				  "selected_usage_point_ids": []
				}
				""".formatted("c".repeat(65));

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isBadRequest());
		verifyNoInteractions(provisioningService);
	}

	@Test
	void provision_whenServiceRejects_returns400WithErrorBody() throws Exception {
		when(provisioningService.provisionFromGrant(any(SubscriptionProvisionCommand.class)))
				.thenThrow(new ProvisioningRefusedException("Unknown client_id"));

		String body = requestWith("{ \"start\": 1801476000, \"duration\": 31536000 }", "\"2027-02-01T11:00:00Z\"");

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error").value("invalid_request"))
				.andExpect(jsonPath("$.error_description").value("Unknown client_id"));
	}

	@Test
	void requestDto_serializesUnderscoreCaseRoundTrip() throws Exception {
		// Sanity: confirm DTO round-trip uses snake_case (the AS↔DC contract is snake_case).
		String json = """
				{
				  "correlation_id": "corr-1",
				  "client_id": "test-tp",
				  "granted_scope": "FB=4",
				  "retail_customer_id": "89b48a80-4453-5af4-beec-f80e151886f9",
				  "selected_usage_point_ids": []
				}
				""";
		var parsed = objectMapper.readValue(json,
				org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.SubscriptionProvisionRequest.class);
		assertThat(parsed.correlationId()).isEqualTo("corr-1");
		assertThat(parsed.clientId()).isEqualTo("test-tp");
		assertThat(parsed.grantedScope()).isEqualTo("FB=4");
		assertThat(parsed.retailCustomerId()).isEqualTo(RETAIL_CUSTOMER_ID);
		assertThat(parsed.selectedUsagePointIds()).isEqualTo(List.of());
	}

	@Test
	void aUuidRetailCustomerIdProvisions() throws Exception {
		when(provisioningService.provisionFromGrant(any(SubscriptionProvisionCommand.class)))
				.thenReturn(new SubscriptionProvisionResult(UUID.randomUUID(), UUID.randomUUID(), null,
						"https://dc.example.com/r", "https://dc.example.com/a", null));

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(requestWithRetailCustomerId("\"" + RETAIL_CUSTOMER_ID + "\"")))
				.andExpect(status().isCreated());

		ArgumentCaptor<SubscriptionProvisionCommand> command = ArgumentCaptor.forClass(SubscriptionProvisionCommand.class);
		verify(provisioningService).provisionFromGrant(command.capture());
		assertThat(command.getValue().retailCustomerId()).isEqualTo(RETAIL_CUSTOMER_ID);
	}

	@Test
	void aNumericRetailCustomerIdIs400() throws Exception {
		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(requestWithRetailCustomerId("42")))
				.andExpect(status().isBadRequest());
		verifyNoInteractions(provisioningService);
	}

	private static String requestWithRetailCustomerId(String jsonValue) {
		return """
				{
				  "correlation_id": "corr-1",
				  "client_id": "test-tp",
				  "granted_scope": "FB=4_5_15",
				  "retail_customer_id": %s,
				  "selected_usage_point_ids": [],
				  "authorized_period": { "start": 1801476000, "duration": 31536000 },
				  "expires_at": "2027-02-01T11:00:00Z"
				}
				""".formatted(jsonValue);
	}

	/** A request with the given raw JSON for authorized_period and expires_at; {@code null} leaves the field out. */
	private static String requestWith(String period, String expiresAt) {
		return "{\"correlation_id\":\"corr-1\",\"client_id\":\"test-tp\",\"granted_scope\":\"FB=4_5_15\","
				+ "\"retail_customer_id\":\"" + RETAIL_CUSTOMER_ID + "\",\"selected_usage_point_ids\":[]"
				+ (period == null ? "" : ",\"authorized_period\":" + period)
				+ (expiresAt == null ? "" : ",\"expires_at\":" + expiresAt) + "}";
	}

	@Test
	void theTermAndTheExpiryReachTheService() throws Exception {
		when(provisioningService.provisionFromGrant(any(SubscriptionProvisionCommand.class)))
				.thenReturn(new SubscriptionProvisionResult(UUID.randomUUID(), UUID.randomUUID(), null,
						"https://dc.example.com/r", "https://dc.example.com/a", null));

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(requestWith("{\"start\":1801476000,\"duration\":0}", "\"2027-02-01T11:00:00Z\"")))
				.andExpect(status().isCreated());

		ArgumentCaptor<SubscriptionProvisionCommand> command = ArgumentCaptor.forClass(SubscriptionProvisionCommand.class);
		verify(provisioningService).provisionFromGrant(command.capture());
		assertThat(command.getValue()).returns(Instant.parse("2027-02-01T11:00:00Z"), SubscriptionProvisionCommand::expiresAt)
				.satisfies(c -> assertThat(c.authorizedPeriod())
						.returns(1801476000L, DateTimeInterval::getStart)
						.returns(0L, DateTimeInterval::getDuration));
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"{\"start\":1801476000}", "{\"duration\":31536000}", "{\"start\":-1,\"duration\":31536000}",
			"{\"start\":1801476000,\"duration\":-1}", "null", "{\"start\":\"x\",\"duration\":1}"})
	void aMissingOrNegativeTermIs400AndNeverReachesTheService(String period) throws Exception {
		expectFixedBadRequest(requestWith(period, "\"2027-02-01T11:00:00Z\""), "\"x\"");
		verifyNoInteractions(provisioningService);
	}

	/** No value past the last second of year 9999 (253402300799), so start + duration can never overflow. */
	@ParameterizedTest
	@ValueSource(strings = {
			"{\"start\":253402300800,\"duration\":0}", "{\"start\":1801476000,\"duration\":253402300800}",
			"{\"start\":9223372036854775807,\"duration\":9223372036854775807}"})
	void aTermValuePastYear9999Is400AndNeverReachesTheService(String period) throws Exception {
		expectFixedBadRequest(requestWith(period, "\"2027-02-01T11:00:00Z\""), "253402300800");
		verifyNoInteractions(provisioningService);
	}

	/** espi.xsd types the duration as UInt32 (#415): 4294967296 seconds is one too many. */
	@Test
	void aDurationBeyondUInt32IsTheFixed400AndNeverReachesTheService() throws Exception {
		expectFixedBadRequest(requestWith("{\"start\":1801476000,\"duration\":4294967296}", "\"2027-02-01T11:00:00Z\""),
				"4294967296");
		verifyNoInteractions(provisioningService);
	}

	@Test
	void aDurationOfExactlyUInt32MaxIsAccepted() throws Exception {
		when(provisioningService.provisionFromGrant(any(SubscriptionProvisionCommand.class)))
				.thenReturn(new SubscriptionProvisionResult(UUID.randomUUID(), UUID.randomUUID(), null,
						"https://dc.example.com/r", "https://dc.example.com/a", null));

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(requestWith("{\"start\":1801476000,\"duration\":4294967295}", "\"2027-02-01T11:00:00Z\"")))
				.andExpect(status().isCreated());

		ArgumentCaptor<SubscriptionProvisionCommand> command = ArgumentCaptor.forClass(SubscriptionProvisionCommand.class);
		verify(provisioningService).provisionFromGrant(command.capture());
		assertThat(command.getValue().authorizedPeriod()).returns(4_294_967_295L, DateTimeInterval::getDuration);
	}

	@Test
	void anExpiryAfterYear9999IsTheFixed400AndNeverReachesTheService() throws Exception {
		expectFixedBadRequest(requestWith("{\"start\":1801476000,\"duration\":0}", "\"+1000000000-01-01T00:00:00Z\""),
				"1000000000");
		verifyNoInteractions(provisioningService);
	}

	@Test
	void anExpiryAtTheLastSecondOfYear9999IsAccepted() throws Exception {
		when(provisioningService.provisionFromGrant(any(SubscriptionProvisionCommand.class)))
				.thenReturn(new SubscriptionProvisionResult(UUID.randomUUID(), UUID.randomUUID(), null,
						"https://dc.example.com/r", "https://dc.example.com/a", null));

		mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(requestWith("{\"start\":1801476000,\"duration\":0}", "\"9999-12-31T23:59:59Z\"")))
				.andExpect(status().isCreated());

		ArgumentCaptor<SubscriptionProvisionCommand> command = ArgumentCaptor.forClass(SubscriptionProvisionCommand.class);
		verify(provisioningService).provisionFromGrant(command.capture());
		assertThat(command.getValue())
				.returns(Instant.parse("9999-12-31T23:59:59Z"), SubscriptionProvisionCommand::expiresAt);
	}

	@Test
	void aRequestWithoutATermOrWithoutAnExpiryIs400() throws Exception {
		for (String body : List.of(requestWith(null, "\"2027-02-01T11:00:00Z\""),
				requestWith("{\"start\":1801476000,\"duration\":31536000}", null),
				requestWith("{\"start\":1801476000,\"duration\":31536000}", "\"not-an-instant\""))) {
			expectFixedBadRequest(body, "not-an-instant");
		}
		verifyNoInteractions(provisioningService);
	}

	/** The one fixed 400 body: no exception message, trace or rejected value, and not Boot's /error. */
	private void expectFixedBadRequest(String body, String rejectedValue) throws Exception {
		String response = mockMvc.perform(post("/internal/backchannel/v1/subscriptions")
						.with(httpBasic(CLIENT_ID, CLIENT_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isBadRequest())
				.andReturn().getResponse().getContentAsString();
		assertThat(response).doesNotContain("message", "trace", rejectedValue);
		assertThat(objectMapper.readValue(response, java.util.Map.class))
				.isEqualTo(java.util.Map.of("error", "invalid_request", "error_description", "The request is not valid"));
	}
}
