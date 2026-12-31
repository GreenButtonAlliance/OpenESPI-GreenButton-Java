/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.greenbuttonalliance.espi.common.scope.EspiScope;
import org.greenbuttonalliance.espi.common.uri.EspiBatchUri;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationResponse;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ClientAuthorizationRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ClientAuthorizationResponse;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.GrantRevokedRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationToken;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationTokenRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.TokenIssuedRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.TokenRefreshedRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.SubscriptionProvisionRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.SubscriptionProvisionResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DC <em>provider</em> side of the AS→DC back-channel wire contract (Contract 1 of #150).
 *
 * <p>The Data Custodian <em>consumes</em> the {@code POST /internal/backchannel/v1/subscriptions}
 * request and <em>produces</em> the 201 response. This test binds DC's DTOs
 * ({@link SubscriptionProvisionRequest} / {@link SubscriptionProvisionResponse}) to the shared,
 * repo-root {@code contracts/} fixtures, and binds the response's canonical URIs to the single
 * source of truth ({@link EspiBatchUri}) and the scope to {@link EspiScope}. If the wire format
 * drifts on either side, this provider test or the AS consumer test
 * ({@code DataCustodianBackchannelClientTest}) fails.</p>
 *
 * <p>The companion introspection / token-response wire contract (Contract 2 of #150) is pinned
 * separately by {@code IntrospectionWireContractTest} (#160).</p>
 *
 * <p>Pure unit test (no Spring context, no Docker) — runs in CI as part of the DC module.</p>
 */
@DisplayName("AS↔DC back-channel wire contract — DC provider (#150)")
class BackchannelWireContractTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final Path CONTRACTS = locateContractsDir();
	private static final String RESOURCE_BASE =
			"https://utilityapi.com/DataCustodian/espi/1_1/resource";

	private static final UUID AUTH_ID = UUID.fromString("11111111-1111-5111-8111-111111111111");
	private static final UUID RES_SUB_ID = UUID.fromString("22222222-2222-5222-8222-222222222222");
	private static final UUID CUST_SUB_ID = UUID.fromString("33333333-3333-5333-8333-333333333333");
	private static final UUID RETAIL_CUSTOMER_ID = UUID.fromString("89b48a80-4453-5af4-beec-f80e151886f9");

	@Test
	@DisplayName("DC consumes the request fixture into SubscriptionProvisionRequest")
	void consumesRequest() throws Exception {
		SubscriptionProvisionRequest request =
				MAPPER.readValue(readFixture("backchannel-subscription-request.json"),
						SubscriptionProvisionRequest.class);

		assertThat(request.correlationId()).isEqualTo("corr-7f3a1c20");
		assertThat(request.clientId()).isEqualTo("third_party");
		assertThat(request.retailCustomerId()).isEqualTo(RETAIL_CUSTOMER_ID);
		assertThat(request.selectedUsagePointIds())
				.containsExactly(UUID.fromString("00000000-0000-5000-8000-000000000001"));
		assertThat(request.authorizedPeriod())
				.isEqualTo(new SubscriptionProvisionRequest.AuthorizedPeriod(1801476000L, 31536000L));
		assertThat(request.expiresAt()).isEqualTo(Instant.parse("2027-02-01T11:00:00Z"));

		// granted_scope must be the ESPI FB grammar (parseable by the shared parser), not legacy.
		assertThat(request.grantedScope()).startsWith("FB=");
		EspiScope scope = EspiScope.parse(request.grantedScope());
		assertThat(scope.containsFunctionBlock(4)).isTrue();
		assertThat(scope.containsFunctionBlock(5)).isTrue();
		assertThat(scope.containsFunctionBlock(15)).isTrue();
	}

	@Test
	@DisplayName("the response fixture's canonical URIs round-trip through EspiBatchUri")
	void responseFixtureUrisAreCanonical() throws Exception {
		SubscriptionProvisionResponse response =
				MAPPER.readValue(readFixture("backchannel-subscription-response.json"),
						SubscriptionProvisionResponse.class);

		assertThat(response.authorizationId()).isEqualTo(AUTH_ID);
		assertThat(response.resourceSubscriptionId()).isEqualTo(RES_SUB_ID);
		assertThat(response.customerSubscriptionId()).isEqualTo(CUST_SUB_ID);

		// resource_uri carries the resource_subscription_id; authorization_uri the authorization_id;
		// customer_resource_uri the retail_customer_id (a UUID v5, #368) — per the DC producer (#160).
		assertThat(EspiBatchUri.subscriptionId(response.resourceUri())).contains(RES_SUB_ID.toString());
		assertThat(EspiBatchUri.authorizationId(response.authorizationUri())).contains(AUTH_ID.toString());
		assertThat(EspiBatchUri.retailCustomerId(response.customerResourceUri()))
				.contains(RETAIL_CUSTOMER_ID.toString());
	}

	@Test
	@DisplayName("DC produces a response whose serialized shape equals the fixture")
	void producesResponseMatchingFixture() throws Exception {
		// Build the response exactly as the DC producer does (URIs via EspiBatchUri), then assert it
		// serializes to the shared fixture — so the producer cannot drift from the contract.
		SubscriptionProvisionResponse produced = new SubscriptionProvisionResponse(
				AUTH_ID,
				RES_SUB_ID,
				CUST_SUB_ID,
				EspiBatchUri.batchSubscription(RESOURCE_BASE, RES_SUB_ID),
				EspiBatchUri.authorization(RESOURCE_BASE, AUTH_ID),
				EspiBatchUri.batchRetailCustomer(RESOURCE_BASE, RETAIL_CUSTOMER_ID));

		JsonNode producedTree = MAPPER.valueToTree(produced);
		JsonNode fixtureTree = MAPPER.readTree(readFixture("backchannel-subscription-response.json"));

		assertThat(producedTree).isEqualTo(fixtureTree);
	}

	// --- POST /internal/backchannel/v1/client-authorizations (#202) -------------------------------------------
	// The DC cannot reference the AS's records, so both sides bind to the shared contracts/ fixtures: the AS's
	// DataCustodianBackchannelClient test reads the same two files.

	@Test
	@DisplayName("client-authorizations: the DC reads the request's grant_key, client_id, scope and expires_at")
	void consumesClientAuthorizationRequest() throws Exception {
		String fixture = readFixture("backchannel-client-authorization-request.json");
		ClientAuthorizationRequest request = MAPPER.readValue(fixture, ClientAuthorizationRequest.class);

		assertThat(request).isEqualTo(new ClientAuthorizationRequest("4d1f6a3c-9b2e-5c7d-8e1f-2a3b4c5d6e7f",
				"third_party", "FB=34_35_66_67", Instant.parse("2030-01-01T00:00:00Z")));
		JsonNode written = MAPPER.valueToTree(request);
		assertThat(written).isEqualTo(MAPPER.readTree(fixture));
	}

	@Test
	@DisplayName("client-authorizations: the DC writes authorization_id, authorization_uri, resource_uri and customer_resource_uri")
	void producesClientAuthorizationResponse() throws Exception {
		ClientAuthorizationResponse produced = new ClientAuthorizationResponse(AUTH_ID,
				EspiBatchUri.authorization(RESOURCE_BASE, AUTH_ID),
				EspiBatchUri.batchBulk(RESOURCE_BASE, RES_SUB_ID),
				EspiBatchUri.batchBulk(RESOURCE_BASE, CUST_SUB_ID));

		JsonNode written = MAPPER.valueToTree(produced);
		assertThat(written).isEqualTo(MAPPER.readTree(readFixture("backchannel-client-authorization-response.json")));
	}

	@Test
	@DisplayName("client-authorizations: a URI the scope does not need is written as null, not left out")
	void writesAnUnneededUriAsNull() {
		String json = MAPPER.writeValueAsString(new ClientAuthorizationResponse(AUTH_ID,
				EspiBatchUri.authorization(RESOURCE_BASE, AUTH_ID), null, EspiBatchUri.batchBulk(RESOURCE_BASE, CUST_SUB_ID)));

		assertThat(json).isEqualTo("""
				{"authorization_id":"11111111-1111-5111-8111-111111111111","authorization_uri":"https://utilityapi.com/DataCustodian/espi/1_1/resource/Authorization/11111111-1111-5111-8111-111111111111","resource_uri":null,"customer_resource_uri":"https://utilityapi.com/DataCustodian/espi/1_1/resource/Batch/Bulk/33333333-3333-5333-8333-333333333333"}""");
	}

	// --- POST /internal/backchannel/v1/authorizations/token-refreshed (#415) -----------------------------------

	@Test
	@DisplayName("token-refreshed: the DC reads the request's correlation_id and expires_at")
	void consumesTokenRefreshedRequest() throws Exception {
		String fixture = readFixture("backchannel-token-refreshed-request.json");
		TokenRefreshedRequest request = MAPPER.readValue(fixture, TokenRefreshedRequest.class);

		assertThat(request).isEqualTo(new TokenRefreshedRequest("corr-7f3a1c20", Instant.parse("2027-02-01T11:00:00Z")));
		JsonNode written = MAPPER.valueToTree(request);
		assertThat(written).isEqualTo(MAPPER.readTree(fixture));
	}

	// --- POST /internal/backchannel/v1/authorizations/token-issued (#415) --------------------------------------

	@Test
	@DisplayName("token-issued: the DC reads the request's correlation_id")
	void consumesTokenIssuedRequest() throws Exception {
		String fixture = readFixture("backchannel-token-issued-request.json");
		TokenIssuedRequest request = MAPPER.readValue(fixture, TokenIssuedRequest.class);

		assertThat(request).isEqualTo(new TokenIssuedRequest("corr-7f3a1c20"));
		JsonNode written = MAPPER.valueToTree(request);
		assertThat(written).isEqualTo(MAPPER.readTree(fixture));
	}

	@Test
	@DisplayName("revoked: the DC reads the request's correlation_id")
	void consumesGrantRevokedRequest() throws Exception {
		String fixture = readFixture("backchannel-revoked-request.json");
		GrantRevokedRequest request = MAPPER.readValue(fixture, GrantRevokedRequest.class);

		assertThat(request).isEqualTo(new GrantRevokedRequest("corr-7f3a1c20"));
		JsonNode written = MAPPER.valueToTree(request);
		assertThat(written).isEqualTo(MAPPER.readTree(fixture));
	}

	// --- POST /internal/backchannel/v1/application-information and /registration-tokens (#251) -----------------

	@Test
	@DisplayName("application-information: the DC reads every member of the request")
	void consumesApplicationInformationRequest() throws Exception {
		String fixture = readFixture("backchannel-application-information-request.json");
		ApplicationInformationRequest request = MAPPER.readValue(fixture, ApplicationInformationRequest.class);

		assertThat(request).isEqualTo(new ApplicationInformationRequest("163310ec-44e2-54ed-b035-ae16a66f2607",
				"example-client-secret-not-for-deployment", 1798718400L, "Énergie Montréal",
				List.of("https://tp.example.com/ThirdParty/login/oauth2/code/datacustodian",
						"https://tp.example.com/ThirdParty/login/oauth2/code/datacustodian-monthly"),
				List.of("authorization_code", "refresh_token", "client_credentials"),
				List.of("FB=1_3_4_5_13_14_15_19_28_32_33_34_35_37_38_39_40", "FB=34_35", "FB=36_40"),
				"0dd6e6f6-c7c1-5816-9fb8-0dfd52c4c10c", "1.00.00",
				"https://tp.example.com/ThirdParty/espi/1_1/Notification", "https://tp.example.com/ThirdParty",
				"https://tp.example.com/ThirdParty/logo.png", "https://tp.example.com/ThirdParty/terms",
				"https://tp.example.com/ThirdParty/privacy",
				List.of("support@tp.example.com", "security@tp.example.com"),
				"Compares a household's energy use with last year's", 2, 1, 1, "+1 514 555 0100",
				"https://tp.example.com/ThirdParty/home",
				new RegistrationToken("6cec41a1-6ff3-590e-bed6-83277497c33c", "example-registration-access-token-1",
						Instant.parse("2030-01-01T06:00:00Z"))));
		// written as text and read back: a tree built from the record holds its Long as another node type
		JsonNode written = MAPPER.readTree(MAPPER.writeValueAsString(request));
		assertThat(written).isEqualTo(MAPPER.readTree(fixture));
	}

	@Test
	@DisplayName("registration-tokens: the DC reads the request's client_id, grant_key, access_token and expires_at")
	void consumesRegistrationTokenRequest() throws Exception {
		String fixture = readFixture("backchannel-registration-token-request.json");
		RegistrationTokenRequest request = MAPPER.readValue(fixture, RegistrationTokenRequest.class);

		assertThat(request).isEqualTo(new RegistrationTokenRequest("163310ec-44e2-54ed-b035-ae16a66f2607",
				"d5887b84-7f77-5c9a-8536-550fac902a30", "example-registration-access-token-2",
				Instant.parse("2030-01-01T12:00:00Z")));
		JsonNode written = MAPPER.valueToTree(request);
		assertThat(written).isEqualTo(MAPPER.readTree(fixture));
	}

	@Test
	@DisplayName("both: the DC writes application_information_uri and authorization_uri")
	void producesApplicationInformationResponse() throws Exception {
		ApplicationInformationResponse produced = new ApplicationInformationResponse(
				EspiBatchUri.applicationInformation(RESOURCE_BASE, "d8fb2aad-d313-5c8a-852b-3e0b0a30bf90"),
				EspiBatchUri.authorization(RESOURCE_BASE, AUTH_ID));

		JsonNode written = MAPPER.valueToTree(produced);
		assertThat(written).isEqualTo(MAPPER.readTree(readFixture("backchannel-application-information-response.json")));
	}

	@Test
	@DisplayName("application-information: without a registration token, authorization_uri is left out")
	void leavesOutAnAbsentAuthorizationUri() {
		assertThat(MAPPER.writeValueAsString(new ApplicationInformationResponse("{applicationInformationUri}", null)))
				.isEqualTo("{\"application_information_uri\":\"{applicationInformationUri}\"}");
	}

	private static String readFixture(String name) throws Exception {
		return Files.readString(CONTRACTS.resolve(name));
	}

	/** Resolve repo-root {@code contracts/} whether tests run from the module dir or the repo root. */
	private static Path locateContractsDir() {
		for (Path candidate : new Path[] { Path.of("..", "contracts"), Path.of("contracts") }) {
			if (Files.isDirectory(candidate)) {
				return candidate;
			}
		}
		throw new IllegalStateException(
				"contracts/ directory not found from " + Path.of("").toAbsolutePath());
	}
}
