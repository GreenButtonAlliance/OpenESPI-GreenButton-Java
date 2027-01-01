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

package org.greenbuttonalliance.espi.datacustodian.web.authorize;

import org.greenbuttonalliance.espi.common.domain.common.ServiceCategory;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.RetailCustomerEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.handoff.SignedHandoff;
import org.greenbuttonalliance.espi.handoff.SignedHandoffCodec;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.RetailCustomerRepository;
import org.greenbuttonalliance.espi.common.service.RetailCustomerFactory;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.scope.EspiScope;
import org.greenbuttonalliance.espi.datacustodian.EspiLogs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * MockMvc tests for {@link AuthorizeScreenController} — the customer-facing Authorization Screen.
 *
 * <p>Covers the security boundary (invalid-handoff rejection variants, all surfacing as a uniform
 * 400) and the happy-path GET / POST round trip (handoff verification, nonce consumption,
 * effective-scope computation, signed return handoff back to the AS).</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthorizeScreenControllerTest {

	private static final String TP_CLIENT_ID = "tp-screen-test";
	private static final String CUSTOMER_USERNAME = "screen-test-customer";
	private static final String CUSTOMER_PASSWORD = "secret123";

	@RegisterExtension private final EspiLogs logs = new EspiLogs();

	@Autowired private MockMvc mockMvc;
	@Autowired private SignedHandoffCodec codec;
	@Autowired private ApplicationInformationRepository applicationInformationRepository;
	@Autowired private RetailCustomerRepository retailCustomerRepository;
	@Autowired private RetailCustomerFactory retailCustomerFactory;
	@Autowired private UsagePointRepository usagePointRepository;
	@Autowired private PasswordEncoder customerPasswordEncoder;

	private RetailCustomerEntity customer;
	private ApplicationInformationEntity application;
	private UUID electricityUpId;
	private UUID gasUpId;

	@BeforeEach
	void seedFixtures() {
		application = applicationInformationRepository.findByClientId(TP_CLIENT_ID)
				.orElseGet(() -> {
					ApplicationInformationEntity app = new ApplicationInformationEntity();
					app.setId(UUID.randomUUID());
					app.setClientId(TP_CLIENT_ID);
					app.setClientName("Test Third Party");
					app.setThirdPartyApplicationDescription("Charts your hourly energy use");
					app.setScope(new HashSet<>(List.of("FB=4_5_10_15_54_58")));
					return applicationInformationRepository.save(app);
				});

		customer = retailCustomerRepository.findByUsername(CUSTOMER_USERNAME)
				.orElseGet(() -> {
					RetailCustomerEntity c = retailCustomerFactory.customer("screen-party-" + CUSTOMER_USERNAME,
							CUSTOMER_USERNAME, "Screen", "Tester", null);
					c.setPassword(customerPasswordEncoder.encode(CUSTOMER_PASSWORD));
					c.setEnabled(Boolean.TRUE);
					c.setAccountLocked(Boolean.FALSE);
					return retailCustomerRepository.save(c);
				});

		if (usagePointRepository.findAllByRetailCustomerId(customer.getId()).isEmpty()) {
			UsagePointEntity elec = new UsagePointEntity();
			elec.setId(UUID.randomUUID());
			elec.setServiceCategory(ServiceCategory.ELECTRICITY);
			elec.setRetailCustomer(customer);
			electricityUpId = usagePointRepository.save(elec).getId();

			UsagePointEntity gas = new UsagePointEntity();
			gas.setId(UUID.randomUUID());
			gas.setServiceCategory(ServiceCategory.GAS);
			gas.setRetailCustomer(customer);
			gasUpId = usagePointRepository.save(gas).getId();
		}
		else {
			List<UsagePointEntity> ups = usagePointRepository.findAllByRetailCustomerId(customer.getId());
			electricityUpId = ups.stream()
					.filter(u -> u.getServiceCategory() == ServiceCategory.ELECTRICITY)
					.findFirst().orElseThrow().getId();
			gasUpId = ups.stream()
					.filter(u -> u.getServiceCategory() == ServiceCategory.GAS)
					.findFirst().orElseThrow().getId();
		}
	}

	@Test
	void invalid_handoff_returns_400_uniform_page() throws Exception {
		mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", "not-a-valid-handoff")
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isBadRequest())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("Bad Request")));
	}

	@Test
	void unknown_client_id_returns_400() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-1", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				"ghost-client", "FB=4_5_15", "https://as.example.com/continue"));

		mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", token)
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isBadRequest());
	}

	@Test
	void scope_escalation_beyond_registered_returns_400() throws Exception {
		// TP registered FB=4_5_10_15_54_58; request a non-registered FB (e.g. 16)
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-2", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_16", "https://as.example.com/continue"));

		mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", token)
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isBadRequest());
	}

	@Test
	void replayed_nonce_returns_400() throws Exception {
		String reusedNonce = UUID.randomUUID().toString();
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-3", Instant.now(), Instant.now().plusSeconds(120), reusedNonce,
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));

		// First request consumes the nonce.
		mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", token)
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isOk());

		// Second request with the same nonce must be rejected.
		mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", token)
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isBadRequest());
	}

	@Test
	void happy_GET_renders_form_with_tp_name_and_csrf() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-4", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));

		mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", token)
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("Test Third Party")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"handoff\"")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"_csrf\"")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("selected_usage_point_ids")));
	}

	@Test
	void GET_shows_history_length_in_months_not_seconds() throws Exception {
		// #284: HistoryLength is seconds on the wire (REQ.21.6.1.2.1); the customer sees calendar units.
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-4h", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
				"https://as.example.com/continue"));

		mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", token)
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.containsString(
						"This application may receive energy data from up to the last 13 months (395 days).")));
	}

	@Test
	void POST_allow_redirects_to_AS_with_signed_return_handoff_carrying_approved_scope() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-5", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_10_15_54_58", "https://as.example.com/continue?state=abc"));

		MvcResult result = mockMvc.perform(post("/oauth/authorize-screen")
						.session(viewScreen(token))
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("term", "P1Y")
						.param("selected_usage_point_ids", electricityUpId.toString())
						.param("approved_pii_fbs", "54"))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrlPattern("https://as.example.com/continue?state=abc&handoff=*"))
				.andReturn();

		String location = result.getResponse().getHeader("Location");
		String returnToken = location.substring(location.indexOf("handoff=") + "handoff=".length());
		SignedHandoff.Return ret = codec.decodeReturn(returnToken);

		assertThat(ret.consent()).isEqualTo(SignedHandoff.Return.CONSENT_ALLOW);
		assertThat(ret.correlationId()).isEqualTo("corr-5");
		assertThat(ret.selectedUsagePointIds()).containsExactly(electricityUpId);

		// Effective approved scope: customer kept electricity (4, 5), data-shape 15, PII 54. Gas (10)
		// dropped, FB 58 dropped (customer didn't approve). FB 1 and 51 were not requested, so they
		// are not added: the customer may only narrow the request (#211).
		EspiScope approved = EspiScope.parse(ret.approvedScope());
		assertThat(approved.functionBlocks()).containsExactly(4, 5, 15, 54);
	}

	@Test
	void POST_deny_redirects_to_AS_with_deny_handoff_no_approved_scope() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-6", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));

		MvcResult result = mockMvc.perform(post("/oauth/authorize-screen")
						.session(viewScreen(token))
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "deny"))
				.andExpect(status().is3xxRedirection())
				.andReturn();

		String location = result.getResponse().getHeader("Location");
		String returnToken = location.substring(location.indexOf("handoff=") + "handoff=".length());
		SignedHandoff.Return ret = codec.decodeReturn(returnToken);

		assertThat(ret.consent()).isEqualTo(SignedHandoff.Return.CONSENT_DENY);
		assertThat(ret.approvedScope()).isNull();
		assertThat(ret.selectedUsagePointIds()).isEmpty();
	}

	/** #457: the correlation id is the grant's key at the DC, so a decision logs it at DEBUG only. */
	@ParameterizedTest
	@ValueSource(strings = {"allow", "deny"})
	void a_decision_logs_the_correlation_id_at_debug_only(String decision) throws Exception {
		String correlationId = UUID.randomUUID().toString();
		String token = codec.encode(SignedHandoff.Outbound.of(
				correlationId, Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));

		mockMvc.perform(post("/oauth/authorize-screen")
						.session(viewScreen(token))
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", decision)
						.param("term", "P1Y")
						.param("selected_usage_point_ids", electricityUpId.toString()))
				.andExpect(status().is3xxRedirection());

		assertThat(logs.aboveDebug())
				.anyMatch(line -> line.contains(TP_CLIENT_ID) && line.contains("decision=" + decision))
				.noneMatch(line -> line.contains(correlationId));
		assertThat(logs.all()).anyMatch(line -> line.contains("correlation_id=" + correlationId));
	}

	@Test
	void POST_allow_with_no_selections_falls_back_to_deny() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-7", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15_54", "https://as.example.com/continue"));

		MvcResult result = mockMvc.perform(post("/oauth/authorize-screen")
						.session(viewScreen(token))
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("term", "P1Y"))
				.andExpect(status().is3xxRedirection())
				.andReturn();

		String location = result.getResponse().getHeader("Location");
		String returnToken = location.substring(location.indexOf("handoff=") + "handoff=".length());
		SignedHandoff.Return ret = codec.decodeReturn(returnToken);

		// Customer clicked Allow but checked nothing → effectively a deny.
		assertThat(ret.consent()).isEqualTo(SignedHandoff.Return.CONSENT_DENY);
		assertThat(ret.approvedScope()).isNull();
	}

	@Test
	void GET_then_POST_of_the_same_handoff_completes_once_and_rejects_a_second_submit() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-8", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));
		MockHttpSession session = viewScreen(token);

		// The browser posts back the very handoff the GET consumed: accepted once.
		mockMvc.perform(post("/oauth/authorize-screen")
						.session(session)
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("term", "P1Y")
						.param("selected_usage_point_ids", electricityUpId.toString()))
				.andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrlPattern("https://as.example.com/continue?handoff=*"));

		// A second submit of the same handoff is rejected.
		mockMvc.perform(post("/oauth/authorize-screen")
						.session(session)
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("term", "P1Y")
						.param("selected_usage_point_ids", electricityUpId.toString()))
				.andExpect(status().isBadRequest());
	}

	@Test
	void POST_of_a_handoff_this_session_never_viewed_returns_400() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-9", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));

		mockMvc.perform(post("/oauth/authorize-screen")
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("term", "P1Y")
						.param("selected_usage_point_ids", electricityUpId.toString()))
				.andExpect(status().isBadRequest());
	}

	@Test
	void POST_allow_without_a_term_returns_400_and_issues_no_handoff() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-10", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));

		mockMvc.perform(post("/oauth/authorize-screen")
						.session(viewScreen(token))
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("selected_usage_point_ids", electricityUpId.toString()))
				.andExpect(status().isBadRequest());
	}

	@Test
	void POST_allow_with_a_term_the_screen_did_not_offer_returns_400() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-11", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));

		mockMvc.perform(post("/oauth/authorize-screen")
						.session(viewScreen(token))
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("term", "P5Y")
						.param("selected_usage_point_ids", electricityUpId.toString()))
				.andExpect(status().isBadRequest());
	}

	@Test
	void POST_allow_returns_the_chosen_term_and_the_approved_scope_keeps_the_end_date_terms() throws Exception {
		long preferred = Instant.now().plusSeconds(200L * 86400).getEpochSecond();
		long min = Instant.now().plusSeconds(10L * 86400).getEpochSecond();
		String scope = "FB=4_5_15;PreferredAuthEndDate=" + preferred + ";MinAuthEndDate=" + min;
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-12", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, scope, "https://as.example.com/continue"));

		MvcResult result = mockMvc.perform(post("/oauth/authorize-screen")
						.session(viewScreen(token))
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("term", "until:" + preferred)
						.param("selected_usage_point_ids", electricityUpId.toString()))
				.andExpect(status().is3xxRedirection())
				.andReturn();

		String location = result.getResponse().getHeader("Location");
		SignedHandoff.Return ret = codec.decodeReturn(location.substring(location.indexOf("handoff=") + 8));

		assertThat(ret).extracting(SignedHandoff.Return::term, SignedHandoff.Return::approvedScope)
				.containsExactly("until:" + preferred, scope);
	}

	@Test
	void POST_allow_with_P1Y_returns_that_term() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-13", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));

		MvcResult result = mockMvc.perform(post("/oauth/authorize-screen")
						.session(viewScreen(token))
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("term", "P1Y")
						.param("selected_usage_point_ids", electricityUpId.toString()))
				.andExpect(status().is3xxRedirection())
				.andReturn();

		String location = result.getResponse().getHeader("Location");
		assertThat(codec.decodeReturn(location.substring(location.indexOf("handoff=") + 8)).term()).isEqualTo("P1Y");
	}

	@Test
	void POST_allow_accepts_a_warned_term_ending_before_the_minimum() throws Exception {
		// MinAuthEndDate two years out: P1Y ends before it and is shown with a warning, but stays allowed.
		long min = Instant.now().plusSeconds(730L * 86400).getEpochSecond();
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-15", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15;MinAuthEndDate=" + min, "https://as.example.com/continue"));

		MvcResult result = mockMvc.perform(post("/oauth/authorize-screen")
						.session(viewScreen(token))
						.with(csrf())
						.with(user(CUSTOMER_USERNAME).roles("USER"))
						.param("handoff", token)
						.param("decision", "allow")
						.param("term", "P1Y")
						.param("selected_usage_point_ids", electricityUpId.toString()))
				.andExpect(status().is3xxRedirection())
				.andReturn();

		String location = result.getResponse().getHeader("Location");
		assertThat(codec.decodeReturn(location.substring(location.indexOf("handoff=") + 8)))
				.extracting(SignedHandoff.Return::consent, SignedHandoff.Return::term)
				.containsExactly(SignedHandoff.Return.CONSENT_ALLOW, "P1Y");
	}

	@Test
	void GET_with_an_end_date_after_year_9999_returns_the_uniform_400_page() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-16", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15;PreferredAuthEndDate=99999999999999", "https://as.example.com/continue"));

		mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", token)
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isBadRequest())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("Bad Request")));
	}

	@Test
	void GET_renders_the_term_choice_with_the_default_selected() throws Exception {
		String token = codec.encode(SignedHandoff.Outbound.of(
				"corr-14", Instant.now(), Instant.now().plusSeconds(120), UUID.randomUUID().toString(),
				TP_CLIENT_ID, "FB=4_5_15", "https://as.example.com/continue"));

		mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", token)
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isOk())
				.andExpect(content().string(org.hamcrest.Matchers.containsString("How long may Test Third Party access your data?")))
				.andExpect(content().string(org.hamcrest.Matchers.containsString("value=\"P3M\"")))
				.andExpect(content().string(org.hamcrest.Matchers.matchesPattern("(?s).*value=\"P1Y\"[^>]*checked.*")));
	}

	/** Shows the Authorization Screen for {@code token} as the customer and returns the session it ran in. */
	private MockHttpSession viewScreen(String token) throws Exception {
		MvcResult result = mockMvc.perform(get("/oauth/authorize-screen")
						.param("handoff", token)
						.with(user(CUSTOMER_USERNAME).roles("USER")))
				.andExpect(status().isOk())
				.andReturn();
		return (MockHttpSession) result.getRequest().getSession(false);
	}
}
