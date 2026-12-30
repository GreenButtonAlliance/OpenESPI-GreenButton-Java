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

package org.greenbuttonalliance.espi.datacustodian.web.api;

import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.common.ServiceCategory;
import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationCommand;
import org.greenbuttonalliance.espi.common.service.RetailCustomerFactory;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService.SubscriptionProvisionCommand;
import org.greenbuttonalliance.espi.datacustodian.TestIds;
import org.greenbuttonalliance.espi.common.xml.EspiXmlSchemaValidator;
import org.greenbuttonalliance.espi.datacustodian.config.EspiScopeOpaqueTokenIntrospector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.opaqueToken;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Security-boundary tests for the {@code /espi/1_1/resource/Authorization/**} endpoints.
 *
 * <p>The {@code /Authorization} API exposes OAuth2 authorization metadata and is reachable ONLY
 * with a client-credentials token (DataCustodian admin or Third-Party admin). Customer-bearer
 * tokens carrying FB-scoped authorities &mdash; the authorization-code flow's output &mdash; MUST
 * be rejected; they grant access to the customer's energy data and customer/PII resources, not to
 * the authorization metadata itself.</p>
 *
 * <p>This test verifies <em>only</em> the security boundary. The controller bodies are stubs
 * (returning {@code null}) as of this PR; functional behavior (per-TP filtering when called with
 * the client access token, etc.) is covered by {@code AdminRowScopeTest}. Tests therefore assert that the
 * security gate allows authorized callers through &mdash; the response body content is out of
 * scope here.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("AuthorizationController security boundary")
class AuthorizationControllerTest {

	@Autowired private MockMvc mockMvc;

	@Nested
	@DisplayName("GET /espi/1_1/resource/Authorization")
	class GetAllAuthorizations {

		@Test
		@DisplayName("returns 401 when unauthenticated")
		void unauthenticated_is_401() throws Exception {
			mockMvc.perform(get("/espi/1_1/resource/Authorization"))
					.andExpect(status().isUnauthorized());
		}

		@Test
		@DisplayName("returns 403 with a customer FB-scoped token (energy-data scope)")
		void customerFbScope_is_403() throws Exception {
			mockMvc.perform(get("/espi/1_1/resource/Authorization")
							.with(opaqueAuthority("FB_15")))
					.andExpect(status().isForbidden());
		}

		@Test
		@DisplayName("returns 403 with an arbitrary unrelated scope")
		void unrelatedScope_is_403() throws Exception {
			mockMvc.perform(get("/espi/1_1/resource/Authorization")
							.with(opaqueAuthority("SCOPE_Some_Random_Scope")))
					.andExpect(status().isForbidden());
		}

		@Test
		@DisplayName("DataCustodian admin scope passes the security gate")
		void dcAdmin_passes() throws Exception {
			int httpStatus = mockMvc.perform(get("/espi/1_1/resource/Authorization")
							.with(opaqueAuthority("SCOPE_DataCustodian_Admin_Access")))
					.andReturn().getResponse().getStatus();
			assertPassedSecurityGate(httpStatus);
		}

		@Test
		@DisplayName("Third Party client access token (FB=34_35, client_credentials) passes the security gate")
		void clientAccessToken_passes() throws Exception {
			int httpStatus = mockMvc.perform(get("/espi/1_1/resource/Authorization")
							.with(opaqueAuthority("ESPI_CLIENT_ACCESS_TOKEN")))
					.andReturn().getResponse().getStatus();
			assertPassedSecurityGate(httpStatus);
		}

		@Test
		@DisplayName("returns 403 with ThirdParty_Admin_Access: only the client access token is accepted")
		void tpAdminScope_is_403() throws Exception {
			mockMvc.perform(get("/espi/1_1/resource/Authorization")
							.with(opaqueAuthority("SCOPE_ThirdParty_Admin_Access")))
					.andExpect(status().isForbidden());
		}
	}

	@Nested
	@DisplayName("GET /espi/1_1/resource/Authorization/{id}")
	class GetAuthorization {

		@Test
		@DisplayName("returns 401 when unauthenticated")
		void unauthenticated_is_401() throws Exception {
			mockMvc.perform(get("/espi/1_1/resource/Authorization/" + UUID.randomUUID()))
					.andExpect(status().isUnauthorized());
		}

		@Test
		@DisplayName("returns 403 with a customer FB-scoped token (PII scope)")
		void customerPiiScope_is_403() throws Exception {
			mockMvc.perform(get("/espi/1_1/resource/Authorization/" + UUID.randomUUID())
							.with(opaqueAuthority("FB_54")))
					.andExpect(status().isForbidden());
		}

		@Test
		@DisplayName("DataCustodian admin scope passes the security gate")
		void dcAdmin_passes() throws Exception {
			int httpStatus = mockMvc.perform(get("/espi/1_1/resource/Authorization/" + UUID.randomUUID())
							.with(opaqueAuthority("SCOPE_DataCustodian_Admin_Access")))
					.andReturn().getResponse().getStatus();
			assertPassedSecurityGate(httpStatus);
		}

		@Test
		@DisplayName("Third Party client access token (FB=34_35, client_credentials) passes the security gate")
		void clientAccessToken_passes() throws Exception {
			int httpStatus = mockMvc.perform(get("/espi/1_1/resource/Authorization/" + UUID.randomUUID())
							.with(opaqueAuthority("ESPI_CLIENT_ACCESS_TOKEN")))
					.andReturn().getResponse().getStatus();
			assertPassedSecurityGate(httpStatus);
		}
	}

	/**
	 * A client access token's Authorization (#202) has no RetailCustomer. It is listed and read like a customer
	 * Authorization, with the real mapper and export, and only by its own Third Party (or the DataCustodian admin).
	 */
	@Nested
	@Transactional
	@DisplayName("a client access token's Authorization (no RetailCustomer, #202)")
	class ClientAuthorizations {

		// Relative, not a fixed date: the exported status reads the clock (an expired ACTIVE grant exports 0)
		private final Instant expires = Instant.now().plus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);

		private UUID own;
		private UUID other;

		@BeforeEach
		void provision() {
			own = provisionFor(OWN_CLIENT, "6b7c8d9e-0f1a-5b2c-9d3e-4f5a6b7c8d9e", "FB=34_35_66_67", expires);
			other = provisionFor(OTHER_CLIENT, "7c8d9e0f-1a2b-5c3d-8e4f-5a6b7c8d9e0f", "FB=66_67", expires);
		}

		@Test
		@DisplayName("entry: valid ESPI, status 1 (Active), expires_at in epoch seconds, XSD names and values (#412)")
		void entryIsValidEspi() throws Exception {
			String xml = mockMvc.perform(get("/espi/1_1/resource/Authorization/" + own).with(clientAccessToken(OWN_CLIENT)))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsString();

			assertThat(xml).contains("<espi:status>1</espi:status>",
					"<espi:expires_at>" + expires.getEpochSecond() + "</espi:expires_at>",
					"<espi:grant_type>client_credentials</espi:grant_type>",
					"<espi:token_type>Bearer</espi:token_type>",
					"<espi:authorizationURI>")
					.doesNotContain("expiresIn", "grantType", "tokenType", "authorizationUri");
			assertThat(EspiXmlSchemaValidator.instance().validate(xml).issues())
					.filteredOn(issue -> issue.severity() != EspiXmlSchemaValidator.Severity.WARNING)
					.isEmpty();
		}

		@Test
		@DisplayName("a PENDING Authorization of its own is neither listed nor read (#412)")
		void pendingIsLeftOut() throws Exception {
			AuthorizationEntity pending = authorizationRepository.findById(own).orElseThrow();
			pending.setStatus(AuthorizationEntity.STATUS_PENDING);
			authorizationRepository.saveAndFlush(pending);

			assertThat(mockMvc.perform(get("/espi/1_1/resource/Authorization").with(clientAccessToken(OWN_CLIENT)))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsString())
					.doesNotContain(own.toString());
			mockMvc.perform(get("/espi/1_1/resource/Authorization/" + own).with(clientAccessToken(OWN_CLIENT)))
					.andExpect(status().isNotFound());
		}

		@Test
		@DisplayName("feed: 200 with its own client Authorization, not another client's")
		void feedListsOwnClientAuthorization() throws Exception {
			String xml = mockMvc.perform(get("/espi/1_1/resource/Authorization").with(clientAccessToken(OWN_CLIENT)))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsString();

			assertThat(xml).contains(own.toString(), "FB=34_35_66_67").doesNotContain(other.toString());
		}

		@Test
		@DisplayName("entry: 200 for its own; the admin reads both")
		void entryIsReadable() throws Exception {
			assertThat(mockMvc.perform(get("/espi/1_1/resource/Authorization/" + own).with(clientAccessToken(OWN_CLIENT)))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsString())
					.contains(own.toString(), "/Batch/Bulk/");
			for (UUID id : List.of(own, other)) {
				mockMvc.perform(get("/espi/1_1/resource/Authorization/" + id)
								.with(opaqueToken().authorities(new SimpleGrantedAuthority("SCOPE_DataCustodian_Admin_Access"))))
						.andExpect(status().isOk());
			}
		}
	}

	/**
	 * Another Third Party's client Authorization (#202): the entry is refused before the mapper, and the calling
	 * client has no Authorization of its own, so its feed is empty.
	 */
	@Nested
	@Transactional
	@DisplayName("another Third Party's client Authorization (#202)")
	class ForeignClientAuthorization {

		private UUID other;

		@BeforeEach
		void provision() {
			other = provisionFor(OTHER_CLIENT, "9e0f1a2b-3c4d-5e5f-8a6b-7c8d9e0f1a2b", "FB=66_67");
		}

		@Test
		@DisplayName("entry: 404 for a Third Party's client token, as if it did not exist")
		void entryIs404() throws Exception {
			mockMvc.perform(get("/espi/1_1/resource/Authorization/" + other).with(clientAccessToken(OWN_CLIENT)))
					.andExpect(status().isNotFound());
		}

		@Test
		@DisplayName("feed: 200 and it is not listed")
		void feedDoesNotListIt() throws Exception {
			assertThat(mockMvc.perform(get("/espi/1_1/resource/Authorization").with(clientAccessToken(OWN_CLIENT)))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsString())
					.doesNotContain(other.toString());
		}
	}

	/**
	 * A customer's grant as the back-channel provisions it (#415): its {@code espi:Authorization} validates against
	 * espi.xsd (#415's "done when") and carries the term ({@code authorizedPeriod}, epoch seconds) and the access
	 * token's expiry ({@code expires_at}, epoch seconds).
	 */
	@Nested
	@Transactional
	@DisplayName("a customer grant provisioned by the back-channel (#415)")
	class ProvisionedCustomerGrant {

		private static final String CUSTOMER_CLIENT = "authz-client-customer";
		private static final UUID POINT = UUID.fromString("5b6c7d8e-9f0a-5b1c-8d2e-3f4a5b6c7d01");

		@Autowired private SubscriptionProvisioningService subscriptionProvisioning;
		@Autowired private RetailCustomerFactory retailCustomerFactory;
		@Autowired private RetailCustomerRepository retailCustomerRepository;
		@Autowired private UsagePointRepository usagePointRepository;

		@Test
		@DisplayName("entry between refreshes (access token lapsed, inside the term): status 1 (Active), still valid ESPI")
		void entryBetweenRefreshesIsActive() throws Exception {
			long start = Instant.now().getEpochSecond() - 60;
			UUID id = provisionGrant("authz-export-415-between", start, Instant.now().plusSeconds(3_600));
			AuthorizationEntity grant = authorizationRepository.findById(id).orElseThrow();
			long lapsed = Instant.now().minusSeconds(120).truncatedTo(ChronoUnit.SECONDS).toEpochMilli();
			grant.setExpiresIn(lapsed);
			authorizationRepository.saveAndFlush(grant);

			String xml = mockMvc.perform(get("/espi/1_1/resource/Authorization/" + id)
							.with(opaqueToken().authorities(new SimpleGrantedAuthority("SCOPE_DataCustodian_Admin_Access"))))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsString();

			assertThat(xml).contains("<espi:status>1</espi:status>",
					"<espi:expires_at>" + lapsed / 1000 + "</espi:expires_at>");
			EspiXmlSchemaValidator.Result validation = EspiXmlSchemaValidator.instance().validate(xml);
			assertThat(validation.issues())
					.as(String.join("\n", EspiXmlSchemaValidator.describe(validation)))
					.filteredOn(issue -> issue.severity() != EspiXmlSchemaValidator.Severity.WARNING)
					.isEmpty();
		}

		/** A customer grant provisioned through the back-channel service, a 1-year term from {@code start}. */
		private UUID provisionGrant(String correlationId, long start, Instant expiresAt) {
			ApplicationInformationEntity application = TestIds.withUniqueId(new ApplicationInformationEntity());
			application.setClientId(CUSTOMER_CLIENT);
			application.setDataCustodianId("data_custodian");
			application.setGrantTypes(new HashSet<>(Set.of(GrantType.AUTHORIZATION_CODE)));
			applicationInformationRepository.saveAndFlush(application);
			RetailCustomerEntity customer = retailCustomerFactory.customer("authz-party-415", "authz415",
					"Sample", "Customer", "authz415@example.com");
			customer.setPassword("not-used");
			customer.setEnabled(Boolean.TRUE);
			customer = retailCustomerRepository.save(customer);
			UsagePointEntity usagePoint = new UsagePointEntity();
			usagePoint.setId(POINT);
			usagePoint.setDescription("Authorization export test service");
			usagePoint.setServiceCategory(ServiceCategory.ELECTRICITY);
			usagePoint.setRetailCustomer(customer);
			usagePointRepository.saveAndFlush(usagePoint);
			UUID id = subscriptionProvisioning.provisionFromGrant(new SubscriptionProvisionCommand(
					correlationId, CUSTOMER_CLIENT, "FB=1_3_4_5_15;IntervalDuration=3600;BlockDuration=daily",
					customer.getId(), List.of(POINT), new DateTimeInterval(31_536_000L, start), expiresAt))
					.authorizationId();
			subscriptionProvisioning.activateCustomerGrant(correlationId); // the AS saved the grant's first token
			return id;
		}

		@Test
		@DisplayName("entry: valid ESPI with authorizedPeriod and expires_at in epoch seconds, status 1 (Active)")
		void entryIsValidEspiWithTermAndExpiry() throws Exception {
			ApplicationInformationEntity application = TestIds.withUniqueId(new ApplicationInformationEntity());
			application.setClientId(CUSTOMER_CLIENT);
			application.setDataCustodianId("data_custodian");
			application.setGrantTypes(new HashSet<>(Set.of(GrantType.AUTHORIZATION_CODE)));
			applicationInformationRepository.saveAndFlush(application);
			RetailCustomerEntity customer = retailCustomerFactory.customer("authz-party-415", "authz415",
					"Sample", "Customer", "authz415@example.com");
			customer.setPassword("not-used");
			customer.setEnabled(Boolean.TRUE);
			customer = retailCustomerRepository.save(customer);
			UsagePointEntity usagePoint = new UsagePointEntity();
			usagePoint.setId(POINT);
			usagePoint.setDescription("Authorization export test service");
			usagePoint.setServiceCategory(ServiceCategory.ELECTRICITY);
			usagePoint.setRetailCustomer(customer);
			usagePointRepository.saveAndFlush(usagePoint);
			long start = Instant.now().getEpochSecond() - 60;
			Instant expiresAt = Instant.now().plusSeconds(3_600).truncatedTo(ChronoUnit.SECONDS);

			UUID id = subscriptionProvisioning.provisionFromGrant(new SubscriptionProvisionCommand(
					"authz-export-415-grant", CUSTOMER_CLIENT, "FB=1_3_4_5_15;IntervalDuration=3600;BlockDuration=daily",
					customer.getId(), List.of(POINT), new DateTimeInterval(31_536_000L, start), expiresAt))
					.authorizationId();
			subscriptionProvisioning.activateCustomerGrant("authz-export-415-grant"); // the AS saved its first token

			String xml = mockMvc.perform(get("/espi/1_1/resource/Authorization/" + id)
							.with(opaqueToken().authorities(new SimpleGrantedAuthority("SCOPE_DataCustodian_Admin_Access"))))
					.andExpect(status().isOk())
					.andReturn().getResponse().getContentAsString();

			assertThat(xml).containsPattern("<espi:authorizedPeriod>\\s*<espi:duration>31536000</espi:duration>\\s*"
							+ "<espi:start>" + start + "</espi:start>\\s*</espi:authorizedPeriod>")
					.contains("<espi:status>1</espi:status>",
					"<espi:expires_at>" + expiresAt.getEpochSecond() + "</espi:expires_at>",
					"<espi:grant_type>authorization_code</espi:grant_type>",
					"<espi:resourceURI>", "<espi:authorizationURI>");
			EspiXmlSchemaValidator.Result validation = EspiXmlSchemaValidator.instance().validate(xml);
			assertThat(validation.issues())
					.as(String.join("\n", EspiXmlSchemaValidator.describe(validation)))
					.filteredOn(issue -> issue.severity() != EspiXmlSchemaValidator.Severity.WARNING)
					.isEmpty();
		}
	}

	private static final String OWN_CLIENT = "authz-client-own";
	private static final String OTHER_CLIENT = "authz-client-other";

	@Autowired private ApplicationInformationRepository applicationInformationRepository;
	@Autowired private AuthorizationRepository authorizationRepository;
	@Autowired private ClientAuthorizationProvisioningService clientAuthorizations;

	/** A registered Third Party application and one client access token Authorization for it. */
	private UUID provisionFor(String clientId, String grantKey, String scope) {
		return provisionFor(clientId, grantKey, scope, Instant.now().plusSeconds(3_600));
	}

	private UUID provisionFor(String clientId, String grantKey, String scope, Instant expiresAt) {
		ApplicationInformationEntity application = TestIds.withUniqueId(new ApplicationInformationEntity());
		application.setClientId(clientId);
		application.setDataCustodianId("data_custodian");
		application.setGrantTypes(new HashSet<>(Set.of(GrantType.CLIENT_CREDENTIALS)));
		applicationInformationRepository.saveAndFlush(application);
		return clientAuthorizations.provision(new ClientAuthorizationCommand(grantKey, clientId, scope,
				expiresAt)).authorizationId();
	}

	/** A Third Party client access token as EspiScopeOpaqueTokenIntrospector maps it. */
	private static RequestPostProcessor clientAccessToken(String clientId) {
		return opaqueToken()
				.attributes(attributes -> {
					attributes.put("client_id", clientId);
					attributes.put("sub", clientId);
				})
				.authorities(new SimpleGrantedAuthority(EspiScopeOpaqueTokenIntrospector.CLIENT_ACCESS_TOKEN));
	}

	/**
	 * Spring Security's {@code jwt()} request post-processor builds a Jwt-backed Authentication
	 * with the supplied authorities. ESPI uses opaque tokens at runtime, but {@code jwt()} is the
	 * Spring-Security-test idiomatic way to attach an authenticated principal with specific
	 * authorities to a MockMvc request — the resource server doesn't care which token format
	 * produced the authorities for {@code hasAuthority} / {@code hasAnyAuthority} checks.
	 */
	private static org.springframework.test.web.servlet.request.RequestPostProcessor opaqueAuthority(String scope) {
		return jwt().authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority(scope));
	}

	/**
	 * The security gate is what's under test. Anything that isn't 401 (unauthenticated) or 403
	 * (forbidden) means the gate let the caller through. Body content / functional response codes
	 * are tested elsewhere when the controller's stub is implemented.
	 */
	private static void assertPassedSecurityGate(int httpStatus) {
		org.assertj.core.api.Assertions.assertThat(httpStatus)
				.as("Expected security gate to allow the request through (i.e. NOT 401 or 403)")
				.isNotEqualTo(401)
				.isNotEqualTo(403);
	}
}
