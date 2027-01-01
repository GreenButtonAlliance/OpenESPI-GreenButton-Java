/*
 * Copyright 2025-2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.greenbuttonalliance.espi.authserver.backchannel;

import org.greenbuttonalliance.espi.authserver.AuthserverLogs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

/**
 * MockRestServiceServer-driven coverage of {@link DataCustodianBackchannelClient}. Verifies the
 * wire request shape (URL, method, JSON body), happy-path response parsing, and the four failure
 * modes the client translates into {@link DataCustodianBackchannelException}.
 *
 * <p>The happy path is the AS <em>consumer</em> side of the AS↔DC back-channel wire contract
 * (Contract 1 of #150): it asserts the client emits exactly the shared
 * {@code contracts/backchannel-subscription-request.json} and correctly parses
 * {@code contracts/backchannel-subscription-response.json}. The DC provider test
 * ({@code BackchannelWireContractTest}) binds the same fixtures, so neither side can drift.</p>
 */
@DisplayName("DataCustodianBackchannelClient")
class DataCustodianBackchannelClientTest {

	private static final UUID UP_1 = UUID.fromString("00000000-0000-5000-8000-000000000001");
	private static final UUID AUTH_ID = UUID.fromString("11111111-1111-5111-8111-111111111111");
	private static final UUID RES_SUB_ID = UUID.fromString("22222222-2222-5222-8222-222222222222");
	private static final UUID CUST_SUB_ID = UUID.fromString("33333333-3333-5333-8333-333333333333");
	/** The DC's RetailCustomer id, sent as a JSON string (#368). */
	private static final String RETAIL_CUSTOMER_ID = "89b48a80-4453-5af4-beec-f80e151886f9";
	private static final String RESOURCE_BASE =
			"https://utilityapi.com/DataCustodian/espi/1_1/resource";

	@RegisterExtension
	final AuthserverLogs logs = new AuthserverLogs();

	private RestClient.Builder builder;
	private MockRestServiceServer server;
	private DataCustodianBackchannelClient client;

	@BeforeEach
	void setUp() {
		builder = RestClient.builder().baseUrl("http://dc.example");
		server = MockRestServiceServer.bindTo(builder).build();
		client = new DataCustodianBackchannelClient(builder.build());
	}

	@Test
	@DisplayName("refuses a missing or published secret outside the dev profiles (GHSA-4h4v-hh24-64hj)")
	void refusesAnUnsafeSecretOutsideTheDevProfiles() {
		MockEnvironment prod = new MockEnvironment();
		prod.setActiveProfiles("prod");
		assertThatThrownBy(() -> new DataCustodianBackchannelClient("http://dc.example", "as-backchannel", "", prod))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("espi.backchannel.client-secret is required (set ESPI_BACKCHANNEL_CLIENT_SECRET)");
		assertThatThrownBy(() -> new DataCustodianBackchannelClient("http://dc.example", "as-backchannel",
				"change-me-in-production", prod))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("published in the source repository");
	}

	@Test
	@DisplayName("accepts the dev secret in a dev profile")
	void acceptsTheDevSecretInADevProfile() {
		MockEnvironment local = new MockEnvironment();
		local.setActiveProfiles("local");
		assertThat(new DataCustodianBackchannelClient("http://dc.example", "as-backchannel",
				"dev-only-backchannel-secret-not-for-deployment", local)).isNotNull();
	}

	@Test
	@DisplayName("provisions and parses the response on 201 happy path (shared contract fixtures)")
	void happyPath() throws Exception {
		server.expect(requestTo("http://dc.example/internal/backchannel/v1/subscriptions"))
				.andExpect(method(org.springframework.http.HttpMethod.POST))
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				// AS consumer must emit exactly the shared request contract.
				// STRICT (#415): authorized_period and expires_at are part of the pinned contract.
				.andExpect(content().json(readContract("backchannel-subscription-request.json"), JsonCompareMode.STRICT))
				.andRespond(withStatus(HttpStatus.CREATED)
						.contentType(MediaType.APPLICATION_JSON)
						// ...and correctly parse the shared response contract.
						.body(readContract("backchannel-subscription-response.json")));

		BackchannelResponse response = client.provision(new BackchannelRequest(
				"corr-7f3a1c20", "third_party",
				"FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
				RETAIL_CUSTOMER_ID, List.of(UP_1),
				new BackchannelRequest.AuthorizedPeriod(1_801_476_000L, 31_536_000L),
				Instant.parse("2027-02-01T11:00:00Z")));

		assertThat(response)
				.extracting(BackchannelResponse::authorizationId,
						BackchannelResponse::resourceSubscriptionId,
						BackchannelResponse::customerSubscriptionId,
						BackchannelResponse::resourceUri,
						BackchannelResponse::authorizationUri,
						BackchannelResponse::customerResourceUri)
				.containsExactly(AUTH_ID, RES_SUB_ID, CUST_SUB_ID,
						RESOURCE_BASE + "/Batch/Subscription/" + RES_SUB_ID,
						RESOURCE_BASE + "/Authorization/" + AUTH_ID,
						RESOURCE_BASE + "/Batch/RetailCustomer/" + RETAIL_CUSTOMER_ID);
		// #436, #438: of the DC's answer only the authorization id is logged, and never the grant's correlation id.
		assertThat(logs.aboveDebug()).singleElement().asString()
				.contains("third_party", AUTH_ID.toString())
				.doesNotContain(RESOURCE_BASE, "corr-7f3a1c20");

		server.verify();
	}

	@Test
	@DisplayName("#436: a 4xx response throws DataCustodianBackchannelException with the status, never the response body")
	void clientError() {
		server.expect(requestTo("http://dc.example/internal/backchannel/v1/subscriptions"))
				.andRespond(withStatus(HttpStatus.BAD_REQUEST)
						.contentType(MediaType.APPLICATION_JSON)
						.body("""
								{"error":"invalid_request","error_description":"granted_scope is missing"}
								"""));

		assertThatThrownBy(() -> client.provision(
				new BackchannelRequest("c", "tp", "", RETAIL_CUSTOMER_ID, List.of(), null, null)))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.failureCode()).isEqualTo("HTTP 400"))
				.hasMessage("DC back-channel 400 BAD_REQUEST");
	}

	@ParameterizedTest
	@ValueSource(strings = {"{\"authorization_id\":\"dc-private-detail\"}", "dc-private-detail"})
	@DisplayName("#436: an answer that cannot be read is an exception that quotes none of it, its stack trace included")
	void unreadableAnswer(String body) {
		server.expect(requestTo("http://dc.example/internal/backchannel/v1/subscriptions"))
				.andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(body));

		assertThatThrownBy(() -> client.provision(
				new BackchannelRequest("c", "tp", "FB_1", RETAIL_CUSTOMER_ID, List.of(), null, null)))
				.isInstanceOf(DataCustodianBackchannelException.class)
				.hasMessageStartingWith("DC back-channel answer could not be read (")
				.satisfies(e -> assertThat(stackTrace(e)).doesNotContain("dc-private-detail"));
	}

	private static String stackTrace(Throwable e) {
		StringWriter trace = new StringWriter();
		e.printStackTrace(new PrintWriter(trace));
		return trace.toString();
	}

	@Test
	@DisplayName("5xx response throws DataCustodianBackchannelException")
	void serverError() {
		server.expect(requestTo("http://dc.example/internal/backchannel/v1/subscriptions"))
				.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
						.contentType(MediaType.APPLICATION_JSON)
						.body("{\"error\":\"internal\"}"));

		assertThatThrownBy(() -> client.provision(
				new BackchannelRequest("c", "tp", "FB_1", RETAIL_CUSTOMER_ID, List.of(), null, null)))
				.isInstanceOf(DataCustodianBackchannelException.class)
				.hasMessageContaining("500");
	}

	@Test
	@DisplayName("non-standard status (e.g. 418) still surfaces as exception")
	void unexpectedStatus() {
		server.expect(requestTo("http://dc.example/internal/backchannel/v1/subscriptions"))
				.andRespond(withRawStatus(418).body("no coffee"));

		assertThatThrownBy(() -> client.provision(
				new BackchannelRequest("c", "tp", "FB_1", RETAIL_CUSTOMER_ID, List.of(), null, null)))
				.isInstanceOf(DataCustodianBackchannelException.class)
				.hasMessageContaining("418");
	}

	// --- POST /internal/backchannel/v1/client-authorizations (#202) -------------------------------------------
	// The AS cannot reference the DC's records, so both sides bind to the shared contracts/ fixtures: the DC's
	// BackchannelWireContractTest reads the same two files.

	private static final String CLIENT_AUTHORIZATIONS_URL = "http://dc.example/internal/backchannel/v1/client-authorizations";

	private static final String CLIENT_AUTHORIZATION_REQUEST = loadContract("backchannel-client-authorization-request.json");

	private static final String CLIENT_AUTHORIZATION_RESPONSE = loadContract("backchannel-client-authorization-response.json");

	private static String loadContract(String name) {
		try {
			return readContract(name);
		}
		catch (Exception e) {
			throw new IllegalStateException("cannot read contract " + name, e);
		}
	}

	private static ClientAuthorizationBackchannelRequest clientAuthorizationRequest() {
		return new ClientAuthorizationBackchannelRequest("4d1f6a3c-9b2e-5c7d-8e1f-2a3b4c5d6e7f", "third_party",
				"FB=34_35_66_67", Instant.parse("2030-01-01T00:00:00Z"));
	}

	@Test
	@DisplayName("client-authorizations: posts exactly the pinned request JSON and parses the pinned 201 response")
	void provisionClientWireContract() {
		server.expect(requestTo(CLIENT_AUTHORIZATIONS_URL))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(content().json(CLIENT_AUTHORIZATION_REQUEST, JsonCompareMode.STRICT))
				.andRespond(withStatus(HttpStatus.CREATED)
						.contentType(MediaType.APPLICATION_JSON)
						.body(CLIENT_AUTHORIZATION_RESPONSE));

		ClientAuthorizationBackchannelResponse response = client.provisionClient(clientAuthorizationRequest());

		assertThat(response).isEqualTo(new ClientAuthorizationBackchannelResponse(AUTH_ID,
				RESOURCE_BASE + "/Authorization/" + AUTH_ID,
				RESOURCE_BASE + "/Batch/Bulk/" + RES_SUB_ID,
				RESOURCE_BASE + "/Batch/Bulk/" + CUST_SUB_ID));
		server.verify();
	}

	@Test
	@DisplayName("client-authorizations: a null URI in the response is read as null")
	void provisionClientReadsNullUri() {
		server.expect(requestTo(CLIENT_AUTHORIZATIONS_URL))
				.andRespond(withStatus(HttpStatus.CREATED)
						.contentType(MediaType.APPLICATION_JSON)
						.body("""
								{"authorization_id":"11111111-1111-5111-8111-111111111111","authorization_uri":"https://utilityapi.com/DataCustodian/espi/1_1/resource/Authorization/11111111-1111-5111-8111-111111111111","resource_uri":null,"customer_resource_uri":"https://utilityapi.com/DataCustodian/espi/1_1/resource/Batch/Bulk/33333333-3333-5333-8333-333333333333"}"""));

		assertThat(client.provisionClient(clientAuthorizationRequest()))
				.isEqualTo(new ClientAuthorizationBackchannelResponse(AUTH_ID,
						RESOURCE_BASE + "/Authorization/" + AUTH_ID,
						null,
						RESOURCE_BASE + "/Batch/Bulk/" + CUST_SUB_ID));
	}

	@Test
	@DisplayName("client-authorizations: uses the same Basic credentials as the subscriptions call")
	void provisionClientSendsBasicAuth() {
		RestClient.Builder authBuilder = RestClient.builder().baseUrl("http://dc.example");
		MockRestServiceServer authServer = MockRestServiceServer.bindTo(authBuilder).build();
		String expected = "Basic " + Base64.getEncoder().encodeToString(
				"as-backchannel:dev-only-backchannel-secret-not-for-deployment".getBytes(StandardCharsets.UTF_8));
		authServer.expect(requestTo(CLIENT_AUTHORIZATIONS_URL))
				.andExpect(header(HttpHeaders.AUTHORIZATION, expected))
				.andRespond(withStatus(HttpStatus.CREATED)
						.contentType(MediaType.APPLICATION_JSON)
						.body(CLIENT_AUTHORIZATION_RESPONSE));

		DataCustodianBackchannelClient authClient = new DataCustodianBackchannelClient(
				DataCustodianBackchannelClient.basicAuthenticated(authBuilder, "as-backchannel",
						"dev-only-backchannel-secret-not-for-deployment").build());
		authClient.provisionClient(clientAuthorizationRequest());

		authServer.verify();
	}

	@Test
	@DisplayName("client-authorizations: a 400 with Spring Boot's default error body is an exception")
	void provisionClientBadRequest() {
		server.expect(requestTo(CLIENT_AUTHORIZATIONS_URL))
				.andRespond(withStatus(HttpStatus.BAD_REQUEST)
						.contentType(MediaType.APPLICATION_JSON)
						.body("{\"timestamp\":\"2026-12-10T00:00:00Z\",\"status\":400,\"error\":\"Bad Request\",\"path\":\"/internal/backchannel/v1/client-authorizations\"}"));

		assertThatThrownBy(() -> client.provisionClient(clientAuthorizationRequest()))
				.isInstanceOf(DataCustodianBackchannelException.class)
				.hasMessageContaining("400");
	}

	@Test
	@DisplayName("client-authorizations: 409 (grant key already bound) and 500 are exceptions")
	void provisionClientConflictAndServerError() {
		server.expect(requestTo(CLIENT_AUTHORIZATIONS_URL))
				.andRespond(withStatus(HttpStatus.CONFLICT));
		server.expect(requestTo(CLIENT_AUTHORIZATIONS_URL))
				.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
						.contentType(MediaType.APPLICATION_JSON)
						.body("{\"error\":\"server_error\"}"));

		assertThatThrownBy(() -> client.provisionClient(clientAuthorizationRequest()))
				.isInstanceOf(DataCustodianBackchannelException.class)
				.hasMessageContaining("409");
		assertThatThrownBy(() -> client.provisionClient(clientAuthorizationRequest()))
				.isInstanceOf(DataCustodianBackchannelException.class)
				.hasMessageContaining("500");
	}

	@Test
	@DisplayName("client-authorizations: an I/O failure is an exception")
	void provisionClientTransportFailure() {
		server.expect(requestTo(CLIENT_AUTHORIZATIONS_URL))
				.andRespond(request -> {
					throw new IOException("connection reset");
				});

		assertThatThrownBy(() -> client.provisionClient(clientAuthorizationRequest()))
				.isInstanceOf(DataCustodianBackchannelException.class)
				.hasMessageContaining("transport failure");
	}

	@Test
	@DisplayName("client-authorizations: a 201 with no body is an exception")
	void provisionClientEmptyBody() {
		server.expect(requestTo(CLIENT_AUTHORIZATIONS_URL))
				.andRespond(withStatus(HttpStatus.CREATED));

		assertThatThrownBy(() -> client.provisionClient(clientAuthorizationRequest()))
				.isInstanceOf(DataCustodianBackchannelException.class)
				.hasMessageContaining("empty response body");
	}

	// --- POST /internal/backchannel/v1/authorizations/token-refreshed (#415) ---------------------------------------

	private static final String TOKEN_REFRESHED_URL =
			"http://dc.example/internal/backchannel/v1/authorizations/token-refreshed";

	private static TokenRefreshedBackchannelRequest tokenRefreshedRequest() {
		return new TokenRefreshedBackchannelRequest("corr-7f3a1c20", Instant.parse("2027-02-01T11:00:00Z"));
	}

	@Test
	@DisplayName("token-refreshed: posts exactly the pinned request JSON and accepts 204 No Content")
	void tokenRefreshedWireContract() throws Exception {
		server.expect(requestTo(TOKEN_REFRESHED_URL))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(content().json(readContract("backchannel-token-refreshed-request.json"), JsonCompareMode.STRICT))
				.andRespond(withStatus(HttpStatus.NO_CONTENT));

		client.tokenRefreshed(tokenRefreshedRequest());

		server.verify();
	}

	/** The Data Custodian's own fixed 404 body (the only 404 that means the grant ended). */
	private static final String DC_NOT_FOUND_BODY =
			"{\"error\":\"not_found\",\"error_description\":\"The request cannot be processed\"}";

	@Test
	@DisplayName("token-refreshed: the DC's own 404 means the grant has ended at the DC (isGrantEnded)")
	void tokenRefreshedNotFoundIsGrantEnded() {
		server.expect(requestTo(TOKEN_REFRESHED_URL))
				.andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
						.body(DC_NOT_FOUND_BODY));

		assertThatThrownBy(() -> client.tokenRefreshed(tokenRefreshedRequest()))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isTrue())
				.hasMessageContaining("404");
	}

	@Test
	@DisplayName("token-refreshed: a plain 404 (a proxy or a wrong path) is a failure, not an ended grant")
	void tokenRefreshedPlainNotFoundIsNotGrantEnded() {
		server.expect(requestTo(TOKEN_REFRESHED_URL))
				.andRespond(withStatus(HttpStatus.NOT_FOUND));

		assertThatThrownBy(() -> client.tokenRefreshed(tokenRefreshedRequest()))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse())
				.hasMessageContaining("404");
	}

	@Test
	@DisplayName("a 404 to the subscriptions call is a failure, not an ended grant (only token-refreshed reads 404 that way)")
	void provisionNotFoundIsNotGrantEnded() {
		server.expect(requestTo("http://dc.example/internal/backchannel/v1/subscriptions"))
				.andRespond(withStatus(HttpStatus.NOT_FOUND));

		assertThatThrownBy(() -> client.provision(
				new BackchannelRequest("c", "tp", "FB_1", RETAIL_CUSTOMER_ID, List.of(), null, null)))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse())
				.hasMessageContaining("404");
	}

	@Test
	@DisplayName("token-refreshed: 400, 409 and 500 are failures, not an ended grant")
	void tokenRefreshedOtherErrorsAreNotGrantEnded() {
		for (HttpStatus status : List.of(HttpStatus.BAD_REQUEST, HttpStatus.CONFLICT, HttpStatus.INTERNAL_SERVER_ERROR)) {
			server.expect(requestTo(TOKEN_REFRESHED_URL)).andRespond(withStatus(status));
		}

		for (String code : List.of("400", "409", "500")) {
			assertThatThrownBy(() -> client.tokenRefreshed(tokenRefreshedRequest()))
					.as(code)
					.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
							e -> assertThat(e.isGrantEnded()).isFalse())
					.hasMessageContaining(code);
		}
		server.verify();
	}

	@Test
	@DisplayName("token-refreshed: a 2xx other than 204 is a failure (the contract is 204)")
	void tokenRefreshedOtherSuccessStatusIsFailure() {
		server.expect(requestTo(TOKEN_REFRESHED_URL))
				.andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{}"));

		assertThatThrownBy(() -> client.tokenRefreshed(tokenRefreshedRequest()))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse())
				.hasMessageContaining("200");
	}

	@Test
	@DisplayName("token-refreshed: an I/O failure is a failure, not an ended grant")
	void tokenRefreshedTransportFailure() {
		server.expect(requestTo(TOKEN_REFRESHED_URL))
				.andRespond(request -> {
					throw new IOException("connection reset");
				});

		assertThatThrownBy(() -> client.tokenRefreshed(tokenRefreshedRequest()))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse())
				.hasMessageContaining("transport failure");
	}

	@Test
	@DisplayName("token-refreshed: the request's toString leaves the correlation id out")
	void tokenRefreshedRequestToStringHidesCorrelationId() {
		assertThat(tokenRefreshedRequest().toString()).doesNotContain("corr-7f3a1c20");
	}

	private static final String APPLICATION_INFORMATION_URL =
			"http://dc.example/internal/backchannel/v1/application-information";

	/** The values of {@code contracts/backchannel-application-information-request.json}. */
	private static ApplicationInformationBackchannelRequest applicationInformationRequest() {
		String tp = "https://tp.example.com/ThirdParty";
		return new ApplicationInformationBackchannelRequest("163310ec-44e2-54ed-b035-ae16a66f2607",
				"example-client-secret-not-for-deployment", 1_798_718_400L, "\u00c9nergie Montr\u00e9al",
				List.of(tp + "/login/oauth2/code/datacustodian", tp + "/login/oauth2/code/datacustodian-monthly"),
				List.of("authorization_code", "refresh_token", "client_credentials"),
				List.of("FB=1_3_4_5_13_14_15_19_28_32_33_34_35_37_38_39_40", "FB=34_35", "FB=36_40"),
				"0dd6e6f6-c7c1-5816-9fb8-0dfd52c4c10c", "1.00.00", tp + "/espi/1_1/Notification", tp,
				tp + "/logo.png", tp + "/terms", tp + "/privacy",
				List.of("support@tp.example.com", "security@tp.example.com"),
				"Compares a household's energy use with last year's", 2, 1, 1, "+1 514 555 0100", tp + "/home",
				new ApplicationInformationBackchannelRequest.Registration("6cec41a1-6ff3-590e-bed6-83277497c33c",
						"example-registration-access-token-1", Instant.parse("2030-01-01T06:00:00Z")));
	}

	@Test
	@DisplayName("application-information: posts exactly the pinned request JSON and parses the pinned 201 response")
	void registerApplicationWireContract() {
		server.expect(requestTo(APPLICATION_INFORMATION_URL))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(content().json(loadContract("backchannel-application-information-request.json"),
						JsonCompareMode.STRICT))
				.andRespond(withStatus(HttpStatus.CREATED)
						.contentType(MediaType.APPLICATION_JSON)
						.body(loadContract("backchannel-application-information-response.json")));

		assertThat(client.registerApplication(applicationInformationRequest()))
				.isEqualTo(new ApplicationInformationBackchannelResponse(
						RESOURCE_BASE + "/ApplicationInformation/d8fb2aad-d313-5c8a-852b-3e0b0a30bf90",
						RESOURCE_BASE + "/Authorization/" + AUTH_ID));
		server.verify();
	}

	@Test
	@DisplayName("application-information: a value the Third Party did not send, and a withheld token, are left out")
	void registerApplicationLeavesAbsentValuesOut() {
		server.expect(requestTo(APPLICATION_INFORMATION_URL))
				.andExpect(content().json("""
						{"client_id": "163310ec-44e2-54ed-b035-ae16a66f2607", "client_secret": "s",
						 "client_id_issued_at": 1798718400, "client_name": "TP", "redirect_uris": ["https://tp.example/cb"],
						 "grant_types": ["authorization_code"], "scopes": ["FB=34_35"], "software_id": "id",
						 "software_version": "1", "third_party_notify_uri": "https://tp.example/notify", "contacts": []}
						""", JsonCompareMode.STRICT))
				.andRespond(withStatus(HttpStatus.CREATED)
						.contentType(MediaType.APPLICATION_JSON)
						.body("{\"application_information_uri\": \"https://dc.example/ai\"}"));

		assertThat(client.registerApplication(new ApplicationInformationBackchannelRequest(
				"163310ec-44e2-54ed-b035-ae16a66f2607", "s", 1_798_718_400L, "TP", List.of("https://tp.example/cb"),
				List.of("authorization_code"), List.of("FB=34_35"), "id", "1", "https://tp.example/notify", null, null,
				null, null, List.of(), null, null, null, null, null, null, null)))
				.isEqualTo(new ApplicationInformationBackchannelResponse("https://dc.example/ai", null));
		server.verify();
	}

	@ParameterizedTest(name = "{0} {1}")
	@CsvSource(delimiter = '|', value = {
			"201 | {}",
			"201 | {\"application_information_uri\": \"  \"}",
			"201 | ''",
			"409 | {\"error\":\"conflict\"}",
			"500 | {\"error\":\"server_error\"}"})
	@DisplayName("application-information: no ApplicationInformation URI, or an error status, is a failure")
	void registerApplicationFailures(int status, String body) {
		server.expect(requestTo(APPLICATION_INFORMATION_URL))
				.andRespond(withRawStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));

		assertThatThrownBy(() -> client.registerApplication(applicationInformationRequest()))
				.isInstanceOf(DataCustodianBackchannelException.class);
		server.verify();
	}

	@Test
	@DisplayName("application-information: the request's toString holds no client secret, access token or grant key")
	void applicationInformationRequestToStringHidesTheSecrets() {
		ApplicationInformationBackchannelRequest request = applicationInformationRequest();

		assertThat(request + " " + request.registration())
				.contains("163310ec-44e2-54ed-b035-ae16a66f2607")
				.doesNotContain(request.clientSecret(), request.registration().accessToken(),
						request.registration().grantKey());
	}

	private static final String REGISTRATION_TOKENS_URL =
			"http://dc.example/internal/backchannel/v1/registration-tokens";

	/** The values of {@code contracts/backchannel-registration-token-request.json}. */
	private static RegistrationTokenBackchannelRequest registrationTokenRequest() {
		return new RegistrationTokenBackchannelRequest("163310ec-44e2-54ed-b035-ae16a66f2607",
				"d5887b84-7f77-5c9a-8536-550fac902a30", "example-registration-access-token-2",
				Instant.parse("2030-01-01T12:00:00Z"));
	}

	@Test
	@DisplayName("registration-tokens: posts exactly the pinned request JSON and parses the pinned 201 response")
	void replaceRegistrationTokenWireContract() {
		server.expect(requestTo(REGISTRATION_TOKENS_URL))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(content().json(loadContract("backchannel-registration-token-request.json"),
						JsonCompareMode.STRICT))
				.andRespond(withStatus(HttpStatus.CREATED)
						.contentType(MediaType.APPLICATION_JSON)
						.body(loadContract("backchannel-application-information-response.json")));

		assertThat(client.replaceRegistrationToken(registrationTokenRequest()))
				.isEqualTo(new ApplicationInformationBackchannelResponse(
						RESOURCE_BASE + "/ApplicationInformation/d8fb2aad-d313-5c8a-852b-3e0b0a30bf90",
						RESOURCE_BASE + "/Authorization/" + AUTH_ID));
		server.verify();
	}

	@ParameterizedTest(name = "{0} {1}")
	@CsvSource(delimiter = '|', value = {
			"201 | {\"application_information_uri\": \"https://dc.example/ai\"}",
			"201 | {\"application_information_uri\": \" \", \"authorization_uri\": \"https://dc.example/auth\"}",
			"201 | ''",
			"404 | {\"error\":\"not_found\"}",
			"500 | {\"error\":\"server_error\"}"})
	@DisplayName("registration-tokens: an answer without both URIs, or an error status, is a failure")
	void replaceRegistrationTokenFailures(int status, String body) {
		server.expect(requestTo(REGISTRATION_TOKENS_URL))
				.andRespond(withRawStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));

		assertThatThrownBy(() -> client.replaceRegistrationToken(registrationTokenRequest()))
				.isInstanceOf(DataCustodianBackchannelException.class);
		server.verify();
	}

	@Test
	@DisplayName("registration-tokens: the request's toString holds no access token or grant key")
	void registrationTokenRequestToStringHidesTheSecrets() {
		RegistrationTokenBackchannelRequest request = registrationTokenRequest();

		assertThat(request.toString()).contains(request.clientId())
				.doesNotContain(request.accessToken(), request.grantKey());
	}

	private static final String TOKEN_ISSUED_URL =
			"http://dc.example/internal/backchannel/v1/authorizations/token-issued";

	@Test
	@DisplayName("token-issued: posts exactly the pinned request JSON and accepts 204 No Content")
	void tokenIssuedWireContract() throws Exception {
		server.expect(requestTo(TOKEN_ISSUED_URL))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(content().json(readContract("backchannel-token-issued-request.json"), JsonCompareMode.STRICT))
				.andRespond(withStatus(HttpStatus.NO_CONTENT));

		client.tokenIssued(new TokenIssuedBackchannelRequest("corr-7f3a1c20"));

		server.verify();
	}

	@Test
	@DisplayName("token-issued: a 404 is grant-ended; 500 and a 2xx other than 204 are failures")
	void tokenIssuedFailures() {
		server.expect(requestTo(TOKEN_ISSUED_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
				.contentType(MediaType.APPLICATION_JSON).body(DC_NOT_FOUND_BODY));
		server.expect(requestTo(TOKEN_ISSUED_URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
		server.expect(requestTo(TOKEN_ISSUED_URL))
				.andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{}"));
		TokenIssuedBackchannelRequest request = new TokenIssuedBackchannelRequest("corr-7f3a1c20");

		assertThatThrownBy(() -> client.tokenIssued(request))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isTrue());
		assertThatThrownBy(() -> client.tokenIssued(request))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse())
				.hasMessageContaining("500");
		assertThatThrownBy(() -> client.tokenIssued(request))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse())
				.hasMessageContaining("200");
		assertThat(request.toString()).doesNotContain("corr-7f3a1c20");
		server.verify();
	}

	// --- POST /internal/backchannel/v1/authorizations/revoked (#429) ------------------------------------------------

	private static final String REVOKED_URL = "http://dc.example/internal/backchannel/v1/authorizations/revoked";

	private static GrantRevokedBackchannelRequest revokedRequest() {
		return new GrantRevokedBackchannelRequest("corr-7f3a1c20");
	}

	@Test
	@DisplayName("revoked: posts exactly the pinned request JSON and accepts 204 No Content")
	void revokedWireContract() throws Exception {
		server.expect(requestTo(REVOKED_URL))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().contentType(MediaType.APPLICATION_JSON))
				.andExpect(content().json(readContract("backchannel-revoked-request.json"), JsonCompareMode.STRICT))
				.andRespond(withStatus(HttpStatus.NO_CONTENT));

		client.revoked(revokedRequest());

		server.verify();
	}

	@Test
	@DisplayName("revoked: only the DC's own 404 is grant-ended; status() and failureCode() describe every failure")
	void revokedFailures() {
		server.expect(requestTo(REVOKED_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
				.contentType(MediaType.APPLICATION_JSON).body(DC_NOT_FOUND_BODY));
		server.expect(requestTo(REVOKED_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
				.contentType(MediaType.TEXT_PLAIN).body("Not Found"));
		server.expect(requestTo(REVOKED_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
				.contentType(MediaType.APPLICATION_JSON).body("{\"error\":\"other\"}"));
		server.expect(requestTo(REVOKED_URL)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
		server.expect(requestTo(REVOKED_URL))
				.andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{}"));
		server.expect(requestTo(REVOKED_URL)).andRespond(request -> {
			throw new IOException("connection reset");
		});
		GrantRevokedBackchannelRequest request = revokedRequest();

		assertThatThrownBy(() -> client.revoked(request))
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e).extracting(DataCustodianBackchannelException::isGrantEnded,
								DataCustodianBackchannelException::status,
								DataCustodianBackchannelException::failureCode)
								.containsExactly(true, 404, "HTTP 404"));
		assertThatThrownBy(() -> client.revoked(request)).as("plain-text 404")
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse());
		assertThatThrownBy(() -> client.revoked(request)).as("404 with another error")
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse());
		assertThatThrownBy(() -> client.revoked(request)).as("500")
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e).extracting(DataCustodianBackchannelException::isGrantEnded,
								DataCustodianBackchannelException::status,
								DataCustodianBackchannelException::failureCode)
								.containsExactly(false, 500, "HTTP 500"));
		assertThatThrownBy(() -> client.revoked(request)).as("200")
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e).extracting(DataCustodianBackchannelException::status,
								DataCustodianBackchannelException::failureCode)
								.containsExactly(200, "unexpected 200"));
		assertThatThrownBy(() -> client.revoked(request)).as("transport")
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e).extracting(DataCustodianBackchannelException::status,
								DataCustodianBackchannelException::failureCode)
								.containsExactly(null, "transport"));
		assertThat(request.toString()).doesNotContain("corr-7f3a1c20");
		server.verify();
	}

	@Test
	@DisplayName("revoked: a 404 with an empty body or a JSON-array body is not grant-ended (retried, not dropped)")
	void revokedEmptyOrArrayNotFoundIsNotGrantEnded() {
		server.expect(requestTo(REVOKED_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));
		server.expect(requestTo(REVOKED_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
				.contentType(MediaType.APPLICATION_JSON).body("[]"));
		server.expect(requestTo(REVOKED_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
				.contentType(MediaType.APPLICATION_JSON).body("[{\"error\":\"not_found\"}]"));
		GrantRevokedBackchannelRequest request = revokedRequest();

		assertThatThrownBy(() -> client.revoked(request)).as("empty body")
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e).extracting(DataCustodianBackchannelException::isGrantEnded,
								DataCustodianBackchannelException::failureCode).containsExactly(false, "HTTP 404"));
		assertThatThrownBy(() -> client.revoked(request)).as("empty JSON array")
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse());
		assertThatThrownBy(() -> client.revoked(request)).as("JSON array holding the DC's error")
				.isInstanceOfSatisfying(DataCustodianBackchannelException.class,
						e -> assertThat(e.isGrantEnded()).isFalse());
		server.verify();
	}

	/** Reads a shared wire-contract fixture from the repo-root {@code contracts/} directory. */
	private static String readContract(String name) throws Exception {
		for (Path candidate : new Path[] { Path.of("..", "contracts"), Path.of("contracts") }) {
			if (Files.isDirectory(candidate)) {
				return Files.readString(candidate.resolve(name));
			}
		}
		throw new IllegalStateException(
				"contracts/ directory not found from " + Path.of("").toAbsolutePath());
	}
}
