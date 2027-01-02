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
import org.greenbuttonalliance.espi.common.service.ProvisioningRefusedException;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService;
import org.greenbuttonalliance.espi.datacustodian.EspiLogs;
import org.greenbuttonalliance.espi.datacustodian.registration.ApplicationRegistrationService;
import org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;
import org.mockito.stubbing.Stubber;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.CannotCreateTransactionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every back-channel endpoint answers a failure with one fixed body, and no request value reaches the answer or the
 * log, whoever wrote the exception (#384, #443, #457).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Back-channel error answers (#384, #443, #457)")
class BackchannelErrorAnswersTest {

	/** In every request, and in every exception thrown here. */
	private static final String GRANT_KEY = RegistrationRequests.GRANT_KEY;

	private static final String INVALID = """
			{"error":"invalid_request","error_description":"The request is not valid"}""";
	private static final String FAILED = """
			{"error":"server_error","error_description":"The request could not be recorded"}""";

	@RegisterExtension private final EspiLogs logs = new EspiLogs();

	@Autowired private MockMvc mockMvc;

	@MockitoBean private SubscriptionProvisioningService subscriptions;
	@MockitoBean private ClientAuthorizationProvisioningService clientAuthorizations;
	@MockitoBean private ApplicationRegistrationService registrations;

	enum Endpoint {
		SUBSCRIPTIONS("subscriptions", """
				{"correlation_id": "%s", "client_id": "test-tp", "granted_scope": "FB=4_5_15",
				 "retail_customer_id": "89b48a80-4453-5af4-beec-f80e151886f9", "selected_usage_point_ids": [],
				 "authorized_period": {"start": 1801476000, "duration": 31536000},
				 "expires_at": "2027-02-01T11:00:00Z"}""".formatted(GRANT_KEY)),
		CLIENT_AUTHORIZATIONS("client-authorizations", """
				{"grant_key": "%s", "client_id": "test-tp", "scope": "FB=34_35",
				 "expires_at": "2030-01-01T00:00:00Z"}""".formatted(GRANT_KEY)),
		TOKEN_ISSUED("authorizations/token-issued", """
				{"correlation_id": "%s"}""".formatted(GRANT_KEY)),
		TOKEN_REFRESHED("authorizations/token-refreshed", """
				{"correlation_id": "%s", "expires_at": "2027-02-01T11:00:00Z"}""".formatted(GRANT_KEY)),
		REVOKED("authorizations/revoked", """
				{"correlation_id": "%s"}""".formatted(GRANT_KEY)),
		APPLICATION_INFORMATION("application-information", RegistrationRequests.application().toString()),
		REGISTRATION_TOKENS("registration-tokens",
				RegistrationRequests.token().put("grant_key", GRANT_KEY).toString());

		private final String path;
		private final String body;

		Endpoint(String path, String body) {
			this.path = "/internal/backchannel/v1/" + path;
			this.body = body;
		}

		/** A grant key longer than 64 characters fails validation; the exception holds it as the rejected value. */
		String bodyWithAnOverlongGrantKey() {
			return body.replace(GRANT_KEY, GRANT_KEY + "0".repeat(64));
		}
	}

	@ParameterizedTest
	@EnumSource
	@DisplayName("a field that fails validation is the fixed 400, and its value is not logged")
	void anInvalidField(Endpoint endpoint) throws Exception {
		answers(request(endpoint).content(endpoint.bodyWithAnOverlongGrantKey()), 400, INVALID);

		assertThat(logs.all()).noneMatch(line -> line.contains(GRANT_KEY));
		verifyNoServiceCall();
	}

	@ParameterizedTest
	@EnumSource
	@DisplayName("a body that cannot be read is the fixed 400, and it is not logged")
	void anUnreadableBody(Endpoint endpoint) throws Exception {
		answers(request(endpoint).content("[\"" + GRANT_KEY + "\"]"), 400, INVALID);

		assertThat(logs.all()).noneMatch(line -> line.contains(GRANT_KEY));
		verifyNoServiceCall();
	}

	@ParameterizedTest
	@EnumSource
	@DisplayName("another content type is the fixed 400")
	void anotherContentType(Endpoint endpoint) throws Exception {
		answers(request(endpoint).contentType(MediaType.TEXT_PLAIN).content(endpoint.body), 400, INVALID);

		verifyNoServiceCall();
	}

	@ParameterizedTest
	@EnumSource
	@DisplayName("a refusal the service knows is 400 with its fixed text, logged in one line")
	void aKnownRefusal(Endpoint endpoint) throws Exception {
		fail(endpoint, new ProvisioningRefusedException("client_id is not registered"));

		answers(request(endpoint).content(endpoint.body), 400, """
				{"error":"invalid_request","error_description":"client_id is not registered"}""");

		assertThat(logs.aboveDebug()).filteredOn(line -> line.contains("client_id is not registered")).hasSize(1);
		assertThat(logs.all()).noneMatch(line -> line.contains(GRANT_KEY));
	}

	@ParameterizedTest
	@EnumSource
	@DisplayName("an unexpected IllegalArgumentException is the fixed 400; the log names its class, not its message")
	void anUnexpectedIllegalArgument(Endpoint endpoint) throws Exception {
		fail(endpoint, new NumberFormatException("For input string: \"" + GRANT_KEY + "\""));

		answers(request(endpoint).content(endpoint.body), 400, INVALID);

		assertThat(logs.aboveDebug()).filteredOn(line -> line.contains("NumberFormatException")).hasSize(1);
		assertThat(logs.all()).noneMatch(line -> line.contains(GRANT_KEY));
	}

	@ParameterizedTest
	@EnumSource
	@DisplayName("a database failure is the fixed 500; the log names its class, not its message")
	void aDatabaseFailure(Endpoint endpoint) throws Exception {
		fail(endpoint, new CannotAcquireLockException("lock wait timeout for " + GRANT_KEY));

		answers(request(endpoint).content(endpoint.body), 500, FAILED);

		assertThat(logs.aboveDebug()).filteredOn(line -> line.contains("CannotAcquireLockException")).hasSize(1);
		assertThat(logs.all()).noneMatch(line -> line.contains(GRANT_KEY));
	}

	@ParameterizedTest
	@EnumSource
	@DisplayName("a database that cannot be reached is the fixed 500")
	void aLostConnection(Endpoint endpoint) throws Exception {
		fail(endpoint, new CannotCreateTransactionException("no connection to db.internal"));

		answers(request(endpoint).content(endpoint.body), 500, FAILED);

		assertThat(logs.all()).noneMatch(line -> line.contains("db.internal"));
	}

	@ParameterizedTest
	@EnumSource
	@DisplayName("any other failure is the fixed 500; the log names its class and the place, not its message")
	void anyOtherFailure(Endpoint endpoint) throws Exception {
		fail(endpoint, new IllegalStateException("no row for " + GRANT_KEY));

		answers(request(endpoint).content(endpoint.body), 500, FAILED);

		assertThat(logs.aboveDebug()).filteredOn(line -> line.contains("IllegalStateException")).singleElement().asString()
				.containsPattern("IllegalStateException at org\\.greenbuttonalliance\\.\\S+\\(\\w+\\.java:\\d+\\)");
		assertThat(logs.all()).noneMatch(line -> line.contains(GRANT_KEY));
	}

	private static MockHttpServletRequestBuilder request(Endpoint endpoint) {
		return post(endpoint.path)
				.with(httpBasic("as-backchannel", "dev-only-backchannel-secret-not-for-deployment"))
				.contentType(MediaType.APPLICATION_JSON);
	}

	private void answers(MockHttpServletRequestBuilder request, int expectedStatus, String expectedJson)
			throws Exception {
		mockMvc.perform(request)
				.andExpect(status().is(expectedStatus))
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(content().json(expectedJson, true));
	}

	private void fail(Endpoint endpoint, RuntimeException failure) {
		Stubber failing = doThrow(failure);
		switch (endpoint) {
			case SUBSCRIPTIONS -> failing.when(subscriptions).provisionFromGrant(any());
			case CLIENT_AUTHORIZATIONS -> failing.when(clientAuthorizations).provision(any());
			case TOKEN_ISSUED -> failing.when(subscriptions).activateCustomerGrant(any());
			case TOKEN_REFRESHED -> failing.when(subscriptions).recordTokenRefresh(any(), any(), any());
			case REVOKED -> failing.when(subscriptions).revokeCustomerGrant(any());
			case APPLICATION_INFORMATION -> failing.when(registrations).register(any());
			case REGISTRATION_TOKENS -> failing.when(registrations).replaceToken(any());
		}
	}

	private void verifyNoServiceCall() {
		Mockito.verifyNoInteractions(subscriptions, clientAuthorizations, registrations);
	}
}
