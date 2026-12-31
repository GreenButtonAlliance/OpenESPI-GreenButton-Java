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

package org.greenbuttonalliance.espi.datacustodian.registration;

import jakarta.persistence.EntityManager;
import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.common.enums.ResponseType;
import org.greenbuttonalliance.espi.common.domain.common.enums.TokenType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.service.ApplicationInformationService;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationCommand;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationResult;
import org.greenbuttonalliance.espi.common.service.RetailCustomerFactory;
import org.greenbuttonalliance.espi.common.xml.EspiXmlSchemaValidator;
import org.greenbuttonalliance.espi.datacustodian.config.ApplicationInformationSettings;
import org.greenbuttonalliance.espi.datacustodian.registration.ApplicationRegistrationService.ClientAlreadyRegisteredException;
import org.greenbuttonalliance.espi.datacustodian.registration.ApplicationRegistrationService.UnknownClientException;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationRequest;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.ApplicationInformationResponse;
import org.greenbuttonalliance.espi.datacustodian.web.internal.backchannel.dto.RegistrationTokenRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.tuple;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_ID;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.CLIENT_SECRET;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.GRANT_KEY;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.NEW_GRANT_KEY;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.NEW_TOKEN;
import static org.greenbuttonalliance.espi.datacustodian.registration.RegistrationRequests.TOKEN;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/** {@link ApplicationRegistrationService} (#251) with the real repositories, on H2. */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Third Party registration at the DC (#251)")
class ApplicationRegistrationServiceTest {

	private static final String BASE = "https://dc.example.com/DataCustodian/espi/1_1/resource";
	private static final String ISSUER = "https://as.example.com";
	private static final Instant NOW = Instant.parse("2026-12-31T12:00:00Z");
	private static final Instant EXPIRES_AT = Instant.parse("2030-01-01T06:00:00Z");

	@Autowired private ApplicationInformationRepository applications;
	@Autowired private AuthorizationRepository authorizations;
	@Autowired private RetailCustomerRepository customers;
	@Autowired private RetailCustomerFactory customerFactory;
	@Autowired private ApplicationInformationService applicationInformationService;
	@Autowired private ClientAuthorizationProvisioningService clientAuthorizations;
	@Autowired private ApplicationInformationSettings settings;
	@Autowired private CustodianIdGenerator ids;
	@Autowired private EntityManager entityManager;
	@Autowired private JdbcTemplate jdbcTemplate;

	private ApplicationRegistrationService service;
	private UUID applicationId;
	private String applicationUri;

	@BeforeEach
	void setUp() {
		service = service(applications);
		applicationId = ids.applicationInformationId(CLIENT_ID);
		applicationUri = BASE + "/ApplicationInformation/" + applicationId;
	}

	private ApplicationRegistrationService service(ApplicationInformationRepository repository) {
		return new ApplicationRegistrationService(repository, authorizations, entityManager, settings, ids, BASE,
				ISSUER, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private ApplicationInformationResponse register(ObjectNode body) {
		ApplicationInformationResponse response =
				service.register(RegistrationRequests.as(body, ApplicationInformationRequest.class));
		flushAndClear();
		return response;
	}

	private ApplicationInformationResponse replaceToken(ObjectNode body) {
		ApplicationInformationResponse response =
				service.replaceToken(RegistrationRequests.as(body, RegistrationTokenRequest.class));
		flushAndClear();
		return response;
	}

	private void flushAndClear() {
		entityManager.flush();
		entityManager.clear();
	}

	private ApplicationInformationEntity stored() {
		return applications.findById(applicationId).orElseThrow();
	}

	private List<AuthorizationEntity> storedAuthorizations() {
		return authorizations.findAllById(authorizations.findAllIdsByApplicationInformationId(applicationId));
	}

	private String export(boolean maskSecrets) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		applicationInformationService.export(applicationUri, stored(), maskSecrets, out);
		return out.toString(StandardCharsets.UTF_8);
	}

	@Nested
	@DisplayName("register")
	class Register {

		@Test
		@DisplayName("stores what the AS sent")
		void storesTheRequest() {
			register(RegistrationRequests.application());

			assertThat(stored())
					.returns(CLIENT_ID, ApplicationInformationEntity::getClientId)
					.returns(CLIENT_SECRET, ApplicationInformationEntity::getClientSecret)
					.returns(1798718400L, ApplicationInformationEntity::getClientIdIssuedAt)
					.returns("Énergie Montréal", ApplicationInformationEntity::getClientName)
					.returns(Set.of("https://tp.example.com/ThirdParty/login/oauth2/code/datacustodian",
							"https://tp.example.com/ThirdParty/login/oauth2/code/datacustodian-monthly"),
							a -> Set.copyOf(a.getRedirectUris()))
					.returns(Set.of(GrantType.AUTHORIZATION_CODE, GrantType.REFRESH_TOKEN, GrantType.CLIENT_CREDENTIALS),
							a -> Set.copyOf(a.getGrantTypes()))
					.returns(Set.of("FB=1_3_4_5_13_14_15_19_28_32_33_34_35_37_38_39_40", "FB=34_35", "FB=36_40"),
							a -> Set.copyOf(a.getScope()))
					.returns("0dd6e6f6-c7c1-5816-9fb8-0dfd52c4c10c", ApplicationInformationEntity::getSoftwareId)
					.returns("1.00.00", ApplicationInformationEntity::getSoftwareVersion)
					.returns("https://tp.example.com/ThirdParty/espi/1_1/Notification",
							ApplicationInformationEntity::getThirdPartyNotifyUri)
					.returns("https://tp.example.com/ThirdParty", ApplicationInformationEntity::getClientUri)
					.returns("https://tp.example.com/ThirdParty/logo.png", ApplicationInformationEntity::getLogoUri)
					.returns("https://tp.example.com/ThirdParty/terms", ApplicationInformationEntity::getTosUri)
					.returns("https://tp.example.com/ThirdParty/privacy", ApplicationInformationEntity::getPolicyUri)
					.returns(Set.of("support@tp.example.com", "security@tp.example.com"),
							a -> Set.copyOf(a.getContacts()))
					.returns("Compares a household's energy use with last year's",
							ApplicationInformationEntity::getThirdPartyApplicationDescription)
					.returns("2", ApplicationInformationEntity::getThirdPartyApplicationStatus)
					.returns("1", ApplicationInformationEntity::getThirdPartyApplicationType)
					.returns("1", ApplicationInformationEntity::getThirdPartyApplicationUse)
					.returns("+1 514 555 0100", ApplicationInformationEntity::getThirdPartyPhone)
					.returns("https://tp.example.com/ThirdParty/home",
							ApplicationInformationEntity::getThirdPartyUserPortalScreenURI)
					.returns(TOKEN, ApplicationInformationEntity::getRegistrationAccessToken);
		}

		@Test
		@DisplayName("fills what belongs to the DC")
		void fillsTheDataCustodiansValues() {
			register(RegistrationRequests.application());

			assertThat(stored())
					.returns(settings.dataCustodianId(), ApplicationInformationEntity::getDataCustodianId)
					.returns("2", ApplicationInformationEntity::getDataCustodianApplicationStatus)
					.returns(applicationUri, ApplicationInformationEntity::getRegistrationClientUri)
					.returns(ISSUER, ApplicationInformationEntity::getAuthorizationServerUri)
					.returns(ISSUER + "/oauth2/authorize",
							ApplicationInformationEntity::getAuthorizationServerAuthorizationEndpoint)
					.returns(ISSUER + "/oauth2/token", ApplicationInformationEntity::getAuthorizationServerTokenEndpoint)
					.returns(ISSUER + "/oauth2/register",
							ApplicationInformationEntity::getAuthorizationServerRegistrationEndpoint)
					.returns(BASE, ApplicationInformationEntity::getDataCustodianResourceEndpoint)
					.returns(BASE + "/Batch/Bulk", ApplicationInformationEntity::getDataCustodianBulkRequestURI)
					.returns(0L, ApplicationInformationEntity::getClientSecretExpiresAt)
					.returns("client_secret_basic", ApplicationInformationEntity::getTokenEndpointAuthMethod)
					.returns(ResponseType.CODE, ApplicationInformationEntity::getResponseTypes);
		}

		@Test
		@DisplayName("the stored record exports as schema-valid XML")
		void theExportIsSchemaValid() {
			register(RegistrationRequests.application());

			assertThat(export(false))
					.contains("Énergie Montréal", CLIENT_SECRET, TOKEN)
					.satisfies(xml -> assertThat(EspiXmlSchemaValidator.instance().validate(xml).issues()).isEmpty());
		}

		@Test
		@DisplayName("with the token: one ACTIVE FB=36_40 Authorization, no customer, no Subscription")
		void recordsTheTokensAuthorization() {
			ApplicationInformationResponse response = register(RegistrationRequests.application());

			UUID authorizationId = ids.authorizationId(GRANT_KEY);
			String authorizationUri = BASE + "/Authorization/" + authorizationId;
			assertThat(response).isEqualTo(new ApplicationInformationResponse(applicationUri, authorizationUri));
			assertThat(storedAuthorizations()).singleElement()
					.returns(authorizationId, AuthorizationEntity::getId)
					.returns(AuthorizationEntity.STATUS_ACTIVE, AuthorizationEntity::getStatus)
					.returns(GrantType.CLIENT_CREDENTIALS, AuthorizationEntity::getGrantType)
					.returns(TokenType.BEARER, AuthorizationEntity::getTokenType)
					.returns("FB=36_40", AuthorizationEntity::getScope)
					.returns(CLIENT_ID, AuthorizationEntity::getThirdParty)
					.returns(GRANT_KEY, AuthorizationEntity::getCorrelationId)
					.returns(EXPIRES_AT.toEpochMilli(), AuthorizationEntity::getExpiresIn)
					.returns(new DateTimeInterval(EXPIRES_AT.getEpochSecond() - NOW.getEpochSecond(),
							NOW.getEpochSecond()), AuthorizationEntity::getAuthorizedPeriod)
					.returns(applicationUri, AuthorizationEntity::getResourceURI)
					.returns(authorizationUri, AuthorizationEntity::getAuthorizationURI)
					.returns(null, AuthorizationEntity::getCustomerResourceURI)
					.returns(null, AuthorizationEntity::getRetailCustomer)
					.returns(null, AuthorizationEntity::getAccessToken)
					.satisfies(a -> assertThat(a.getSubscriptions()).isEmpty());
		}

		@Test
		@DisplayName("without the token and the optional members: no Authorization, no authorization_uri")
		void withoutTheToken() {
			ObjectNode body = RegistrationRequests.application();
			body.remove(List.of("registration", "client_uri", "logo_uri", "tos_uri", "policy_uri", "contacts",
					"third_party_application_description", "third_party_application_status",
					"third_party_application_type", "third_party_application_use", "third_party_phone",
					"third_party_user_portal_screen_uri"));

			ApplicationInformationResponse response = register(body);

			assertThat(response).isEqualTo(new ApplicationInformationResponse(applicationUri, null));
			assertThat(storedAuthorizations()).isEmpty();
			assertThat(stored())
					.returns(null, ApplicationInformationEntity::getRegistrationAccessToken)
					.returns(null, ApplicationInformationEntity::getThirdPartyApplicationStatus)
					.satisfies(a -> assertThat(a.getContacts()).isEmpty());
			assertThat(EspiXmlSchemaValidator.instance().validate(export(true)).issues()).isEmpty();
		}

		@Test
		@DisplayName("a client access token can then be provisioned for the client")
		void aClientAccessTokenCanBeProvisioned() {
			register(RegistrationRequests.application());

			ClientAuthorizationResult result = clientAuthorizations.provision(
					new ClientAuthorizationCommand(NEW_GRANT_KEY, CLIENT_ID, "FB=34_35", EXPIRES_AT));

			assertThat(result)
					.returns(ids.authorizationId(NEW_GRANT_KEY), ClientAuthorizationResult::authorizationId)
					.satisfies(r -> assertThat(r.resourceUri()).contains("/Batch/Bulk/"));
		}

		@Test
		@DisplayName("a client_id already recorded is refused and its record stays as it was")
		void aKnownClientIsRefused() {
			register(RegistrationRequests.application());

			assertThatExceptionOfType(ClientAlreadyRegisteredException.class)
					.isThrownBy(() -> register(renamed()));

			assertThat(storedClientName()).isEqualTo("Énergie Montréal");
		}

		@Test
		@DisplayName("two requests race: the one that did not see the other's record is refused and overwrites nothing")
		void theLoserOfARaceIsRefused(CapturedOutput output) {
			register(RegistrationRequests.application());
			ApplicationInformationRepository stale = mock(ApplicationInformationRepository.class,
					delegatesTo(applications));
			doReturn(false).when(stale).existsByClientId(CLIENT_ID);

			assertThatExceptionOfType(ClientAlreadyRegisteredException.class).isThrownBy(() -> service(stale)
					.register(RegistrationRequests.as(renamed(), ApplicationInformationRequest.class)));

			assertThat(storedClientName()).isEqualTo("Énergie Montréal");
			assertThat(output.getAll().lines().filter(line -> line.contains("ApplicationRegistrationService")))
					.filteredOn(line -> line.contains("WARN"))
					.singleElement().asString()
					.contains("org.h2.jdbc.JdbcBatchUpdateException", "SQLState 23505")
					.doesNotContain(CLIENT_ID, applicationId.toString(), "Another name");
		}

		@Test
		@DisplayName("a grant key bound to another client is refused")
		void aBoundGrantKeyIsRefused() {
			register(RegistrationRequests.application());
			ObjectNode another = RegistrationRequests.application().put("client_id", "another-third-party");

			assertThatIllegalArgumentException().isThrownBy(() -> register(another))
					.withMessage("grant_key is already bound to another grant");
		}

		@Test
		@DisplayName("no log line holds the secret, the token or the grant key")
		void logsNoSecret(CapturedOutput output) {
			register(RegistrationRequests.application());
			replaceToken(RegistrationRequests.token());

			assertThat(output.getAll())
					.contains(applicationId.toString())
					.doesNotContain(CLIENT_SECRET, TOKEN, NEW_TOKEN, GRANT_KEY, NEW_GRANT_KEY);
		}

		private ObjectNode renamed() {
			ObjectNode body = RegistrationRequests.application().put("client_name", "Another name");
			body.remove("registration");
			return body;
		}

		private String storedClientName() {
			return jdbcTemplate.queryForObject("SELECT client_name FROM application_information WHERE client_id = ?",
					String.class, CLIENT_ID);
		}
	}

	@Nested
	@DisplayName("replaceToken")
	class ReplaceToken {

		@Test
		@DisplayName("stores the new token and leaves one ACTIVE FB=36_40 Authorization; nothing else changes")
		void replacesTheToken() {
			register(RegistrationRequests.application());
			UUID bulk = clientAuthorizations.provision(new ClientAuthorizationCommand(
					"15a4e86f-9f2b-5901-8491-1e7938c074cc", CLIENT_ID, "FB=34_35", EXPIRES_AT)).authorizationId();
			UUID customerGrant = customerGrant();
			flushAndClear();

			ApplicationInformationResponse response = replaceToken(RegistrationRequests.token());

			UUID former = ids.authorizationId(GRANT_KEY);
			UUID current = ids.authorizationId(NEW_GRANT_KEY);
			assertThat(response).isEqualTo(
					new ApplicationInformationResponse(applicationUri, BASE + "/Authorization/" + current));
			assertThat(stored())
					.returns(NEW_TOKEN, ApplicationInformationEntity::getRegistrationAccessToken)
					.returns(CLIENT_SECRET, ApplicationInformationEntity::getClientSecret);
			assertThat(storedAuthorizations())
					.extracting(AuthorizationEntity::getId, AuthorizationEntity::getScope,
							AuthorizationEntity::getStatus, AuthorizationEntity::getResourceURI)
					.containsExactlyInAnyOrder(
							tuple(former, "FB=36_40", AuthorizationEntity.STATUS_REVOKED, applicationUri),
							tuple(current, "FB=36_40", AuthorizationEntity.STATUS_ACTIVE, applicationUri),
							tuple(bulk, "FB=34_35", AuthorizationEntity.STATUS_ACTIVE,
									authorizations.findById(bulk).orElseThrow().getResourceURI()),
							tuple(customerGrant, "FB=1_3_4_5", AuthorizationEntity.STATUS_ACTIVE, null));
		}

		@Test
		@DisplayName("does not write the client secret again: its ciphertext in the column is unchanged")
		void leavesTheStoredClientSecretAlone() {
			register(RegistrationRequests.application());
			String secret = storedColumn("client_secret");
			String token = storedColumn("registration_access_token");

			replaceToken(RegistrationRequests.token());

			assertThat(storedColumn("client_secret")).isEqualTo(secret).isNotEqualTo(CLIENT_SECRET);
			assertThat(storedColumn("registration_access_token")).isNotEqualTo(token);
		}

		/** Seen inside the test's transaction, where nothing is rolled back: the check comes before any change. */
		@ParameterizedTest
		@ValueSource(strings = {"grant_key", "expires_at"})
		@DisplayName("refuses before it changes anything")
		void refusesBeforeAnyChange(String unusable) {
			register(RegistrationRequests.application());
			ObjectNode body = RegistrationRequests.token()
					.put(unusable, unusable.equals("grant_key") ? GRANT_KEY : "2020-01-01T00:00:00Z");

			assertThatIllegalArgumentException().isThrownBy(() -> replaceToken(body));
			flushAndClear();

			assertThat(stored().getRegistrationAccessToken()).isEqualTo(TOKEN);
			assertThat(storedAuthorizations()).singleElement()
					.returns(ids.authorizationId(GRANT_KEY), AuthorizationEntity::getId)
					.returns(AuthorizationEntity.STATUS_ACTIVE, AuthorizationEntity::getStatus);
		}

		private String storedColumn(String column) {
			return jdbcTemplate.queryForObject(
					"SELECT " + column + " FROM application_information WHERE client_id = ?", String.class, CLIENT_ID);
		}

		@Test
		@DisplayName("records the first token of a client registered without one")
		void recordsTheFirstToken() {
			ObjectNode withoutToken = RegistrationRequests.application();
			withoutToken.remove("registration");
			register(withoutToken);

			replaceToken(RegistrationRequests.token());

			assertThat(stored().getRegistrationAccessToken()).isEqualTo(NEW_TOKEN);
			assertThat(storedAuthorizations()).singleElement()
					.returns(ids.authorizationId(NEW_GRANT_KEY), AuthorizationEntity::getId)
					.returns(AuthorizationEntity.STATUS_ACTIVE, AuthorizationEntity::getStatus);
		}

		@Test
		@DisplayName("a client the DC does not know is refused")
		void anUnknownClientIsRefused() {
			assertThatExceptionOfType(UnknownClientException.class)
					.isThrownBy(() -> replaceToken(RegistrationRequests.token()));
		}

		/** As a database answers whose collation ignores case: MySQL's default, which the V2 script changes. */
		@Test
		@DisplayName("a row found for a client_id in another case is not that client's: refused, nothing changed")
		void aClientIdInAnotherCaseIsUnknown() {
			register(RegistrationRequests.application());
			String otherCase = CLIENT_ID.toUpperCase(Locale.ROOT);
			ApplicationInformationRepository ignoringCase = mock(ApplicationInformationRepository.class,
					delegatesTo(applications));
			doReturn(applications.findWithLockByClientId(CLIENT_ID)).when(ignoringCase)
					.findWithLockByClientId(otherCase);
			RegistrationTokenRequest request = RegistrationRequests.as(
					RegistrationRequests.token().put("client_id", otherCase), RegistrationTokenRequest.class);

			assertThat(otherCase).isNotEqualTo(CLIENT_ID);
			assertThatExceptionOfType(UnknownClientException.class)
					.isThrownBy(() -> service(ignoringCase).replaceToken(request));
			flushAndClear();

			assertThat(stored().getRegistrationAccessToken()).isEqualTo(TOKEN);
			assertThat(storedAuthorizations()).singleElement()
					.returns(ids.authorizationId(GRANT_KEY), AuthorizationEntity::getId)
					.returns(AuthorizationEntity.STATUS_ACTIVE, AuthorizationEntity::getStatus);
		}

		@Test
		@DisplayName("a grant key already bound is refused, the client's own included")
		void aBoundGrantKeyIsRefused() {
			register(RegistrationRequests.application());

			assertThatIllegalArgumentException()
					.isThrownBy(() -> replaceToken(RegistrationRequests.token().put("grant_key", GRANT_KEY)))
					.withMessage("grant_key is already bound to another grant");
		}

		@ParameterizedTest
		@ValueSource(strings = {" d5887b84", "d5887b84\u00a0"})
		@DisplayName("a grant key with a space around it is refused")
		void aPaddedGrantKeyIsRefused(String grantKey) {
			register(RegistrationRequests.application());

			assertThatIllegalArgumentException()
					.isThrownBy(() -> replaceToken(RegistrationRequests.token().put("grant_key", grantKey)))
					.withMessage("grant_key must not begin or end with a space or invisible character");
		}

		@Test
		@DisplayName("a grant key the id cannot be derived from is refused")
		void anUnusableGrantKeyIsRefused() {
			register(RegistrationRequests.application());

			assertThatIllegalArgumentException()
					.isThrownBy(() -> replaceToken(RegistrationRequests.token().put("grant_key", "d5887b84 7f77")))
					.withMessage("grant_key must be at most 64 characters with no space or control character");
		}

		/** The last one is later than now, but in the same second: its period would be 0 seconds, "no end" in ESPI. */
		@ParameterizedTest
		@ValueSource(strings = {"2026-12-31T11:59:59Z", "2026-12-31T12:00:00Z", "2026-12-31T12:00:00.5Z"})
		@DisplayName("an expiry that is not in the future is refused")
		void anExpiryNotInTheFutureIsRefused(String expiresAt) {
			register(RegistrationRequests.application());

			assertThatIllegalArgumentException()
					.isThrownBy(() -> replaceToken(RegistrationRequests.token().put("expires_at", expiresAt)))
					.withMessage("expires_at must be in the future");
		}

		@Test
		@DisplayName("an expiry whose period espi.xsd cannot hold (UInt32 seconds) is refused")
		void anExpiryTooFarAwayIsRefused() {
			register(RegistrationRequests.application());

			assertThatIllegalArgumentException()
					.isThrownBy(() -> replaceToken(
							RegistrationRequests.token().put("expires_at", "9999-12-31T23:59:59Z")))
					.withMessage("expires_at is too far in the future");
		}

		private UUID customerGrant() {
			RetailCustomerEntity customer = customerFactory.customer("registration-party", "registration-user",
					"Sample", "Customer", "registration@example.com");
			customer.setPassword("not-used");
			customer.setEnabled(Boolean.TRUE);
			AuthorizationEntity grant = new AuthorizationEntity(customers.save(customer), stored(), "FB=1_3_4_5");
			grant.setId(ids.authorizationId("9d8eec59-b2e1-5975-9d1f-7c9564520324"));
			grant.setStatus(AuthorizationEntity.STATUS_ACTIVE);
			return authorizations.save(grant).getId();
		}
	}
}
