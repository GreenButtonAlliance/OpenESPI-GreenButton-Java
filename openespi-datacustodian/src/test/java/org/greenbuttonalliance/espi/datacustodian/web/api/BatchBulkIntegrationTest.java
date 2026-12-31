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
import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.common.ServiceCategory;
import org.greenbuttonalliance.espi.common.domain.common.enums.GrantType;
import org.greenbuttonalliance.espi.common.domain.common.enums.TokenType;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.AuthorizationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.IntervalBlockEntity;
import org.greenbuttonalliance.espi.common.domain.usage.IntervalReadingEntity;
import org.greenbuttonalliance.espi.common.domain.usage.MeterReadingEntity;
import org.greenbuttonalliance.espi.common.domain.usage.ReadingTypeEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.domain.usage.SubscriptionEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsageSummaryEntity;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;
import org.greenbuttonalliance.espi.common.ids.SubscriptionKind;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.AuthorizationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.SubscriptionRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationCommand;
import org.greenbuttonalliance.espi.common.service.ClientAuthorizationProvisioningService.ClientAuthorizationResult;
import org.greenbuttonalliance.espi.common.service.RetailCustomerFactory;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService.SubscriptionProvisionCommand;
import org.greenbuttonalliance.espi.common.service.SubscriptionProvisioningService.SubscriptionProvisionResult;
import org.greenbuttonalliance.espi.common.xml.EspiXmlSchemaValidator;
import org.greenbuttonalliance.espi.datacustodian.TestIds;
import org.greenbuttonalliance.espi.datacustodian.config.EspiScopeOpaqueTokenIntrospector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.opaqueToken;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code GET /Batch/Bulk/{bulkId}} (#256) with real data, the real export service and the real security rules: only
 * a client access token's own Bulk, only its customers who granted FB_35, each trimmed by their own grant; the
 * DataCustodian admin's view; and an XSD-valid feed.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Batch/Bulk feed (#256)")
class BatchBulkIntegrationTest {

	private static final String BASE = "http://localhost/espi/1_1/resource";
	private static final long DAY = 86_400L;
	private static final String TP1 = "bulk-tp-one";
	private static final String TP2 = "bulk-tp-two";

	// Customer grants, in Authorization id order (the order of a Bulk's parts).
	private static final UUID GRANT_A = UUID.fromString("0a5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c01");
	private static final UUID GRANT_B = UUID.fromString("0b5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c02");
	private static final UUID GRANT_NO_BULK = UUID.fromString("0c5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c03");
	private static final UUID GRANT_LOOKALIKE = UUID.fromString("0d5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c04");
	private static final UUID GRANT_REVOKED = UUID.fromString("0e5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c05");
	private static final UUID GRANT_EXPIRED = UUID.fromString("0f5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c06");
	private static final UUID GRANT_PENDING = UUID.fromString("1a5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c07");
	private static final UUID GRANT_OTHER_TP = UUID.fromString("1b5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c08");
	private static final UUID GRANT_UNREADABLE = UUID.fromString("1c5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c09");
	private static final UUID GRANT_SHARING = UUID.fromString("1d5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c0a");
	private static final UUID GRANT_NO_ENERGY_FBS = UUID.fromString("1e5b1c2d-3e4f-5a6b-8c7d-8e9f0a1b2c0b");

	private static final UUID POINT_A = UUID.fromString("2a6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d01");
	private static final UUID POINT_B = UUID.fromString("2b6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d02");
	private static final UUID POINT_NO_BULK = UUID.fromString("2c6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d03");
	private static final UUID POINT_LOOKALIKE = UUID.fromString("2d6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d04");
	private static final UUID POINT_REVOKED = UUID.fromString("2e6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d05");
	private static final UUID POINT_EXPIRED = UUID.fromString("2f6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d06");
	private static final UUID POINT_PENDING = UUID.fromString("3a6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d07");
	private static final UUID POINT_OTHER_TP = UUID.fromString("3b6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d08");
	private static final UUID POINT_UNREADABLE = UUID.fromString("3c6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d09");
	private static final UUID POINT_NO_ENERGY_FBS = UUID.fromString("3e6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d0b");
	private static final UUID POINT_PROVISIONED = UUID.fromString("3f6c2d3e-4f50-5b6c-9d8e-9f0a1b2c3d0c");

	private static final UUID METER_READING_A = UUID.fromString("4a7d3e4f-5061-5c7d-8e9f-a0b1c2d3e401");
	private static final UUID READING_TYPE = UUID.fromString("4b7d3e4f-5061-5c7d-8e9f-a0b1c2d3e402");
	private static final UUID RECENT_BLOCK_A = UUID.fromString("4c7d3e4f-5061-5c7d-8e9f-a0b1c2d3e403");
	private static final UUID OLD_BLOCK_A = UUID.fromString("4d7d3e4f-5061-5c7d-8e9f-a0b1c2d3e404");
	private static final UUID SUMMARY_A = UUID.fromString("4e7d3e4f-5061-5c7d-8e9f-a0b1c2d3e405");
	private static final UUID SUMMARY_B = UUID.fromString("4f7d3e4f-5061-5c7d-8e9f-a0b1c2d3e406");
	private static final UUID SUMMARY_NO_ENERGY_FBS = UUID.fromString("5a7d3e4f-5061-5c7d-8e9f-a0b1c2d3e407");

	/** Interval metering, electricity, bulk transfer; HistoryLength 5 days. */
	private static final String SCOPE_A = "FB=1_3_4_5_35;IntervalDuration=3600;BlockDuration=daily;HistoryLength=432000";
	/** Interval metering, gas, usage summaries, bulk transfer; no HistoryLength. */
	private static final String SCOPE_B = "FB=1_3_4_10_15_35;IntervalDuration=3600;BlockDuration=daily";

	private long now;
	private ApplicationInformationEntity tp1;
	private ApplicationInformationEntity tp2;
	private ClientAuthorizationResult tp1Client;
	private ClientAuthorizationResult tp2Client;

	@Autowired private MockMvc mockMvc;
	@Autowired private AuthorizationRepository authorizationRepository;
	@Autowired private RetailCustomerRepository retailCustomerRepository;
	@Autowired private RetailCustomerFactory retailCustomerFactory;
	@Autowired private ApplicationInformationRepository applicationInformationRepository;
	@Autowired private SubscriptionRepository subscriptionRepository;
	@Autowired private UsagePointRepository usagePointRepository;
	@Autowired private ClientAuthorizationProvisioningService clientAuthorizations;
	@Autowired private SubscriptionProvisioningService subscriptionProvisioning;
	@Autowired private CustodianIdGenerator ids;
	@Autowired private EntityManager entityManager;

	@BeforeEach
	void setUp() {
		now = Instant.now().getEpochSecond();
		tp1 = application(TP1);
		tp2 = application(TP2);
		tp1Client = provision(TP1, "FB=34_35_66_67");
		tp2Client = provision(TP2, "FB=34_35");

		grant(GRANT_A, tp1, SCOPE_A, AuthorizationEntity.STATUS_ACTIVE, pointA());
		grant(GRANT_B, tp1, SCOPE_B, AuthorizationEntity.STATUS_ACTIVE, pointB());
		grant(GRANT_NO_BULK, tp1, "FB=1_3_4_5", AuthorizationEntity.STATUS_ACTIVE,
				point(POINT_NO_BULK, ServiceCategory.ELECTRICITY));
		grant(GRANT_LOOKALIKE, tp1, "FB=1_3_4_5_135", AuthorizationEntity.STATUS_ACTIVE,
				point(POINT_LOOKALIKE, ServiceCategory.ELECTRICITY));
		grant(GRANT_REVOKED, tp1, "FB=1_3_4_5_35", AuthorizationEntity.STATUS_REVOKED,
				point(POINT_REVOKED, ServiceCategory.ELECTRICITY));
		AuthorizationEntity expired = grant(GRANT_EXPIRED, tp1, "FB=1_3_4_5_35", AuthorizationEntity.STATUS_ACTIVE,
				point(POINT_EXPIRED, ServiceCategory.ELECTRICITY));
		// expired by its term (A′: the token's expiry alone never ends a customer grant)
		expired.setAuthorizedPeriod(new DateTimeInterval(DAY, now - 2 * DAY));
		expired.setExpiresIn(System.currentTimeMillis() - 60_000L);
		grant(GRANT_PENDING, tp1, "FB=1_3_4_5_35", AuthorizationEntity.STATUS_PENDING,
				point(POINT_PENDING, ServiceCategory.ELECTRICITY));
		grant(GRANT_OTHER_TP, tp2, "FB=1_3_4_5_35", AuthorizationEntity.STATUS_ACTIVE,
				point(POINT_OTHER_TP, ServiceCategory.ELECTRICITY));
		grant(GRANT_UNREADABLE, tp1, "FB=1_3_4_5_35;HistoryLength=-1", AuthorizationEntity.STATUS_ACTIVE,
				point(POINT_UNREADABLE, ServiceCategory.ELECTRICITY));
		// FB_35, FB_15 and an energy Subscription, but no FB_4 (mandatory in REQ.21): its own token could not read
		// Batch/Subscription, so it releases nothing, not even the summary its FB_15 names.
		UsagePointEntity noEnergyFbs = point(POINT_NO_ENERGY_FBS, ServiceCategory.ELECTRICITY);
		noEnergyFbs.getUsageSummaries().add(summary(SUMMARY_NO_ENERGY_FBS, noEnergyFbs));
		grant(GRANT_NO_ENERGY_FBS, tp1, "FB=1_3_15_35", AuthorizationEntity.STATUS_ACTIVE, noEnergyFbs);
		authorizationRepository.flush();
	}

	@Nested
	@DisplayName("the Third Party's client access token")
	class ThirdPartyView {

		@Test
		@DisplayName("reads its energy Bulk: the FB_35 grants only, no Authorization entries, XSD-valid")
		void reads_its_energy_bulk() throws Exception {
			String xml = fetch(tp1Client.resourceUri(), client(tp1Client, TP1));

			assertThat(xml)
					.contains(POINT_A.toString(), POINT_B.toString())
					.doesNotContain(POINT_NO_BULK.toString(), POINT_LOOKALIKE.toString(), POINT_REVOKED.toString(),
							POINT_EXPIRED.toString(), POINT_PENDING.toString(), POINT_OTHER_TP.toString(),
							POINT_UNREADABLE.toString(), POINT_NO_ENERGY_FBS.toString(), "espi-entry/Authorization")
					.contains("href=\"" + BASE + "/Batch/Bulk/" + bulkId(tp1Client.resourceUri())
							+ "\" type=\"espi-feed/Bulk\"");
			assertThat(entryResources(xml)).first().isEqualTo("UsagePoint");
			assertValid(xml);
		}

		@Test
		@DisplayName("each customer's part is trimmed by their own grant: commodity, summaries, HistoryLength")
		void each_part_is_trimmed_by_its_own_grant() throws Exception {
			String xml = fetch(tp1Client.resourceUri(), client(tp1Client, TP1), "published-min", ago(60 * DAY));

			assertThat(xml)
					// A: electricity, HistoryLength 5 days, no summary FB
					.contains(POINT_A.toString(), METER_READING_A.toString(), RECENT_BLOCK_A.toString())
					.doesNotContain(OLD_BLOCK_A.toString(), SUMMARY_A.toString())
					// B: gas with FB_15
					.contains(POINT_B.toString(), SUMMARY_B.toString());
			assertThat(entryIds(xml)).doesNotHaveDuplicates();
			assertValid(xml);
		}

		@Test
		@DisplayName("a UsagePoint shared by two members is one entry; the second member adds only what it alone reads")
		void shared_usage_point_is_one_entry() throws Exception {
			UsagePointEntity pointA = usagePointRepository.findById(POINT_A).orElseThrow();
			grant(GRANT_SHARING, tp1, "FB=1_3_4_5_35", AuthorizationEntity.STATUS_ACTIVE, pointA);
			authorizationRepository.flush();

			String xml = fetch(tp1Client.resourceUri(), client(tp1Client, TP1), "published-min", ago(60 * DAY));

			assertThat(entryIds(xml)).doesNotHaveDuplicates()
					.contains(POINT_A.toString(), RECENT_BLOCK_A.toString(), OLD_BLOCK_A.toString());
			assertValid(xml);
		}

		@Test
		@DisplayName("a grant whose stored scope does not parse is left out with one WARN naming only its id")
		void unreadable_scope_is_left_out(CapturedOutput output) throws Exception {
			String xml = fetch(tp1Client.resourceUri(), client(tp1Client, TP1));

			assertThat(xml).contains(POINT_A.toString()).doesNotContain(POINT_UNREADABLE.toString());
			assertThat(output.getAll())
					.contains("authorization " + GRANT_UNREADABLE + " has an unreadable scope")
					.doesNotContain("HistoryLength=-1");
		}

		@Test
		@DisplayName("its Retail Customer Bulk is an empty feed until #313")
		void retail_customer_bulk_is_empty() throws Exception {
			String xml = fetch(tp1Client.customerResourceUri(), client(tp1Client, TP1));

			assertThat(xml).contains("type=\"espi-feed/Bulk\"").doesNotContain("<atom:entry");
			assertValid(xml);
		}

		@Test
		@DisplayName("the range parameters behave as on Batch/Subscription: bad or reversed values are 400")
		void range_parameters_are_validated() throws Exception {
			mockMvc.perform(get(url(tp1Client.resourceUri())).param("published-min", "2026-11-01T00:00:00")
							.with(client(tp1Client, TP1)))
					.andExpect(status().isBadRequest());
			mockMvc.perform(get(url(tp1Client.resourceUri())).param("published-min", ago(DAY))
							.param("published-max", ago(2 * DAY)).with(client(tp1Client, TP1)))
					.andExpect(status().isBadRequest());
			// Access first: a Bulk the token may not read is 404 whatever its parameters.
			mockMvc.perform(get(url(tp2Client.resourceUri())).param("published-min", "bad").with(client(tp1Client, TP1)))
					.andExpect(status().isNotFound());
		}
	}

	@Nested
	@DisplayName("a Bulk the token may not read is 404 with an empty body")
	class NotFound {

		@Test
		@DisplayName("another Third Party's Bulk, even with its URI in the token")
		void other_third_partys_bulk() throws Exception {
			RequestPostProcessor tokenWithForeignUri = clientToken(TP1, tp2Client.resourceUri(), null);
			expectNotFound(tp2Client.resourceUri(), tokenWithForeignUri);
			expectNotFound(tp2Client.resourceUri(), client(tp1Client, TP1));
		}

		@Test
		@DisplayName("the same Third Party's Bulk id from another (older) token")
		void older_tokens_bulk() throws Exception {
			ClientAuthorizationResult older = provision(TP1, "FB=34_35");
			expectNotFound(older.resourceUri(), client(tp1Client, TP1));
		}

		@Test
		@DisplayName("an FB=66_67 token asking for an energy Bulk id")
		void customer_bulk_token_asking_energy() throws Exception {
			RequestPostProcessor customerBulkOnly = clientToken(TP1, null, tp1Client.customerResourceUri());
			expectNotFound(tp1Client.resourceUri(), customerBulkOnly);
		}

		@Test
		@DisplayName("a customer Subscription id, an unknown id, and a revoked or expired client Authorization")
		void not_a_live_bulk() throws Exception {
			String customerSubscription = BASE + "/Batch/Bulk/" + ids.subscriptionId(GRANT_A, SubscriptionKind.ENERGY);
			expectNotFound(customerSubscription, clientToken(TP1, customerSubscription, null));
			String unknown = BASE + "/Batch/Bulk/" + UUID.fromString("5a8e4f50-6172-5d8e-9fa0-b1c2d3e4f501");
			expectNotFound(unknown, clientToken(TP1, unknown, null));
			expectNotFound(unknown, admin());

			AuthorizationEntity clientAuthorization = authorizationRepository.findById(tp1Client.authorizationId())
					.orElseThrow();
			clientAuthorization.setExpiresIn(System.currentTimeMillis() - 1_000L);
			authorizationRepository.flush();
			expectNotFound(tp1Client.resourceUri(), client(tp1Client, TP1));
			expectNotFound(tp1Client.resourceUri(), admin());

			clientAuthorization.setExpiresIn(System.currentTimeMillis() + 3_600_000L);
			clientAuthorization.setStatus(AuthorizationEntity.STATUS_REVOKED);
			authorizationRepository.flush();
			expectNotFound(tp1Client.resourceUri(), client(tp1Client, TP1));
		}

		private void expectNotFound(String uri, RequestPostProcessor token) throws Exception {
			mockMvc.perform(get(url(uri)).with(token))
					.andExpect(status().isNotFound())
					.andExpect(content().string(""));
		}
	}

	@Nested
	@DisplayName("only a client access token or the admin reaches Batch/Bulk (403 otherwise)")
	class Forbidden {

		@Test
		@DisplayName("customer access token, registration access token, ThirdParty_Admin_Access alone")
		void other_tokens_are_refused() throws Exception {
			RequestPostProcessor customerToken = opaqueToken()
					.attributes(attributes -> attributes.put("resourceURI", tp1Client.resourceUri()))
					.authorities(new SimpleGrantedAuthority("FB_4"), new SimpleGrantedAuthority("FB_5"),
							new SimpleGrantedAuthority("FB_35"));
			RequestPostProcessor registrationToken = opaqueToken()
					.attributes(attributes -> {
						attributes.put("resourceURI", tp1Client.resourceUri());
						attributes.put("client_id", TP1);
					})
					.authorities(new SimpleGrantedAuthority("ESPI_REGISTRATION_ACCESS_TOKEN"));
			RequestPostProcessor thirdPartyAdmin = opaqueToken()
					.attributes(attributes -> attributes.put("client_id", TP1))
					.authorities(new SimpleGrantedAuthority("SCOPE_ThirdParty_Admin_Access"));

			for (RequestPostProcessor token : List.of(customerToken, registrationToken, thirdPartyAdmin)) {
				mockMvc.perform(get(url(tp1Client.resourceUri())).with(token))
						.andExpect(EspiErrorResponses.insufficientScope());
			}
		}

		@Test
		@DisplayName("nothing is served below a Bulk id")
		void deeper_path_is_admin_only() throws Exception {
			mockMvc.perform(get(url(tp1Client.resourceUri()) + "/UsagePoint").with(client(tp1Client, TP1)))
					.andExpect(EspiErrorResponses.insufficientScope());
		}

		@Test
		@DisplayName("a client access token still reads no Batch/Subscription and no root usage resource (#202)")
		void client_token_reads_nothing_else() throws Exception {
			UUID subscriptionA = ids.subscriptionId(GRANT_A, SubscriptionKind.ENERGY);
			mockMvc.perform(get(BASE + "/Batch/Subscription/" + subscriptionA).with(client(tp1Client, TP1)))
					.andExpect(EspiErrorResponses.insufficientScope());
			mockMvc.perform(get(BASE + "/UsagePoint").with(client(tp1Client, TP1)))
					.andExpect(EspiErrorResponses.insufficientScope());
			mockMvc.perform(get(BASE + "/UsagePoint/" + POINT_A).with(client(tp1Client, TP1)))
					.andExpect(EspiErrorResponses.insufficientScope());
		}
	}

	@Nested
	@DisplayName("the DataCustodian admin (owner decision, 2026-12-28)")
	class AdminView {

		@Test
		@DisplayName("gets every active grant of that Third Party, each after its Authorization entry, none of another's")
		void every_active_grant_with_authorization_entries() throws Exception {
			String xml = fetch(tp1Client.resourceUri(), admin());

			// With or without FB_35; still trimmed by each grant (the FB_4-less grant contributes no UsagePoint).
			assertThat(xml)
					.contains(POINT_A.toString(), POINT_B.toString(), POINT_NO_BULK.toString(),
							POINT_LOOKALIKE.toString())
					.doesNotContain(POINT_REVOKED.toString(), POINT_EXPIRED.toString(), POINT_PENDING.toString(),
							POINT_OTHER_TP.toString(), POINT_UNREADABLE.toString(), POINT_NO_ENERGY_FBS.toString());
			assertThat(authorizationEntryIds(xml)).containsExactly(GRANT_A.toString(), GRANT_B.toString(),
					GRANT_NO_BULK.toString(), GRANT_LOOKALIKE.toString(), GRANT_NO_ENERGY_FBS.toString());
			List<String> resources = entryResources(xml);
			assertThat(resources.get(resources.indexOf("Authorization") + 1)).isEqualTo("UsagePoint");
			assertValid(xml);
		}

		@Test
		@DisplayName("a grant without FB_4 is its Authorization entry alone: no UsagePoint and no summary")
		void grant_without_usage_fbs_releases_nothing() throws Exception {
			String range = ago(60 * DAY);
			String adminXml = fetch(tp1Client.resourceUri(), admin(), "published-min", range);
			String thirdPartyXml = fetch(tp1Client.resourceUri(), client(tp1Client, TP1), "published-min", range);

			assertThat(adminXml)
					.contains(SUMMARY_B.toString(), "/Authorization/" + GRANT_NO_ENERGY_FBS)
					.doesNotContain(POINT_NO_ENERGY_FBS.toString(), SUMMARY_NO_ENERGY_FBS.toString());
			assertThat(thirdPartyXml)
					.contains(SUMMARY_B.toString())
					.doesNotContain(POINT_NO_ENERGY_FBS.toString(), SUMMARY_NO_ENERGY_FBS.toString());
			assertValid(adminXml);
		}

		@Test
		@DisplayName("a Retail Customer Bulk is an empty feed until #313")
		void retail_customer_bulk_is_empty() throws Exception {
			assertThat(fetch(tp1Client.customerResourceUri(), admin())).doesNotContain("<atom:entry");
		}
	}

	/**
	 * The live-grant rule (#415, owner ruling A′ 2026-12-29) on grants provisioned the way the back-channel provisions
	 * them: a member is ACTIVE and inside its {@code authorizedPeriod}; its access token's expiry decides nothing.
	 */
	@Nested
	@DisplayName("the live-grant rule (#415)")
	class LiveGrant {

		private static final long YEAR = 31_536_000L;
		private static final String CORRELATION_ID = "bulk-live-grant-415";

		/** The resourceURI of the grant the last {@link #provisionedPending} call provisioned. */
		private String provisionedResourceUri;

		@Test
		@DisplayName("a provisioned grant inside its term with a live token is a member in both views")
		void provisioned_live_grant_is_a_member() throws Exception {
			UUID id = provisioned(new DateTimeInterval(YEAR, now - 60), Instant.now().plusSeconds(3_600));

			assertThat(fetch(tp1Client.resourceUri(), client(tp1Client, TP1)))
					.contains(POINT_A.toString(), POINT_PROVISIONED.toString());
			assertThat(fetch(tp1Client.resourceUri(), admin()))
					.contains(POINT_PROVISIONED.toString(), "/Authorization/" + id);
		}

		@Test
		@DisplayName("a passed access-token expiry inside the term keeps it a member: a grant between refreshes is live (A′)")
		void expiry_passed_inside_term_is_a_member() throws Exception {
			UUID id = provisioned(new DateTimeInterval(YEAR, now - 7_200), Instant.now().minusSeconds(60));

			assertThat(fetch(tp1Client.resourceUri(), client(tp1Client, TP1)))
					.contains(POINT_A.toString(), POINT_PROVISIONED.toString());
			assertThat(fetch(tp1Client.resourceUri(), admin()))
					.contains(POINT_PROVISIONED.toString(), "/Authorization/" + id);
		}

		@Test
		@DisplayName("a term that has ended leaves it out of both views, even with a live token expiry")
		void term_ended_is_not_a_member() throws Exception {
			UUID id = provisioned(new DateTimeInterval(YEAR, now - 2 * YEAR), Instant.now().plusSeconds(3_600));
			AuthorizationEntity grant = authorizationRepository.findById(id).orElseThrow();
			grant.setExpiresIn(System.currentTimeMillis() + 3_600_000L); // past the clamp: only the term ended
			authorizationRepository.saveAndFlush(grant);

			assertThat(fetch(tp1Client.resourceUri(), client(tp1Client, TP1)))
					.contains(POINT_A.toString()).doesNotContain(POINT_PROVISIONED.toString());
			assertThat(fetch(tp1Client.resourceUri(), admin()))
					.contains(POINT_A.toString()).doesNotContain(POINT_PROVISIONED.toString(), id.toString());
			assertThat(subscriptionProvisioning.recordTokenRefresh(CORRELATION_ID, Instant.now().plusSeconds(7_200),
					Instant.now())).isFalse();
		}

		@Test
		@DisplayName("a no-end term (duration 0) with a live token is a member long after it began")
		void no_end_term_is_a_member() throws Exception {
			provisioned(new DateTimeInterval(0L, now - 10 * YEAR), Instant.now().plusSeconds(3_600));

			assertThat(fetch(tp1Client.resourceUri(), client(tp1Client, TP1))).contains(POINT_PROVISIONED.toString());
		}

		@Test
		@DisplayName("a grant with no authorizedPeriod (no term, not \"no end\") is in neither view, even with a live expiry")
		void no_authorized_period_is_not_a_member() throws Exception {
			UUID id = provisioned(new DateTimeInterval(YEAR, now - 60), Instant.now().plusSeconds(3_600));
			AuthorizationEntity grant = authorizationRepository.findById(id).orElseThrow();
			grant.setAuthorizedPeriod(null);
			authorizationRepository.saveAndFlush(grant);

			assertThat(authorizationRepository.findById(id)).hasValueSatisfying(stored ->
					assertThat(stored).returns(null, AuthorizationEntity::getAuthorizedPeriod)
							.returns(true, AuthorizationEntity::isActive));
			assertThat(fetch(tp1Client.resourceUri(), client(tp1Client, TP1)))
					.contains(POINT_A.toString()).doesNotContain(POINT_PROVISIONED.toString());
			assertThat(fetch(tp1Client.resourceUri(), admin()))
					.contains(POINT_A.toString()).doesNotContain(POINT_PROVISIONED.toString(), id.toString());
		}

		@Test
		@DisplayName("a grant provisioned but never completed by the AS (PENDING) is in neither view, inside its term")
		void pending_grant_is_not_a_member() throws Exception {
			UUID id = provisionedPending(new DateTimeInterval(YEAR, now - 60), Instant.now().plusSeconds(3_600));

			assertThat(authorizationRepository.findById(id)).hasValueSatisfying(stored ->
					assertThat(stored).returns(AuthorizationEntity.STATUS_PENDING, AuthorizationEntity::getStatus));
			assertThat(fetch(tp1Client.resourceUri(), client(tp1Client, TP1)))
					.contains(POINT_A.toString()).doesNotContain(POINT_PROVISIONED.toString());
			assertThat(fetch(tp1Client.resourceUri(), admin()))
					.contains(POINT_A.toString()).doesNotContain(POINT_PROVISIONED.toString(), id.toString());

			// the AS saved the token: the same grant becomes a member
			assertThat(subscriptionProvisioning.activateCustomerGrant(CORRELATION_ID)).isTrue();
			reload();
			assertThat(fetch(tp1Client.resourceUri(), client(tp1Client, TP1))).contains(POINT_PROVISIONED.toString());
		}

		@Test
		@DisplayName("a grant the AS revoked (back-channel) leaves the Bulk, and its customer token reads 403 (#429)")
		void revoked_grant_leaves_the_bulk() throws Exception {
			UUID id = provisioned(new DateTimeInterval(YEAR, now - 60), Instant.now().plusSeconds(3_600));
			RequestPostProcessor customerToken = opaqueToken()
					.attributes(attributes -> attributes.put("resourceURI", provisionedResourceUri))
					.authorities(new SimpleGrantedAuthority("FB_4"), new SimpleGrantedAuthority("FB_5"),
							new SimpleGrantedAuthority("FB_35"));
			assertThat(fetch(tp1Client.resourceUri(), client(tp1Client, TP1))).contains(POINT_PROVISIONED.toString());
			mockMvc.perform(get(BASE + "/UsagePoint").with(customerToken)).andExpect(status().isOk());

			assertThat(subscriptionProvisioning.revokeCustomerGrant(CORRELATION_ID)).isTrue();
			reload();

			assertThat(authorizationRepository.findById(id)).hasValueSatisfying(stored ->
					assertThat(stored).returns(AuthorizationEntity.STATUS_REVOKED, AuthorizationEntity::getStatus));
			assertThat(fetch(tp1Client.resourceUri(), client(tp1Client, TP1)))
					.contains(POINT_A.toString()).doesNotContain(POINT_PROVISIONED.toString());
			assertThat(fetch(tp1Client.resourceUri(), admin()))
					.doesNotContain(POINT_PROVISIONED.toString(), id.toString());
			mockMvc.perform(get(BASE + "/UsagePoint").with(customerToken)).andExpect(status().isForbidden());
		}

		/** A TP1 customer grant with FB_35, provisioned and activated (the AS saved its token); its Authorization id. */
		private UUID provisioned(DateTimeInterval term, Instant expiresAt) {
			UUID id = provisionedPending(term, expiresAt);
			assertThat(subscriptionProvisioning.activateCustomerGrant(CORRELATION_ID)).isTrue();
			reload();
			return id;
		}

		/** A TP1 customer grant with FB_35, provisioned through the back-channel's service only; its Authorization id. */
		private UUID provisionedPending(DateTimeInterval term, Instant expiresAt) {
			String key = "live" + POINT_PROVISIONED.toString().substring(0, 4);
			RetailCustomerEntity customer = retailCustomerFactory.customer("bulk-party-" + key, "bulk" + key,
					"Sample", "Customer", "bulk" + key + "@example.com");
			customer.setPassword("not-used");
			customer.setEnabled(Boolean.TRUE);
			customer = retailCustomerRepository.save(customer);
			UsagePointEntity usagePoint = point(POINT_PROVISIONED, ServiceCategory.ELECTRICITY);
			usagePoint.setRetailCustomer(customer);
			usagePointRepository.saveAndFlush(usagePoint);

			SubscriptionProvisionResult result = subscriptionProvisioning.provisionFromGrant(
					new SubscriptionProvisionCommand(CORRELATION_ID, TP1, "FB=1_3_4_5_35", customer.getId(),
							List.of(POINT_PROVISIONED), term, expiresAt));
			provisionedResourceUri = result.resourceUri();
			reload();
			return result.authorizationId();
		}

		/** The back-channel's expiry update is one statement: read the rows again, as the next request would. */
		private void reload() {
			entityManager.flush();
			entityManager.clear();
		}
	}

	// --- helpers ------------------------------------------------------------------------------------------

	/** GET a Bulk URI (as the token carries it, on the DC's configured base) at MockMvc's base, expecting 200. */
	private String fetch(String uri, RequestPostProcessor token, String... params) throws Exception {
		MockHttpServletRequestBuilder request = get(url(uri)).with(token);
		for (int i = 0; i + 1 < params.length; i += 2) {
			request.param(params[i], params[i + 1]);
		}
		return mockMvc.perform(request)
				.andExpect(status().isOk())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_ATOM_XML))
				.andReturn().getResponse().getContentAsString();
	}

	private String ago(long seconds) {
		return Instant.ofEpochSecond(now - seconds).toString();
	}

	private static String bulkId(String uri) {
		return uri.substring(uri.lastIndexOf('/') + 1);
	}

	/** The request URL of a Bulk URI: the token's URIs use the DC's configured base, MockMvc serves {@link #BASE}. */
	private static String url(String bulkUri) {
		return BASE + "/Batch/Bulk/" + bulkId(bulkUri);
	}

	/** The entries' resource names, in feed order (from each entry's self link type). */
	private static List<String> entryResources(String xml) {
		return Pattern.compile("rel=\"self\" href=\"[^\"]*\" type=\"espi-entry/(\\w+)\"").matcher(xml)
				.results().map(match -> match.group(1)).toList();
	}

	/** Every entry's id (the last segment of its self link), in feed order. */
	private static List<String> entryIds(String xml) {
		return Pattern.compile("rel=\"self\" href=\"[^\"]*/([0-9a-f-]{36})\" type=\"espi-entry/").matcher(xml)
				.results().map(match -> match.group(1)).toList();
	}

	private static List<String> authorizationEntryIds(String xml) {
		return Pattern.compile("rel=\"self\" href=\"[^\"]*/Authorization/([0-9a-f-]{36})\" type=\"espi-entry/").matcher(xml)
				.results().map(match -> match.group(1)).toList();
	}

	/** As BatchSubscriptionIntegrationTest: valid apart from #278 (ServiceCategory written as a constant name). */
	private static void assertValid(String xml) {
		EspiXmlSchemaValidator.Result result = EspiXmlSchemaValidator.instance().validate(xml);
		assertThat(result.issues())
				.as(String.join("\n", EspiXmlSchemaValidator.describe(result)))
				.filteredOn(issue -> issue.severity() != EspiXmlSchemaValidator.Severity.WARNING)
				.allSatisfy(issue -> assertThat(issue.message()).contains("ServiceCategory"));
	}

	/** The Third Party's client access token as the AS issues it: its URIs, scope and client_id. */
	private static RequestPostProcessor client(ClientAuthorizationResult result, String clientId) {
		return clientToken(clientId, result.resourceUri(), result.customerResourceUri());
	}

	private static RequestPostProcessor clientToken(String clientId, String resourceUri, String customerResourceUri) {
		return opaqueToken()
				.attributes(attributes -> {
					if (resourceUri != null) {
						attributes.put("resourceURI", resourceUri);
					}
					if (customerResourceUri != null) {
						attributes.put("customerResourceURI", customerResourceUri);
					}
					attributes.put("client_id", clientId);
					attributes.put("scope", List.of("FB=34_35_66_67"));
				})
				.authorities(new SimpleGrantedAuthority(EspiScopeOpaqueTokenIntrospector.CLIENT_ACCESS_TOKEN));
	}

	private static RequestPostProcessor admin() {
		return opaqueToken().authorities(new SimpleGrantedAuthority("SCOPE_DataCustodian_Admin_Access"));
	}

	private ApplicationInformationEntity application(String clientId) {
		ApplicationInformationEntity application = TestIds.withUniqueId(new ApplicationInformationEntity());
		application.setClientId(clientId);
		application.setDataCustodianId("data_custodian");
		application.setGrantTypes(new HashSet<>(Set.of(GrantType.CLIENT_CREDENTIALS, GrantType.AUTHORIZATION_CODE)));
		return applicationInformationRepository.saveAndFlush(application);
	}

	private ClientAuthorizationResult provision(String clientId, String scope) {
		return clientAuthorizations.provision(new ClientAuthorizationCommand(UUID.randomUUID().toString(), clientId,
				scope, Instant.now().plusSeconds(3_600)));
	}

	/** A customer grant of {@code application} with its energy Subscription holding {@code usagePoint}. */
	private AuthorizationEntity grant(UUID id, ApplicationInformationEntity application, String scope, String status,
									  UsagePointEntity usagePoint) {
		String key = id.toString().substring(0, 8);
		RetailCustomerEntity customer = retailCustomerFactory.customer("bulk-party-" + key, "bulk" + key,
				"Sample", "Customer", "bulk" + key + "@example.com");
		customer.setPassword("not-used");
		customer.setEnabled(Boolean.TRUE);
		customer = retailCustomerRepository.save(customer);
		if (usagePoint.getRetailCustomer() == null) {
			usagePoint.setRetailCustomer(customer);
		}
		usagePoint = usagePointRepository.save(usagePoint);

		AuthorizationEntity authorization = new AuthorizationEntity(customer, application, scope);
		authorization.setId(id);
		authorization.setStatus(status);
		authorization.setThirdParty(application.getClientId());
		authorization.setGrantType(GrantType.AUTHORIZATION_CODE);
		authorization.setTokenType(TokenType.BEARER);
		authorization.setExpiresIn(System.currentTimeMillis() + 30 * DAY * 1_000L);
		authorization.setAuthorizedPeriod(new DateTimeInterval(30 * DAY, now));
		// As SubscriptionProvisioningServiceImpl sets them for a grant with an energy Subscription.
		UUID subscriptionId = ids.subscriptionId(id, SubscriptionKind.ENERGY);
		authorization.setResourceURI(BASE + "/Batch/Subscription/" + subscriptionId);
		authorization.setAuthorizationURI(BASE + "/Authorization/" + id);
		authorization = authorizationRepository.save(authorization);

		SubscriptionEntity subscription = new SubscriptionEntity(subscriptionId);
		subscription.setRetailCustomer(customer);
		subscription.setApplicationInformation(application);
		subscription.setAuthorization(authorization);
		subscription.setUsagePoints(new java.util.ArrayList<>(List.of(usagePoint)));
		subscriptionRepository.save(subscription);
		return authorization;
	}

	/** Electricity, one MeterReading with a block from yesterday and one from 40 days ago, and a summary. */
	private UsagePointEntity pointA() {
		UsagePointEntity usagePoint = point(POINT_A, ServiceCategory.ELECTRICITY);
		ReadingTypeEntity readingType = new ReadingTypeEntity();
		readingType.setId(READING_TYPE);
		readingType.setAccumulationBehaviour("4");
		readingType.setCommodity("1");
		readingType.setFlowDirection("1");
		readingType.setIntervalLength(3_600L);
		readingType.setKind("12");
		readingType.setPowerOfTenMultiplier("-3");
		readingType.setUom("72");

		MeterReadingEntity meterReading = new MeterReadingEntity();
		meterReading.setId(METER_READING_A);
		meterReading.setUsagePoint(usagePoint);
		meterReading.setReadingType(readingType);
		meterReading.getIntervalBlocks().add(block(RECENT_BLOCK_A, meterReading, now - DAY));
		meterReading.getIntervalBlocks().add(block(OLD_BLOCK_A, meterReading, now - 40 * DAY));
		usagePoint.getMeterReadings().add(meterReading);
		usagePoint.getUsageSummaries().add(summary(SUMMARY_A, usagePoint));
		return usagePoint;
	}

	/** Gas, with a summary. */
	private UsagePointEntity pointB() {
		UsagePointEntity usagePoint = point(POINT_B, ServiceCategory.GAS);
		usagePoint.getUsageSummaries().add(summary(SUMMARY_B, usagePoint));
		return usagePoint;
	}

	private static UsagePointEntity point(UUID id, ServiceCategory serviceCategory) {
		UsagePointEntity usagePoint = new UsagePointEntity();
		usagePoint.setId(id);
		usagePoint.setDescription("Bulk test service");
		usagePoint.setStatus((short) 1);
		usagePoint.setServiceCategory(serviceCategory);
		return usagePoint;
	}

	/** A 30-day billing period ending now. */
	private UsageSummaryEntity summary(UUID id, UsagePointEntity usagePoint) {
		UsageSummaryEntity summary = new UsageSummaryEntity();
		summary.setId(id);
		summary.setUsagePoint(usagePoint);
		summary.setBillingPeriod(new DateTimeInterval(30 * DAY, now - 30 * DAY));
		summary.setStatusTimeStamp(now);
		return summary;
	}

	private static IntervalBlockEntity block(UUID id, MeterReadingEntity meterReading, long start) {
		IntervalBlockEntity block = new IntervalBlockEntity();
		block.setId(id);
		block.setMeterReading(meterReading);
		block.setInterval(new DateTimeInterval(DAY, start));
		IntervalReadingEntity reading = new IntervalReadingEntity();
		reading.setIntervalBlock(block);
		reading.setTimePeriod(new DateTimeInterval(3_600L, start));
		reading.setValue(1_250_000L);
		block.getIntervalReadings().add(reading);
		return block;
	}
}
