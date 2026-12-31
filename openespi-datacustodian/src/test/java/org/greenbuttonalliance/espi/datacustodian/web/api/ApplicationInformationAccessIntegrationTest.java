/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.web.api;

import jakarta.persistence.EntityManager;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.service.ApplicationInformationService;
import org.greenbuttonalliance.espi.common.xml.EspiXmlSchemaValidator;
import org.greenbuttonalliance.espi.datacustodian.config.EspiScopeOpaqueTokenIntrospector;
import org.greenbuttonalliance.espi.datacustodian.registration.ApplicationRegistrationService;
import org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationTokenRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_ID;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_SECRET;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.GRANT_KEY;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.NEW_TOKEN;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.TOKEN;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Who reads ApplicationInformation, and with which secrets (#251, design section 5.4). Requests carry a bearer token
 * through the real filter chain, the real {@link EspiScopeOpaqueTokenIntrospector} and the real export; only the
 * Authorization Server's introspection response is stubbed.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Access to ApplicationInformation (#251)")
class ApplicationInformationAccessIntegrationTest {

	private static final String RESOURCE = "/espi/1_1/resource";
	private static final String FEED = RESOURCE + "/ApplicationInformation";
	private static final UUID UNKNOWN_ID = UUID.fromString("7b1f4c2a-93d5-5e68-a0b7-2c4d6e8f1a35");

	private static final String OTHER_CLIENT = "2f6d1c84-5b7a-5930-8e4f-6a9c0b3d7e12";
	private static final String OTHER_SECRET = "other-client-secret-not-for-deployment";
	private static final String OTHER_TOKEN = "other-registration-access-token";
	/** A record with neither a client secret nor a registration access token. */
	private static final String BARE_CLIENT = "c4e8a176-0d3f-5b92-97c1-e5f20a6b8d43";

	private static final String CUSTOMER = "89b48a80-4453-5af4-beec-f80e151886f9";
	private static final String REGISTRATION_SCOPE = "FB=36_40";
	private static final String ADMIN_SCOPE = "DataCustodian_Admin_Access";

	@Autowired private MockMvc mockMvc;
	@Autowired private ApplicationRegistrationService registrations;
	@Autowired private ApplicationInformationRepository applications;
	@Autowired private AuthorizationRepository authorizations;
	@Autowired private CustodianIdGenerator ids;
	@Autowired private EntityManager entityManager;
	@MockitoBean private OpaqueTokenIntrospector introspector;
	@MockitoSpyBean private ApplicationInformationService applicationInformationService;

	private UUID ownId;
	private UUID otherId;
	private UUID bareId;

	@BeforeEach
	void setUp() {
		registrations.register(
				RegistrationRequests.as(RegistrationRequests.application(), ApplicationInformationRequest.class));
		ownId = ids.applicationInformationId(CLIENT_ID);
		otherId = store(OTHER_CLIENT, OTHER_SECRET, OTHER_TOKEN);
		bareId = store(BARE_CLIENT, null, null);
		flushAndClear();
	}

	private UUID store(String clientId, String clientSecret, String registrationAccessToken) {
		ApplicationInformationEntity application = new ApplicationInformationEntity();
		application.setId(ids.applicationInformationId(clientId));
		application.setClientId(clientId);
		application.setDataCustodianId("data_custodian");
		application.setClientSecret(clientSecret);
		application.setRegistrationAccessToken(registrationAccessToken);
		return applications.save(application).getId();
	}

	private void flushAndClear() {
		entityManager.flush();
		entityManager.clear();
	}

	/** Sends a bearer token the Authorization Server introspects as this subject, client and scope. */
	private ResultActions send(HttpMethod method, String url, String sub, String clientId, String scope)
			throws Exception {
		OpaqueTokenIntrospector authorizationServer = token -> new DefaultOAuth2AuthenticatedPrincipal(sub,
				Map.of("active", true, "sub", sub, "client_id", clientId, "scope", List.of(scope.split(" "))),
				AuthorityUtils.NO_AUTHORITIES);
		when(introspector.introspect(anyString())).thenAnswer(call ->
				new EspiScopeOpaqueTokenIntrospector(authorizationServer).introspect(call.getArgument(0)));
		return mockMvc.perform(request(method, url).header(HttpHeaders.AUTHORIZATION, "Bearer presented-token"));
	}

	private ResultActions sendRegistrationToken(HttpMethod method, String url) throws Exception {
		return send(method, url, CLIENT_ID, CLIENT_ID, REGISTRATION_SCOPE);
	}

	private ResultActions sendAdminToken(HttpMethod method, String url) throws Exception {
		return send(method, url, "data_custodian_admin", "data_custodian_admin", ADMIN_SCOPE);
	}

	private static String body(ResultActions result) throws Exception {
		return result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	private static List<String> elements(String xml, String name) {
		return Pattern.compile("<espi:" + name + ">([^<]*)</espi:" + name + ">").matcher(xml).results()
				.map(match -> match.group(1)).toList();
	}

	private static List<String> issues(String xml) {
		return EspiXmlSchemaValidator.instance().validate(xml).issues().stream().map(Object::toString).toList();
	}

	@Test
	@DisplayName("the registration token's feed holds its own entry only, with the real secrets; no other record is read")
	void registrationTokenReadsItsOwnFeed() throws Exception {
		String xml = body(sendRegistrationToken(HttpMethod.GET, FEED));

		verify(applicationInformationService, never()).findAll();
		assertThat(xml)
				.satisfies(feed -> assertThat(elements(feed, "client_id")).containsExactly(CLIENT_ID))
				.satisfies(feed -> assertThat(elements(feed, "client_secret")).containsExactly(CLIENT_SECRET))
				.satisfies(feed -> assertThat(elements(feed, "registration_access_token")).containsExactly(TOKEN))
				.satisfies(feed -> assertThat(issues(feed)).isEmpty());
	}

	@Test
	@DisplayName("a registration token whose client has no record gets a valid feed without entries")
	void unknownClientGetsAnEmptyFeed() throws Exception {
		String unknownClient = "5e0c7a92-1d4b-5f86-b3a8-9c2e6d0f7b41";

		String xml = body(send(HttpMethod.GET, FEED, unknownClient, unknownClient, REGISTRATION_SCOPE));

		assertThat(xml)
				.contains("ApplicationInformation Feed")
				.doesNotContain("<atom:entry", "client_id")
				.satisfies(feed -> assertThat(issues(feed)).isEmpty());
	}

	@Test
	@DisplayName("the registration token reads its own entry with the real secrets, which are never logged")
	void registrationTokenReadsItsOwnEntry(CapturedOutput output) throws Exception {
		String xml = body(sendRegistrationToken(HttpMethod.GET, FEED + "/" + ownId));

		assertThat(xml)
				.satisfies(entry -> assertThat(elements(entry, "client_id")).containsExactly(CLIENT_ID))
				.satisfies(entry -> assertThat(elements(entry, "client_secret")).containsExactly(CLIENT_SECRET))
				.satisfies(entry -> assertThat(elements(entry, "registration_access_token")).containsExactly(TOKEN))
				.satisfies(entry -> assertThat(issues(entry)).isEmpty());
		assertThat(output.getAll()).doesNotContain(CLIENT_SECRET, TOKEN);
	}

	@Test
	@DisplayName("a response with real secrets is never cached")
	void secretsAreNotCached() throws Exception {
		for (String url : List.of(FEED, FEED + "/" + ownId)) {
			MockHttpServletResponse response = sendRegistrationToken(HttpMethod.GET, url).andReturn().getResponse();

			assertThat(response).satisfies(
					r -> assertThat(r.getStatus()).as("status").isEqualTo(200),
					r -> assertThat(r.getHeaders(HttpHeaders.CACHE_CONTROL)).as("Cache-Control").singleElement()
							.asString().contains("no-store"));
		}
	}

	@Test
	@DisplayName("another Third Party's id is answered exactly like an id that does not exist: 404")
	void anotherIdIsLikeAnUnknownId() throws Exception {
		MockHttpServletResponse other =
				sendRegistrationToken(HttpMethod.GET, FEED + "/" + otherId).andReturn().getResponse();
		MockHttpServletResponse unknown =
				sendRegistrationToken(HttpMethod.GET, FEED + "/" + UNKNOWN_ID).andReturn().getResponse();

		assertThat(List.of(other, unknown)).allSatisfy(response -> assertThat(response).satisfies(
				r -> assertThat(r.getStatus()).as("status").isEqualTo(404),
				r -> assertThat(r.getContentAsString()).as("body").isEmpty(),
				r -> assertThat(r.getErrorMessage()).as("error message").isEqualTo(unknown.getErrorMessage()),
				r -> assertThat(headers(r)).as("headers").isEqualTo(headers(unknown))));
	}

	private static Map<String, List<String>> headers(MockHttpServletResponse response) {
		return response.getHeaderNames().stream().collect(Collectors.toMap(name -> name, response::getHeaders));
	}

	@Test
	@DisplayName("the admin's feed holds every record, both secrets masked, also where there are none")
	void adminFeedIsMasked() throws Exception {
		String xml = body(sendAdminToken(HttpMethod.GET, FEED));

		int records = elements(xml, "client_id").size();
		assertThat(xml)
				.doesNotContain(CLIENT_SECRET, TOKEN, OTHER_SECRET, OTHER_TOKEN)
				.satisfies(feed -> assertThat(elements(feed, "client_id"))
						.contains(CLIENT_ID, OTHER_CLIENT, BARE_CLIENT))
				.satisfies(feed -> assertThat(elements(feed, "client_secret"))
						.hasSize(records).containsOnly("[PROTECTED]"))
				.satisfies(feed -> assertThat(elements(feed, "registration_access_token"))
						.hasSize(records).containsOnly("[PROTECTED]"));
	}

	@Test
	@DisplayName("the admin reads any entry, both secrets masked, also where there are none")
	void adminEntriesAreMasked() throws Exception {
		for (UUID id : List.of(ownId, otherId, bareId)) {
			String xml = body(sendAdminToken(HttpMethod.GET, FEED + "/" + id));

			assertThat(xml)
					.satisfies(entry -> assertThat(elements(entry, "client_secret")).containsExactly("[PROTECTED]"))
					.satisfies(entry -> assertThat(elements(entry, "registration_access_token"))
							.containsExactly("[PROTECTED]"));
		}
	}

	@Test
	@DisplayName("a token with the admin and the registration scope is the admin's: its own record is masked too")
	void adminWithRegistrationScopeIsMasked() throws Exception {
		String xml = body(send(HttpMethod.GET, FEED, CLIENT_ID, CLIENT_ID, ADMIN_SCOPE + " " + REGISTRATION_SCOPE));

		assertThat(xml)
				.contains(CLIENT_ID, OTHER_CLIENT, "[PROTECTED]")
				.doesNotContain(CLIENT_SECRET, TOKEN, OTHER_SECRET, OTHER_TOKEN);
	}

	@ParameterizedTest(name = "sub {0}, scope {1}")
	@CsvSource({
			CLIENT_ID + ", FB=34_35",
			CLIENT_ID + ", FB=66_67",
			CLIENT_ID + ", FB=34_35_66_67",
			CLIENT_ID + ", ThirdParty_Admin_Access",
			CLIENT_ID + ", FB=36_40 FB=34_35",
			CLIENT_ID + ", FB=36_40 ThirdParty_Admin_Access",
			CLIENT_ID + ", FB=36_40 openid",
			CUSTOMER + ", FB=4_5",
			CUSTOMER + ", FB=36_40",
			CUSTOMER + ", FB=4_5_36_40"})
	@DisplayName("every other token is refused on both URLs, for GET and HEAD, even for its own client's record")
	void everyOtherTokenIsRefused(String sub, String scope) throws Exception {
		for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.HEAD)) {
			send(method, FEED, sub, CLIENT_ID, scope).andExpect(EspiErrorResponses.insufficientScope());
			send(method, FEED + "/" + ownId, sub, CLIENT_ID, scope)
					.andExpect(EspiErrorResponses.insufficientScope());
		}
	}

	@Test
	@DisplayName("HEAD is the admin's only, as on every ESPI resource")
	void headIsAdminOnly() throws Exception {
		for (String url : List.of(FEED, FEED + "/" + ownId)) {
			sendRegistrationToken(HttpMethod.HEAD, url).andExpect(EspiErrorResponses.insufficientScope());
			sendAdminToken(HttpMethod.HEAD, url).andExpect(status().isOk());
		}
	}

	@ParameterizedTest(name = "{0}")
	@ValueSource(strings = {
			"/Authorization", "/Authorization/{id}", "/Batch/Bulk/{id}", "/Batch/Subscription/{id}",
			"/Batch/RetailCustomer/{id}", "/UsagePoint", "/UsagePoint/{id}", "/MeterReading", "/ReadingType",
			"/IntervalBlock", "/LocalTimeParameters", "/UsageSummary", "/ElectricPowerQualitySummary",
			"/RetailCustomer/{id}/UsagePoint/{id}/MeterReading", "/RetailCustomer/{id}/Customer", "/Customer",
			"/Customer/{id}", "/CustomerAccount", "/Statement"})
	@DisplayName("the registration token is refused on every other ESPI resource")
	void registrationTokenIsRefusedElsewhere(String path) throws Exception {
		sendRegistrationToken(HttpMethod.GET, RESOURCE + path.replace("{id}", UNKNOWN_ID.toString()))
				.andExpect(EspiErrorResponses.insufficientScope());
	}

	@Test
	@DisplayName("a token whose stored Authorization was revoked by a lost renewal still reads its entry (design 6.2)")
	void theFormerTokenStillReadsAfterALostRenewal() throws Exception {
		registrations.replaceToken(
				RegistrationRequests.as(RegistrationRequests.token(), RegistrationTokenRequest.class));
		flushAndClear();
		assertThat(authorizations.findById(ids.authorizationId(GRANT_KEY)))
				.hasValueSatisfying(a -> assertThat(a.getStatus()).isEqualTo(AuthorizationEntity.STATUS_REVOKED));

		String xml = body(sendRegistrationToken(HttpMethod.GET, FEED + "/" + ownId));

		assertThat(xml)
				.satisfies(entry -> assertThat(elements(entry, "client_id")).containsExactly(CLIENT_ID))
				.satisfies(entry -> assertThat(elements(entry, "registration_access_token"))
						.containsExactly(NEW_TOKEN));
	}
}
