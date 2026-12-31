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
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.handoff.InvalidHandoffException;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.scope.EspiScope;
import org.greenbuttonalliance.espi.common.scope.FunctionBlock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.context.support.StaticMessageSource;

import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AuthorizeScreenService}: client-and-scope validation (defense-in-depth FB
 * subset check), view-model construction (commodity grouping), and scope-narrowing from customer
 * checkbox decisions.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuthorizeScreenServiceTest {

	private static final Locale LOCALE = Locale.ENGLISH;
	private static final UUID CUSTOMER_ID = UUID.fromString("89b48a80-4453-5af4-beec-f80e151886f9");
	private static final String CLIENT_ID = "test-tp";
	private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");

	@Mock private ApplicationInformationRepository applicationInformationRepository;
	@Mock private UsagePointRepository usagePointRepository;

	private MessageSource messages;
	private AuthorizeScreenService service;

	@BeforeEach
	void setUp() {
		messages = staticMessages();
		service = new AuthorizeScreenService(applicationInformationRepository, usagePointRepository, messages,
				AuthorizationTermProperties.defaults());
	}

	@Test
	void validateClientAndScope_passes_when_scope_is_subset_of_registered() {
		ApplicationInformationEntity app = appWithRegisteredScopes(
				"FB=4_5_15;IntervalDuration=3600",
				"FB=4_5_54");
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(app));

		assertThat(service.validateClientAndScope(CLIENT_ID, "FB=4_5")).isSameAs(app);
		assertThat(service.validateClientAndScope(CLIENT_ID, "FB=4_5_15")).isSameAs(app);
		assertThat(service.validateClientAndScope(CLIENT_ID, "FB=4_54")).isSameAs(app);
	}

	@Test
	void validateClientAndScope_rejects_unknown_client() {
		when(applicationInformationRepository.findByClientId("ghost")).thenReturn(Optional.empty());

		assertThatThrownBy(() -> service.validateClientAndScope("ghost", "FB=4_5_15"))
				.isInstanceOf(InvalidHandoffException.class)
				.hasMessageContaining("unknown client_id");
	}

	@Test
	void validateClientAndScope_rejects_scope_escalation() {
		ApplicationInformationEntity app = appWithRegisteredScopes("FB=4_5_15");
		when(applicationInformationRepository.findByClientId(CLIENT_ID)).thenReturn(Optional.of(app));

		assertThatThrownBy(() -> service.validateClientAndScope(CLIENT_ID, "FB=4_5_15_54"))
				.isInstanceOf(InvalidHandoffException.class)
				.hasMessageContaining("not registered");
	}

	@Test
	@DisplayName("#251: the screen names the Third Party by its client_name, never by its description")
	void buildViewModel_names_the_third_party_by_its_client_name() {
		AuthorizeScreenViewModel vm = service.buildViewModel(appWithRegisteredScopes("FB=4_5_15"), "FB=4_5_15",
				CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.tpName()).isEqualTo("Test Third Party");
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {"", "  "})
	@DisplayName("#251: without a client_name the screen shows the client_id")
	void buildViewModel_falls_back_to_the_client_id(String clientName) {
		ApplicationInformationEntity app = appWithRegisteredScopes("FB=4_5_15");
		app.setClientName(clientName);

		AuthorizeScreenViewModel vm = service.buildViewModel(app, "FB=4_5_15", CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.tpName()).isEqualTo(CLIENT_ID);
	}

	@Test
	void buildViewModel_groups_usage_points_by_requested_commodity_only() {
		ApplicationInformationEntity app = appWithRegisteredScopes("FB=4_5_15");
		UUID elec1 = UUID.randomUUID();
		UUID elec2 = UUID.randomUUID();
		UUID gas1 = UUID.randomUUID();
		when(usagePointRepository.findAllByRetailCustomerId(CUSTOMER_ID)).thenReturn(List.of(
				usagePoint(elec1, ServiceCategory.ELECTRICITY),
				usagePoint(elec2, ServiceCategory.ELECTRICITY),
				usagePoint(gas1, ServiceCategory.GAS)));

		AuthorizeScreenViewModel vm = service.buildViewModel(app, "FB=4_5_15", CUSTOMER_ID, "tok", LOCALE, NOW);

		// TP only requested electricity → only one commodity section
		assertThat(vm.commoditySections()).hasSize(1);
		AuthorizeScreenViewModel.CommoditySection sec = vm.commoditySections().get(0);
		assertThat(sec.usagePoints()).extracting(AuthorizeScreenViewModel.UsagePointChoice::id)
				.containsExactlyInAnyOrder(elec1, elec2);
		// Gas usage point is not exposed.
	}

	@Test
	void buildViewModel_emits_section_per_requested_commodity() {
		ApplicationInformationEntity app = appWithRegisteredScopes("FB=4_5_10_15");
		when(usagePointRepository.findAllByRetailCustomerId(CUSTOMER_ID)).thenReturn(List.of(
				usagePoint(UUID.randomUUID(), ServiceCategory.ELECTRICITY),
				usagePoint(UUID.randomUUID(), ServiceCategory.GAS)));

		AuthorizeScreenViewModel vm = service.buildViewModel(app, "FB=4_5_10_15", CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.commoditySections())
				.extracting(AuthorizeScreenViewModel.CommoditySection::kind)
				.containsExactlyInAnyOrder(
						org.greenbuttonalliance.espi.common.domain.usage.enums.ServiceKind.ELECTRICITY,
						org.greenbuttonalliance.espi.common.domain.usage.enums.ServiceKind.GAS);
	}

	@Test
	void buildViewModel_emits_pii_option_per_requested_pii_fb() {
		ApplicationInformationEntity app = appWithRegisteredScopes("FB=4_5_54_55_58");

		AuthorizeScreenViewModel vm = service.buildViewModel(app, "FB=4_5_54_55_58", CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.piiOptions())
				.extracting(AuthorizeScreenViewModel.PiiOption::fbId)
				.containsExactly(54, 55, 58);
	}

	@Test
	void buildViewModel_omits_pii_section_when_no_pii_scope() {
		ApplicationInformationEntity app = appWithRegisteredScopes("FB=4_5_15");

		AuthorizeScreenViewModel vm = service.buildViewModel(app, "FB=4_5_15", CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.piiOptions()).isEmpty();
	}

	@Test
	void buildViewModel_PII_only_grant_emits_no_commodity_sections() {
		ApplicationInformationEntity app = appWithRegisteredScopes("FB=4_54");

		AuthorizeScreenViewModel vm = service.buildViewModel(app, "FB=4_54", CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.commoditySections()).isEmpty();
		assertThat(vm.piiOptions()).extracting(AuthorizeScreenViewModel.PiiOption::fbId).containsExactly(54);
	}

	@ParameterizedTest(name = "HistoryLength={0}")
	@DisplayName("#284: HistoryLength seconds are shown to the customer in months, years or days")
	@CsvSource(delimiter = '|', value = {
			"34128000 | This application may receive energy data from up to the last 13 months (395 days).",
			"31536000 | This application may receive energy data from up to the last year (365 days).",
			"63072000 | This application may receive energy data from up to the last 2 years (730 days).",
			"2592000  | This application may receive energy data from up to the last 30 days.",
			"604800   | This application may receive energy data from up to the last 7 days.",
			"86400    | This application may receive energy data from up to the last day.",
			"13       | This application may receive energy data from up to the last 13 seconds."})
	void buildViewModel_shows_history_length_in_calendar_units(String historyLength, String expected) {
		AuthorizeScreenService realMessages = termService(AuthorizationTermProperties.defaults());
		String scope = "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=" + historyLength;

		AuthorizeScreenViewModel vm = realMessages.buildViewModel(appWithRegisteredScopes(scope), scope, CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.historyNote()).isEqualTo(expected);
	}

	@Test
	void buildViewModel_without_history_length_says_all_history() {
		AuthorizeScreenService realMessages = termService(AuthorizationTermProperties.defaults());

		AuthorizeScreenViewModel vm = realMessages.buildViewModel(appWithRegisteredScopes("FB=4_5_15"), "FB=4_5_15", CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.historyNote()).isEqualTo("This application may receive all of your available energy data history.");
	}

	@Test
	void buildViewModel_PII_only_grant_has_no_history_note() {
		String scope = "FB=4_51_54;HistoryLength=34128000";

		AuthorizeScreenViewModel vm = service.buildViewModel(appWithRegisteredScopes(scope), scope, CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.historyNote()).isNull();
	}

	@Test
	void computeApprovedScope_narrows_commodity_to_selected_kinds() {
		UUID elec = UUID.randomUUID();
		UUID gas = UUID.randomUUID();
		List<UsagePointEntity> ups = List.of(
				usagePoint(elec, ServiceCategory.ELECTRICITY),
				usagePoint(gas, ServiceCategory.GAS));

		// Original scope requested electricity + gas; customer kept electricity only.
		String approved = service.computeApprovedScope(
				"FB=4_5_10_15;IntervalDuration=3600",
				Set.of(elec),                // only electricity selected
				Set.of(),                    // no PII
				ups);

		// FB 4 kept (requested base, a commodity remains); FB 5 kept; FB 10 dropped (gas not
		// selected); FB 15 kept (data-shape modifier valid when commodity remains). FB 1 was not
		// requested, so it is not added (#211).
		assertThat(approved).isEqualTo("FB=4_5_15;IntervalDuration=3600");
	}

	@Test
	void computeApprovedScope_narrowed_keeps_signed_and_padded_end_dates_byte_for_byte() {
		// The AS compares the date terms as strings (#415): a rebuilt scope must repeat them exactly as sent.
		UUID elec = UUID.randomUUID();
		UUID gas = UUID.randomUUID();

		String approved = service.computeApprovedScope(
				"FB=4_5_10_15;IntervalDuration=3600;PreferredAuthEndDate=+0001830297600;MinAuthEndDate=01798761600",
				Set.of(elec), Set.of(),
				List.of(usagePoint(elec, ServiceCategory.ELECTRICITY), usagePoint(gas, ServiceCategory.GAS)));

		assertThat(approved).isEqualTo(
				"FB=4_5_15;IntervalDuration=3600;PreferredAuthEndDate=+0001830297600;MinAuthEndDate=01798761600");
	}

	@Test
	void computeApprovedScope_full_approval_returns_the_requested_scope_unchanged() {
		UUID elec = UUID.randomUUID();
		String requested = "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";

		assertThat(service.computeApprovedScope(requested, Set.of(elec), Set.of(),
				List.of(usagePoint(elec, ServiceCategory.ELECTRICITY))))
				.isEqualTo(requested);
	}

	@Test
	void requestedFb17IsOfferedAndApproved() {
		UUID elec = UUID.randomUUID();
		String requested = "FB=4_5_15_17;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";
		ApplicationInformationEntity app = appWithRegisteredScopes(requested);
		List<UsagePointEntity> ups = List.of(usagePoint(elec, ServiceCategory.ELECTRICITY));
		when(usagePointRepository.findAllByRetailCustomerId(CUSTOMER_ID)).thenReturn(ups);

		AuthorizeScreenViewModel vm = service.buildViewModel(app, requested, CUSTOMER_ID, "tok", LOCALE, NOW);

		assertThat(vm.commoditySections()).singleElement()
				.satisfies(sec -> assertThat(sec.usagePoints())
						.extracting(AuthorizeScreenViewModel.UsagePointChoice::id).containsExactly(elec));
		assertThat(service.computeApprovedScope(requested, Set.of(elec), Set.of(), ups)).isEqualTo(requested);
	}

	@Test
	void computeApprovedScope_PII_only_grant_keeps_only_approved_PII_fbs() {
		String approved = service.computeApprovedScope(
				"FB=4_54_55_58",
				Set.of(),
				Set.of(54, 58),              // customer approved 54 + 58, denied 55
				List.of());

		// FB 55 dropped (denied); FB 4 dropped (no energy in approved scope); FB 51 not requested,
		// so not added (#211).
		assertThat(EspiScope.parse(approved).functionBlocks()).containsExactly(54, 58);
	}

	@Test
	void computeApprovedScope_never_adds_a_function_block_the_third_party_did_not_request() {
		UUID elec = UUID.randomUUID();
		String approved = service.computeApprovedScope(
				"FB=5_54", Set.of(elec), Set.of(54),                            // request omits FB 1, 4, 51
				List.of(usagePoint(elec, ServiceCategory.ELECTRICITY)));

		assertThat(EspiScope.parse(approved).functionBlocks()).containsExactly(5, 54);
	}

	@Test
	void computeApprovedScope_keeps_each_requested_base_only_while_what_it_is_the_base_of_remains() {
		String approved = service.computeApprovedScope(
				"FB=1_4_5_51_54", Set.of(), Set.of(54), List.of());

		// No usage point selected: energy FBs 1, 4, 5 drop; PII 54 approved, so its base FB 51 stays.
		assertThat(EspiScope.parse(approved).functionBlocks()).containsExactly(51, 54);
	}

	@Test
	void computeApprovedScope_returns_null_when_customer_grants_nothing() {
		assertThat(service.computeApprovedScope("FB=4_5_15_54", Set.of(), Set.of(), List.of())).isNull();
	}

	// --- the grant's term (#415) ------------------------------------------------------------

	private AuthorizeScreenService termService(AuthorizationTermProperties props) {
		return new AuthorizeScreenService(applicationInformationRepository, usagePointRepository, projectMessages(), props);
	}

	private static long epoch(String instant) {
		return Instant.parse(instant).getEpochSecond();
	}

	@Test
	void termOptions_without_dates_offer_the_configured_periods_with_the_default_selected_and_no_warning() {
		List<AuthorizeScreenViewModel.TermOption> options = termService(AuthorizationTermProperties.defaults())
				.termOptions(EspiScope.parse("FB=4_5_15"), NOW, LOCALE, "Test Third Party");

		assertThat(options).extracting(AuthorizeScreenViewModel.TermOption::value)
				.containsExactly("P1M", "P3M", "P1Y", "P2Y");
		assertThat(options).filteredOn(AuthorizeScreenViewModel.TermOption::selected)
				.extracting(AuthorizeScreenViewModel.TermOption::value).containsExactly("P1Y");
		assertThat(options).extracting(AuthorizeScreenViewModel.TermOption::warning).containsOnlyNulls();
	}

	@Test
	void termOptions_list_and_select_the_preferred_end_date() {
		long preferred = epoch("2027-09-15T00:00:00Z");
		List<AuthorizeScreenViewModel.TermOption> options = termService(AuthorizationTermProperties.defaults())
				.termOptions(EspiScope.parse("FB=4_5_15;PreferredAuthEndDate=" + preferred), NOW, LOCALE, "Test Third Party");

		assertThat(options).extracting(AuthorizeScreenViewModel.TermOption::value)
				.containsExactly("P1M", "P3M", "P1Y", "P2Y", "until:" + preferred);
		assertThat(options).filteredOn(AuthorizeScreenViewModel.TermOption::selected)
				.extracting(AuthorizeScreenViewModel.TermOption::value).containsExactly("until:" + preferred);
	}

	@Test
	void termOptions_warn_on_each_option_ending_before_the_minimum() {
		long min = epoch("2027-02-28T00:00:00Z");   // two months out
		List<AuthorizeScreenViewModel.TermOption> options = termService(AuthorizationTermProperties.defaults())
				.termOptions(EspiScope.parse("FB=4_5_15;MinAuthEndDate=" + min), NOW, LOCALE, "Test Third Party");

		String date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(LOCALE)
				.withZone(ZoneOffset.UTC).format(Instant.ofEpochSecond(min));
		assertThat(options).extracting(AuthorizeScreenViewModel.TermOption::value,
						AuthorizeScreenViewModel.TermOption::warning)
				.containsExactly(
						org.assertj.core.api.Assertions.tuple("P1M",
								"Test Third Party says its service needs access until at least " + date + "."),
						org.assertj.core.api.Assertions.tuple("P3M", null),
						org.assertj.core.api.Assertions.tuple("P1Y", null),
						org.assertj.core.api.Assertions.tuple("P2Y", null));
	}

	@Test
	void termOptions_ignore_a_past_preferred_date_and_a_past_minimum() {
		List<AuthorizeScreenViewModel.TermOption> options = termService(AuthorizationTermProperties.defaults())
				.termOptions(EspiScope.parse("FB=4_5_15;PreferredAuthEndDate=" + epoch("2026-06-01T00:00:00Z")
						+ ";MinAuthEndDate=" + epoch("2026-07-01T00:00:00Z")), NOW, LOCALE, "Test Third Party");

		assertThat(options).extracting(AuthorizeScreenViewModel.TermOption::value)
				.containsExactly("P1M", "P3M", "P1Y", "P2Y");
		assertThat(options).filteredOn(AuthorizeScreenViewModel.TermOption::selected)
				.extracting(AuthorizeScreenViewModel.TermOption::value).containsExactly("P1Y");
		assertThat(options).extracting(AuthorizeScreenViewModel.TermOption::warning).containsOnlyNulls();
	}

	@Test
	void termOptions_ignore_a_minimum_after_the_preferred_date() {
		long preferred = epoch("2027-03-01T00:00:00Z");
		long min = epoch("2027-06-01T00:00:00Z");
		List<AuthorizeScreenViewModel.TermOption> options = termService(AuthorizationTermProperties.defaults())
				.termOptions(EspiScope.parse("FB=4_5_15;PreferredAuthEndDate=" + preferred
						+ ";MinAuthEndDate=" + min), NOW, LOCALE, "Test Third Party");

		assertThat(options).extracting(AuthorizeScreenViewModel.TermOption::value)
				.containsExactly("P1M", "P3M", "P1Y", "P2Y");
		assertThat(options).filteredOn(AuthorizeScreenViewModel.TermOption::selected)
				.extracting(AuthorizeScreenViewModel.TermOption::value).containsExactly("P1Y");
		assertThat(options).extracting(AuthorizeScreenViewModel.TermOption::warning).containsOnlyNulls();
	}

	@Test
	void termOptions_keep_a_future_minimum_when_the_preferred_date_is_past() {
		long min = epoch("2027-02-28T00:00:00Z");
		List<AuthorizeScreenViewModel.TermOption> options = termService(AuthorizationTermProperties.defaults())
				.termOptions(EspiScope.parse("FB=4_5_15;PreferredAuthEndDate=" + epoch("2026-06-01T00:00:00Z")
						+ ";MinAuthEndDate=" + min), NOW, LOCALE, "T");

		assertThat(options).filteredOn(o -> o.warning() != null)
				.extracting(AuthorizeScreenViewModel.TermOption::value).containsExactly("P1M");
	}

	@Test
	void termOptions_offer_no_end_only_when_enabled_and_never_warn_on_it() {
		long min = epoch("2030-01-01T00:00:00Z");
		EspiScope scope = EspiScope.parse("FB=4_5_15;MinAuthEndDate=" + min);

		assertThat(termService(AuthorizationTermProperties.defaults())
				.termOptions(scope, NOW, LOCALE, "T"))
				.extracting(AuthorizeScreenViewModel.TermOption::value).doesNotContain("no-end");
		assertThat(termService(new AuthorizationTermProperties(
				List.of(Period.ofMonths(1)), Period.ofMonths(1), true))
				.termOptions(scope, NOW, LOCALE, "T"))
				.filteredOn(o -> o.value().equals("no-end")).singleElement()
				.satisfies(o -> assertThat(o.warning()).isNull());
	}

	/** espi.xsd types the term's duration as UInt32 (#415): a preferred end further out is not offered. */
	@Test
	void termOptions_do_not_offer_or_select_a_preferred_end_beyond_the_uint32_duration() {
		AuthorizeScreenService svc = termService(AuthorizationTermProperties.defaults());
		EspiScope scope = EspiScope.parse("FB=4_5_15;PreferredAuthEndDate=253402300799");

		assertThat(svc.termOptions(scope, NOW, LOCALE, "T"))
				.extracting(AuthorizeScreenViewModel.TermOption::value, AuthorizeScreenViewModel.TermOption::selected)
				.containsExactly(org.assertj.core.api.Assertions.tuple("P1M", false),
						org.assertj.core.api.Assertions.tuple("P3M", false),
						org.assertj.core.api.Assertions.tuple("P1Y", true),
						org.assertj.core.api.Assertions.tuple("P2Y", false));
		assertThat(svc.offeredTerm("until:253402300799", scope, NOW)).isEmpty();
	}

	@Test
	void termOptions_offer_a_preferred_end_exactly_at_the_uint32_duration() {
		long preferred = NOW.getEpochSecond() + 4_294_967_295L;
		EspiScope scope = EspiScope.parse("FB=4_5_15;PreferredAuthEndDate=" + preferred);

		assertThat(termService(AuthorizationTermProperties.defaults()).offeredTerm("until:" + preferred, scope, NOW))
				.contains(new org.greenbuttonalliance.espi.handoff.HandoffTerm.Until(Instant.ofEpochSecond(preferred)));
	}

	@Test
	void termOptions_do_not_offer_a_configured_period_beyond_the_uint32_duration() {
		AuthorizeScreenService svc = termService(new AuthorizationTermProperties(
				List.of(Period.ofYears(1), Period.ofYears(200)), Period.ofYears(1), false));
		EspiScope scope = EspiScope.parse("FB=4_5_15");

		assertThat(svc.termOptions(scope, NOW, LOCALE, "T"))
				.extracting(AuthorizeScreenViewModel.TermOption::value).containsExactly("P1Y");
		assertThat(svc.offeredTerm("P200Y", scope, NOW)).isEmpty();
	}

	@Test
	void offeredTerm_accepts_only_what_the_screen_offers() {
		AuthorizeScreenService svc = termService(AuthorizationTermProperties.defaults());
		long preferred = epoch("2027-09-15T00:00:00Z");
		EspiScope scope = EspiScope.parse("FB=4_5_15;PreferredAuthEndDate=" + preferred);

		assertThat(svc.offeredTerm("P1Y", scope, NOW)).contains(new org.greenbuttonalliance.espi.handoff.HandoffTerm.Lasting(Period.ofYears(1)));
		assertThat(svc.offeredTerm("until:" + preferred, scope, NOW))
				.contains(new org.greenbuttonalliance.espi.handoff.HandoffTerm.Until(Instant.ofEpochSecond(preferred)));
		assertThat(svc.offeredTerm("P5Y", scope, NOW)).isEmpty();
		assertThat(svc.offeredTerm("no-end", scope, NOW)).isEmpty();
		assertThat(svc.offeredTerm("until:1", scope, NOW)).isEmpty();
		assertThat(svc.offeredTerm(null, scope, NOW)).isEmpty();
	}

	@Test
	void offeredTerm_accepts_a_warned_term_ending_before_the_minimum() {
		// The warning informs the customer; it never takes the option away (spec, Tests).
		EspiScope scope = EspiScope.parse("FB=4_5_15;MinAuthEndDate=" + epoch("2027-02-28T00:00:00Z"));

		assertThat(termService(AuthorizationTermProperties.defaults()).offeredTerm("P1M", scope, NOW))
				.contains(new org.greenbuttonalliance.espi.handoff.HandoffTerm.Lasting(Period.ofMonths(1)));
	}

	@Test
	void computeApprovedScope_keeps_PreferredAuthEndDate_and_MinAuthEndDate_exactly() {
		UUID elec = UUID.randomUUID();
		String requested = "FB=4_5_15;PreferredAuthEndDate=1819000000;MinAuthEndDate=1800000000";

		assertThat(service.computeApprovedScope(requested, Set.of(elec), Set.of(),
				List.of(usagePoint(elec, ServiceCategory.ELECTRICITY))))
				.isEqualTo(requested);
	}

	/** Every PII checkbox the consent screen can offer has a label and a description, never the raw key (FB_71, #369). */
	@Test
	void every_pii_selectable_function_block_has_consent_wording() {
		MessageSource project = projectMessages();
		assertThat(Arrays.stream(FunctionBlock.values()).map(FunctionBlock::getId).filter(FunctionBlock::isPiiSelectable))
				.contains(71)
				.allSatisfy(fb -> assertThat(List.of("label", "description"))
						// The key as AuthorizeScreenService builds it: ids below 10 padded to two digits (fb.05).
						.allSatisfy(part -> assertThat(project.getMessage(
								String.format(Locale.ROOT, "fb.%02d.%s", fb, part), null, "", Locale.ENGLISH))
								.as("fb.%02d.%s", fb, part).isNotBlank()));
	}

	// --- helpers --------------------------------------------------------------------------

	private static ApplicationInformationEntity appWithRegisteredScopes(String... scopes) {
		ApplicationInformationEntity app = new ApplicationInformationEntity();
		app.setClientId(CLIENT_ID);
		app.setClientName("Test Third Party");
		app.setThirdPartyApplicationDescription("Charts your hourly energy use");
		app.setScope(new java.util.HashSet<>(java.util.Arrays.asList(scopes)));
		return app;
	}

	private static UsagePointEntity usagePoint(UUID id, ServiceCategory category) {
		UsagePointEntity up = new UsagePointEntity();
		up.setId(id);
		up.setServiceCategory(category);
		return up;
	}

	/** The Data Custodian's own {@code messages.properties}, so the customer-facing wording itself is tested. */
	private static MessageSource projectMessages() {
		ResourceBundleMessageSource src = new ResourceBundleMessageSource();
		src.setBasename("messages");
		src.setDefaultEncoding("UTF-8");
		src.setFallbackToSystemLocale(false);
		return src;
	}

	private static MessageSource staticMessages() {
		StaticMessageSource src = new StaticMessageSource();
		src.setUseCodeAsDefaultMessage(true);
		return src;
	}
}
