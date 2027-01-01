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

package org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel;

import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.datacustodian.registration.ApplicationRegistrationService;
import org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationToken;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationTokenRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_ID;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_SECRET;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.GRANT_KEY;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.NEW_GRANT_KEY;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.NEW_TOKEN;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.TOKEN;
import static org.junit.jupiter.api.Named.named;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code POST /internal/backchannel/v1/application-information} and {@code .../registration-tokens} (#251), with the
 * real service and database: the wire shape, the back-channel credential, and refusals that hold no request value.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisplayName("Third Party registration back-channel (#251)")
class ApplicationRegistrationControllerTest {

	private static final String APPLICATIONS = "/internal/backchannel/v1/application-information";
	private static final String TOKENS = "/internal/backchannel/v1/registration-tokens";
	private static final String RESOURCES = "http://localhost:8081/DataCustodian/espi/1_1/resource";
	private static final String BASIC_ID = "as-backchannel";
	private static final String BASIC_SECRET = "dev-only-backchannel-secret-not-for-deployment";

	private static final String MALFORMED = """
			{"error":"invalid_request","error_description":"The request is not valid"}""";
	private static final String KNOWN_CLIENT = """
			{"error":"invalid_request","error_description":"client_id is already registered"}""";
	private static final String BOUND_GRANT_KEY = """
			{"error":"invalid_request","error_description":"grant_key is already bound to another grant"}""";
	private static final String NOT_FOUND = """
			{"error":"not_found","error_description":"The request cannot be processed"}""";
	private static final String DATABASE_FAILURE = """
			{"error":"server_error","error_description":"The request could not be recorded"}""";

	@Autowired private MockMvc mockMvc;
	@Autowired private ObjectMapper objectMapper;
	@Autowired private ApplicationInformationRepository applications;
	@Autowired private AuthorizationRepository authorizations;
	@Autowired private CustodianIdGenerator ids;

	@Test
	@DisplayName("a registration is 201 with both URIs")
	void aRegistrationIsCreated() throws Exception {
		send(APPLICATIONS, RegistrationRequests.application().toString(), 201, """
				{"application_information_uri":"%s","authorization_uri":"%s"}""".formatted(
				applicationUri(), RESOURCES + "/Authorization/" + ids.authorizationId(GRANT_KEY)));
	}

	@Test
	@DisplayName("a registration without the token is 201 with no authorization_uri member")
	void aRegistrationWithoutTheTokenIsCreated() throws Exception {
		ObjectNode body = RegistrationRequests.application();
		body.remove("registration");

		send(APPLICATIONS, body.toString(), 201, """
				{"application_information_uri":"%s"}""".formatted(applicationUri()));
	}

	@Test
	@DisplayName("a new token is 201 with both URIs")
	void aNewTokenIsCreated() throws Exception {
		register();

		send(TOKENS, RegistrationRequests.token().toString(), 201, """
				{"application_information_uri":"%s","authorization_uri":"%s"}""".formatted(
				applicationUri(), RESOURCES + "/Authorization/" + ids.authorizationId(NEW_GRANT_KEY)));
	}

	@Test
	@DisplayName("a known client_id is 409 and the stored row is unchanged")
	void aKnownClientIs409() throws Exception {
		register();
		ObjectNode again = RegistrationRequests.application().put("client_name", "Another name")
				.put("client_secret", "another-secret");

		String body = send(APPLICATIONS, again.toString(), 409, KNOWN_CLIENT);

		assertThat(body).doesNotContain(CLIENT_ID, "Another name");
		assertThat(applications.findByClientId(CLIENT_ID)).hasValueSatisfying(stored -> assertThat(stored)
				.returns("Énergie Montréal", ApplicationInformationEntity::getClientName)
				.returns(CLIENT_SECRET, ApplicationInformationEntity::getClientSecret)
				.returns(TOKEN, ApplicationInformationEntity::getRegistrationAccessToken));
	}

	@Test
	@DisplayName("a token for an unknown client is the fixed 404")
	void anUnknownClientIs404() throws Exception {
		assertThat(send(TOKENS, RegistrationRequests.token().toString(), 404, NOT_FOUND)).doesNotContain(CLIENT_ID);
	}

	@Test
	@DisplayName("a bound grant key is 400 with the service's fixed message")
	void aBoundGrantKeyIs400() throws Exception {
		register();

		String body = send(TOKENS, RegistrationRequests.token().put("grant_key", GRANT_KEY).toString(), 400,
				BOUND_GRANT_KEY);

		assertThat(body).doesNotContain(GRANT_KEY);
	}

	@Test
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	@DisplayName("a registration refused for its grant key leaves no ApplicationInformation behind")
	void aRefusedRegistrationStoresNothing() throws Exception {
		AuthorizationEntity bound = new AuthorizationEntity(null, null, "FB=34_35");
		bound.setId(ids.authorizationId(GRANT_KEY));
		bound.setCorrelationId(GRANT_KEY);
		authorizations.save(bound);
		try {
			send(APPLICATIONS, RegistrationRequests.application().toString(), 400, BOUND_GRANT_KEY);

			assertThat(applications.existsByClientId(CLIENT_ID)).isFalse();
		}
		finally {
			authorizations.deleteById(bound.getId());
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"client_id", "client_secret", "client_id_issued_at", "client_name", "redirect_uris",
			"grant_types", "scopes", "software_id", "software_version", "third_party_notify_uri"})
	@DisplayName("a registration without a required field is the fixed 400")
	void aMissingFieldIs400(String field) throws Exception {
		ObjectNode body = RegistrationRequests.application();
		body.remove(field);

		assertRefused(APPLICATIONS, body.toString());
	}

	@ParameterizedTest
	@ValueSource(strings = {"grant_key", "access_token", "expires_at"})
	@DisplayName("a token without a required field is the fixed 400 at both endpoints")
	void aMissingTokenFieldIs400(String field) throws Exception {
		ObjectNode application = RegistrationRequests.application();
		((ObjectNode) application.get("registration")).remove(field);
		ObjectNode token = RegistrationRequests.token();
		token.remove(field);

		assertRefused(APPLICATIONS, application.toString());
		assertRefused(TOKENS, token.toString());
	}

	@ParameterizedTest
	@ValueSource(strings = {"grant_key", "expires_at"})
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	@DisplayName("a refused replacement leaves the old token and its ACTIVE Authorization")
	void aRefusedReplacementChangesNothing(String unusable) throws Exception {
		ObjectNode token = RegistrationRequests.token();
		token.put(unusable, unusable.equals("grant_key") ? GRANT_KEY : "2020-01-01T00:00:00Z");
		register();
		try {
			mockMvc.perform(post(TOKENS).with(httpBasic(BASIC_ID, BASIC_SECRET))
							.contentType(MediaType.APPLICATION_JSON).content(token.toString()))
					.andExpect(status().isBadRequest());

			assertThat(applications.findByClientId(CLIENT_ID)).hasValueSatisfying(stored ->
					assertThat(stored.getRegistrationAccessToken()).isEqualTo(TOKEN));
			assertThat(authorizations.findByCorrelationId(GRANT_KEY)).hasValueSatisfying(former ->
					assertThat(former.getStatus()).isEqualTo(AuthorizationEntity.STATUS_ACTIVE));
			assertThat(authorizations.findByCorrelationId(NEW_GRANT_KEY)).isEmpty();
		}
		finally {
			applications.deleteById(ids.applicationInformationId(CLIENT_ID)); // its Authorizations cascade
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"/ThirdParty/espi/1_1/Notification", "tp.example.com/Notification",
			"//tp.example.com/Notification", "file:///etc/passwd", "ftp://tp.example.com/Notification",
			"https:/Notification", "https:///Notification", "https:tp.example.com", "https://:8443/Notification",
			"https://user@tp.example.com/Notification", "https://user:pw@tp.example.com/Notification",
			"https://@tp.example.com/Notification", "https://tp.example.com/Notification#part",
			"https://tp.example.com/Notification#", "https://tp.example.com/a b", " https://tp.example.com/Notification",
			"https://tp.example.com/{id}", "https://tp.example.com\\@db.internal/"})
	@DisplayName("a notify URI that is not an absolute http(s) URI with a host, or has userinfo or a fragment, is the fixed 400")
	void aBadNotifyUriIs400(String uri) throws Exception {
		assertRefused(APPLICATIONS,
				RegistrationRequests.application().put("third_party_notify_uri", uri).toString());
	}

	@ParameterizedTest
	@ValueSource(strings = {"https://tp.example.com/Notification", "http://localhost:8080/ThirdParty/Notification",
			"HTTPS://tp.example.com:8443/Notification?channel=1"})
	@DisplayName("an http or https notify URI is accepted")
	void anHttpNotifyUriIsAccepted(String uri) throws Exception {
		mockMvc.perform(post(APPLICATIONS).with(httpBasic(BASIC_ID, BASIC_SECRET))
						.contentType(MediaType.APPLICATION_JSON)
						.content(RegistrationRequests.application().put("third_party_notify_uri", uri).toString()))
				.andExpect(status().isCreated());

		assertThat(applications.findByClientId(CLIENT_ID)).hasValueSatisfying(stored ->
				assertThat(stored.getThirdPartyNotifyUri()).isEqualTo(uri));
	}

	@ParameterizedTest
	@ValueSource(strings = {"cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc", "third\u0001party",
			"third party", "c"})
	@DisplayName("a token whose client_id could never be registered is the fixed 400")
	void aTokenWithAnImpossibleClientIdIs400(String clientId) throws Exception {
		assertRefused(TOKENS, RegistrationRequests.token().put("client_id", clientId).toString());
	}

	@Test
	@DisplayName("a token without client_id is the fixed 400")
	void aTokenWithoutAClientIs400() throws Exception {
		ObjectNode token = RegistrationRequests.token();
		token.remove("client_id");

		assertRefused(TOKENS, token.toString());
	}

	static Stream<Named<Consumer<ObjectNode>>> unstorableValues() {
		return Stream.of(
				change("client_id over 64", b -> b.put("client_id", "c".repeat(65))),
				change("client_id with a space", b -> b.put("client_id", "third party")),
				change("client_secret over 512", b -> b.put("client_secret", "s".repeat(513))),
				change("client_secret not ASCII", b -> b.put("client_secret", "sécret")),
				change("client_name over 256", b -> b.put("client_name", "n".repeat(257))),
				change("client_name with a character XML cannot hold", b -> b.put("client_name", "a\u0001b")),
				change("software_id over 256", b -> b.put("software_id", "s".repeat(257))),
				change("software_version over 32", b -> b.put("software_version", "1".repeat(33))),
				change("description over 256", b -> b.put("third_party_application_description", "d".repeat(257))),
				change("phone over 32", b -> b.put("third_party_phone", "1".repeat(33))),
				change("status not a UInt16", b -> b.put("third_party_application_status", 65_536)),
				change("type negative", b -> b.put("third_party_application_type", -1)),
				change("notify URI over 1024", b -> b.put("third_party_notify_uri", "https://tp.example.com/" + "p".repeat(1024))),
				change("no redirect URI", b -> b.putArray("redirect_uris")),
				change("blank redirect URI", b -> b.putArray("redirect_uris").add(" ")),
				change("redirect URI over 1024", b -> b.putArray("redirect_uris").add("https://tp.example.com/" + "p".repeat(1024))),
				change("no scope", b -> b.putArray("scopes")),
				change("scope over 256", b -> b.putArray("scopes").add("s".repeat(257))),
				change("contact over 256", b -> b.putArray("contacts").add("c".repeat(257))),
				change("one grant type", b -> b.putArray("grant_types").add("refresh_token")),
				change("one grant type twice", b -> b.putArray("grant_types").add("refresh_token").add("refresh_token")),
				change("unknown grant type", b -> b.putArray("grant_types").add("refresh_token").add("password")));
	}

	private static Named<Consumer<ObjectNode>> change(String name, Consumer<ObjectNode> change) {
		return named(name, change);
	}

	@ParameterizedTest
	@MethodSource("unstorableValues")
	@DisplayName("a value the DC cannot store or export is the fixed 400")
	void anUnstorableValueIs400(Consumer<ObjectNode> change) throws Exception {
		ObjectNode body = RegistrationRequests.application();
		change.accept(body);

		assertRefused(APPLICATIONS, body.toString());
	}

	@Test
	@DisplayName("the longest values espi.xsd allows are stored")
	void theLongestValuesAreStored() throws Exception {
		ObjectNode body = RegistrationRequests.application()
				.put("client_name", "é".repeat(256)).put("client_secret", "s".repeat(512))
				.put("software_id", "s".repeat(256)).put("software_version", "1".repeat(32))
				.put("third_party_application_description", "é".repeat(256)).put("third_party_phone", "1".repeat(32));
		((ObjectNode) body.get("registration")).put("access_token", "t".repeat(512));
		body.putArray("scopes").add("s".repeat(256));
		body.putArray("contacts").add("é".repeat(256));

		mockMvc.perform(post(APPLICATIONS).with(httpBasic(BASIC_ID, BASIC_SECRET))
						.contentType(MediaType.APPLICATION_JSON).content(body.toString()))
				.andExpect(status().isCreated());
	}

	@ParameterizedTest
	@ValueSource(strings = {APPLICATIONS, TOKENS})
	@DisplayName("malformed JSON is the fixed 400")
	void malformedJsonIs400(String path) throws Exception {
		assertRefused(path, "{\"client_id\": \"" + CLIENT_ID + "\", \"client_secret\": ");
		assertRefused(path, RegistrationRequests.token().put("expires_at", "not-" + CLIENT_ID).toString());
	}

	@ParameterizedTest
	@ValueSource(strings = {APPLICATIONS, TOKENS})
	@DisplayName("without the back-channel credential, or with a wrong one, 401 and nothing is stored")
	void withoutCredentialsIs401(String path) throws Exception {
		String body = RegistrationRequests.application().toString();

		mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(post(path).with(httpBasic(BASIC_ID, "nope")).contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isUnauthorized());

		assertThat(applications.existsByClientId(CLIENT_ID)).isFalse();
	}

	@Test
	@DisplayName("a database failure is the fixed 500, a lost connection included")
	void aDatabaseFailureIs500() throws Exception {
		ApplicationRegistrationService failing = mock(ApplicationRegistrationService.class);
		when(failing.register(any())).thenThrow(new CannotAcquireLockException("lock wait for " + CLIENT_ID));
		when(failing.replaceToken(any())).thenThrow(new CannotCreateTransactionException("no connection to db.internal"));
		MockMvc withFailure = MockMvcBuilders.standaloneSetup(new ApplicationRegistrationController(failing))
				.setControllerAdvice(new BackchannelErrorAdvice()).build();

		withFailure.perform(post(APPLICATIONS).contentType(MediaType.APPLICATION_JSON)
						.content(RegistrationRequests.application().toString()))
				.andExpect(status().isInternalServerError())
				.andExpect(content().json(DATABASE_FAILURE, true));
		withFailure.perform(post(TOKENS).contentType(MediaType.APPLICATION_JSON)
						.content(RegistrationRequests.token().toString()))
				.andExpect(status().isInternalServerError())
				.andExpect(content().json(DATABASE_FAILURE, true));
	}

	@Test
	@DisplayName("a grant key bound by a concurrent request is 409 with no exception text")
	void aConcurrentlyBoundGrantKeyIs409() throws Exception {
		ApplicationRegistrationService racing = mock(ApplicationRegistrationService.class);
		when(racing.replaceToken(any()))
				.thenThrow(new DataIntegrityViolationException("Duplicate entry '" + NEW_GRANT_KEY + "'"));

		MockMvcBuilders.standaloneSetup(new ApplicationRegistrationController(racing))
				.setControllerAdvice(new BackchannelErrorAdvice()).build()
				.perform(post(TOKENS).contentType(MediaType.APPLICATION_JSON)
						.content(RegistrationRequests.token().toString()))
				.andExpect(status().isConflict())
				.andExpect(content().json(BOUND_GRANT_KEY, true));
	}

	@Test
	@DisplayName("no request's toString() holds a secret, a token, a grant key or another request value")
	void toStringHoldsNoRequestValue() {
		ObjectNode body = RegistrationRequests.application();

		assertThat(List.of(
				objectMapper.treeToValue(body, ApplicationInformationRequest.class).toString(),
				objectMapper.treeToValue(body.get("registration"), RegistrationToken.class).toString(),
				objectMapper.treeToValue(RegistrationRequests.token(), RegistrationTokenRequest.class).toString()))
				.allSatisfy(text -> assertThat(text).doesNotContain(CLIENT_ID, CLIENT_SECRET, TOKEN, NEW_TOKEN,
						GRANT_KEY, NEW_GRANT_KEY, "Montréal", "tp.example.com"));
	}

	private void register() throws Exception {
		mockMvc.perform(post(APPLICATIONS).with(httpBasic(BASIC_ID, BASIC_SECRET))
						.contentType(MediaType.APPLICATION_JSON).content(RegistrationRequests.application().toString()))
				.andExpect(status().isCreated());
	}

	/** The fixed 400, and nothing stored. */
	private void assertRefused(String path, String body) throws Exception {
		send(path, body, 400, MALFORMED);
		assertThat(applications.existsByClientId(CLIENT_ID)).isFalse();
	}

	/** Sends the body and expects exactly this status and JSON; returns the raw response body. */
	private String send(String path, String body, int expectedStatus, String expectedJson) throws Exception {
		String response = mockMvc.perform(post(path).with(httpBasic(BASIC_ID, BASIC_SECRET))
						.contentType(MediaType.APPLICATION_JSON).content(body))
				.andExpect(status().is(expectedStatus))
				.andReturn().getResponse().getContentAsString();
		assertThat(objectMapper.readTree(response)).isEqualTo(objectMapper.readTree(expectedJson));
		return response;
	}

	private String applicationUri() {
		return RESOURCES + "/ApplicationInformation/" + ids.applicationInformationId(CLIENT_ID);
	}
}
