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

import lombok.RequiredArgsConstructor;
import org.greenbuttonalliance.espi.common.domain.common.DateTimeInterval;
import org.greenbuttonalliance.espi.common.domain.common.ServiceCategory;
import org.greenbuttonalliance.espi.common.domain.usage.ApplicationInformationEntity;
import org.greenbuttonalliance.espi.common.domain.usage.UsagePointEntity;
import org.greenbuttonalliance.espi.common.domain.usage.enums.ServiceKind;
import org.greenbuttonalliance.espi.handoff.InvalidHandoffException;
import org.greenbuttonalliance.espi.common.repositories.usage.ApplicationInformationRepository;
import org.greenbuttonalliance.espi.common.repositories.usage.UsagePointRepository;
import org.greenbuttonalliance.espi.common.scope.EspiScope;
import org.greenbuttonalliance.espi.common.scope.FunctionBlock;
import org.greenbuttonalliance.espi.common.scope.HistoryPeriod;
import org.greenbuttonalliance.espi.handoff.HandoffTerm;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.Period;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Optional;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Pure business logic backing the Authorization Screen. Lives separately from
 * {@link AuthorizeScreenController} so the FB-subset validation, scope-narrowing, and view-model
 * construction can be unit-tested without spinning up Spring web context.
 *
 * <p>This service does NOT verify the signed handoff or consume the nonce &mdash; those are the
 * controller's responsibility (they're cross-cutting input verification, not authorization-screen
 * logic). The service starts from an already-verified {@code grantedScope} string.</p>
 */
@Service
@EnableConfigurationProperties(AuthorizationTermProperties.class)
@RequiredArgsConstructor
public class AuthorizeScreenService {

	private final ApplicationInformationRepository applicationInformationRepository;
	private final UsagePointRepository usagePointRepository;
	private final MessageSource messages;
	private final AuthorizationTermProperties termProperties;

	/** One term the screen could offer: its wire value, where it ends (null for no end) and its label. */
	private record Candidate(String value, Instant end, String labelKey, Object labelArg, boolean preferred) {}

	/**
	 * The terms the screen offers (#415): the configured periods, {@code no-end} when enabled, and
	 * {@code until:<preferred>} when the scope has a preferred end in the future. A past preferred
	 * date is ignored. No term lasting longer than espi.xsd's UInt32 duration
	 * ({@link DateTimeInterval#MAX_DURATION_SECONDS}) is offered: the AS would refuse it.
	 */
	private List<Candidate> candidates(EspiScope scope, Instant now) {
		Optional<Instant> preferred = usablePreferred(scope, now);
		List<Candidate> list = new ArrayList<>();
		for (Period period : termProperties.terms()) {
			Instant end = now.atZone(ZoneOffset.UTC).plus(period).toInstant();
			if (!withinMaxDuration(end, now)) {
				continue;
			}
			boolean isDefault = preferred.isEmpty() && period.equals(termProperties.defaultTerm());
			list.add(new Candidate(period.toString(), end, periodKey(period), periodAmount(period), isDefault));
		}
		if (termProperties.noEndTermEnabled()) {
			list.add(new Candidate(HandoffTerm.NO_END, null, "screen.term.no-end", null, false));
		}
		preferred.ifPresent(p -> list.add(new Candidate(
				new HandoffTerm.Until(p).wire(), p, "screen.term.until", p, true)));
		return list;
	}

	/**
	 * A preferred date in the future, no further out than espi.xsd's UInt32 duration; ignored (with the minimum)
	 * when the pair is inconsistent. One further out is ignored like a past one, and the default applies.
	 */
	private static Optional<Instant> usablePreferred(EspiScope scope, Instant now) {
		return scope.preferredAuthEndDate().filter(p -> p.isAfter(now)).filter(p -> withinMaxDuration(p, now))
				.filter(p -> !inconsistent(scope, now));
	}

	/** Whether a term from {@code now} to {@code end} lasts no longer than espi.xsd's UInt32 duration. */
	private static boolean withinMaxDuration(Instant end, Instant now) {
		return end.getEpochSecond() - now.getEpochSecond() <= DateTimeInterval.MAX_DURATION_SECONDS;
	}

	/** A minimum in the future; ignored (with the preferred date) when the pair is inconsistent. */
	private static Optional<Instant> usableMinimum(EspiScope scope, Instant now) {
		return scope.minAuthEndDate().filter(m -> m.isAfter(now)).filter(m -> !inconsistent(scope, now));
	}

	/** A minimum after a future preferred date: ignore both dates and let the default apply. */
	private static boolean inconsistent(EspiScope scope, Instant now) {
		Optional<Instant> preferred = scope.preferredAuthEndDate().filter(p -> p.isAfter(now));
		return preferred.isPresent() && scope.minAuthEndDate().filter(m -> m.isAfter(preferred.get())).isPresent();
	}

	private static String periodKey(Period period) {
		if (period.getDays() == 0 && period.toTotalMonths() % 12 == 0 && period.toTotalMonths() > 0) {
			return "screen.term.years";
		}
		return period.getDays() == 0 ? "screen.term.months"
				: period.toTotalMonths() == 0 ? "screen.term.days" : "screen.term.period";
	}

	private static Object periodAmount(Period period) {
		return switch (periodKey(period)) {
			case "screen.term.years" -> period.toTotalMonths() / 12;
			case "screen.term.months" -> period.toTotalMonths();
			case "screen.term.days" -> period.getDays();
			default -> period.toString();
		};
	}

	/**
	 * The options of the term radio group: each offered term, the preferred one (else the default)
	 * pre-selected, and a warning on each that ends before the Third Party's usable minimum end.
	 * {@code no-end} never warns.
	 */
	public List<AuthorizeScreenViewModel.TermOption> termOptions(EspiScope scope, Instant now, Locale locale,
																 String tpName) {
		Optional<Instant> minimum = usableMinimum(scope, now);
		DateTimeFormatter dates = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
				.withLocale(locale).withZone(ZoneOffset.UTC);
		return candidates(scope, now).stream().map(c -> {
			Object arg = c.labelArg() instanceof Instant i ? dates.format(i) : c.labelArg();
			String label = messages.getMessage(c.labelKey(), arg == null ? null : new Object[] {arg},
					c.labelKey(), locale);
			String warning = minimum.isPresent() && c.end() != null && c.end().isBefore(minimum.get())
					? messages.getMessage("screen.term.warning",
							new Object[] {tpName, dates.format(minimum.get())}, "screen.term.warning", locale)
					: null;
			return new AuthorizeScreenViewModel.TermOption(c.value(), label, c.preferred(), warning);
		}).toList();
	}

	/** The term for a posted value, empty unless it is one the screen offers for this scope now. */
	public Optional<HandoffTerm> offeredTerm(String value, EspiScope scope, Instant now) {
		if (value == null) {
			return Optional.empty();
		}
		return candidates(scope, now).stream()
				.filter(c -> c.value().equals(value))
				.findFirst()
				.map(c -> HandoffTerm.parse(c.value()));
	}

	/**
	 * Validate the requesting third party and that the granted scope is a subset of what the third
	 * party registered. Throws {@link InvalidHandoffException} on any failure &mdash; the
	 * controller catches that and renders the uniform 400 error page.
	 *
	 * @param clientId       client_id from the verified outbound handoff
	 * @param grantedScope   scope from the verified outbound handoff
	 * @return the resolved {@link ApplicationInformationEntity}
	 * @throws InvalidHandoffException if the client_id is unknown or the granted scope's FB set
	 *                                 is not a subset of any combination of the third party's
	 *                                 registered scopes (defense in depth: AS is supposed to
	 *                                 enforce this at {@code /authorize}, DC re-verifies)
	 */
	public ApplicationInformationEntity validateClientAndScope(String clientId, String grantedScope) {
		ApplicationInformationEntity application = applicationInformationRepository
				.findByClientId(clientId)
				.orElseThrow(() -> new InvalidHandoffException("unknown client_id"));

		Set<Integer> requestedFbs = parseScope(grantedScope).functionBlocks();
		Set<Integer> registeredFbs = registeredFbSet(application);
		if (!registeredFbs.containsAll(requestedFbs)) {
			throw new InvalidHandoffException(
					"scope contains FB(s) not registered by client_id " + clientId + ": "
							+ requestedFbs.stream().filter(fb -> !registeredFbs.contains(fb)).toList());
		}
		return application;
	}

	/** Build the view model for the GET render. Customer authentication is assumed already done. */
	public AuthorizeScreenViewModel buildViewModel(ApplicationInformationEntity application,
												   String grantedScope,
												   UUID retailCustomerId,
												   String handoffToken,
												   Locale locale,
												   Instant now) {
		EspiScope scope = parseScope(grantedScope);

		List<UsagePointEntity> customerUsagePoints =
				usagePointRepository.findAllByRetailCustomerId(retailCustomerId);

		List<AuthorizeScreenViewModel.CommoditySection> commoditySections =
				buildCommoditySections(scope, customerUsagePoints, locale);

		List<AuthorizeScreenViewModel.PiiOption> piiOptions = buildPiiOptions(scope, locale);

		List<String> implicitBaseLabels = scope.functionBlocks().stream()
				.filter(FunctionBlock::isImplicitBase)
				.sorted()
				.map(fb -> i18n("fb." + leftPad(fb) + ".label", locale))
				.toList();

		return new AuthorizeScreenViewModel(
				resolveTpDisplayName(application),
				commoditySections,
				piiOptions,
				implicitBaseLabels,
				commoditySections.isEmpty() ? null : historyNote(scope, locale),
				handoffToken,
				termOptions(scope, now, locale, resolveTpDisplayName(application)));
	}

	/**
	 * How far back the energy data goes, for the customer: the scope's {@code HistoryLength}, which
	 * is in seconds (REQ.21.6.1.2.1), in months, years or days ({@link HistoryPeriod}, #284). No
	 * {@code HistoryLength} means no limit, as {@code SubscriptionAccess} enforces it.
	 */
	private String historyNote(EspiScope scope, Locale locale) {
		if (scope.historyLength() == null) {
			return i18n("screen.history.unlimited", locale);
		}
		HistoryPeriod period = HistoryPeriod.ofSeconds(scope.historyLength());
		String key = "screen.history." + period.unit().name().toLowerCase(Locale.ROOT);
		return messages.getMessage(key, new Object[] {period.amount(), period.days()}, key, locale);
	}

	/**
	 * Compute the effective approved scope from the customer's checkbox decisions. The original
	 * granted scope is narrowed by:
	 * <ul>
	 *   <li>Commodity FBs: kept if at least one usage point of that commodity was selected.
	 *       Commodities the customer rejected entirely (no usage points checked) are dropped.</li>
	 *   <li>Energy data-shape FBs: kept if any commodity FB remains (data-shape modifiers only
	 *       matter alongside energy data).</li>
	 *   <li>Customer/PII FBs: kept only if the customer explicitly opted in.</li>
	 *   <li>Implicit base FBs (1, 4, 51): kept iff requested and still relevant after the above
	 *       narrowing (energy bases iff any commodity remains; customer base iff any PII remains).
	 *       A base FB the Third Party did not request is never added: the customer may narrow
	 *       the requested scope but not widen it (#211).</li>
	 *   <li>Other terms (IntervalDuration, BlockDuration, HistoryLength): preserved.</li>
	 * </ul>
	 *
	 * @return the narrowed scope string, or {@code null} if the customer denied everything
	 *         (no usage points selected AND no PII opt-ins)
	 */
	public String computeApprovedScope(String originalScope,
									   Set<UUID> selectedUsagePointIds,
									   Set<Integer> approvedPiiFbs,
									   List<UsagePointEntity> customerUsagePoints) {
		EspiScope scope = parseScope(originalScope);

		// Which commodities are still represented by at least one selected usage point?
		Set<ServiceKind> grantedKinds = EnumSet.noneOf(ServiceKind.class);
		customerUsagePoints.stream()
				.filter(up -> selectedUsagePointIds.contains(up.getId()))
				.map(up -> toServiceKind(up.getServiceCategory()))
				.filter(k -> k != null)
				.forEach(grantedKinds::add);

		Set<Integer> keptFbs = new TreeSet<>();
		for (Integer fb : scope.functionBlocks()) {
			if (FunctionBlock.isCommodityProfile(fb)) {
				// Keep the commodity profile only if its commodity has at least one selected up.
				// Special case FB 29 (Temperature): no XSD ServiceKind, can't pair to a UsagePoint
				// via standard mapping — drop unless explicitly granted via PII analogue (out of
				// scope here; FB 29 is a known standard gap).
				FunctionBlock.byId(fb).ifPresent(f -> {
					if (f.getServiceKind().map(grantedKinds::contains).orElse(false)) {
						keptFbs.add(fb);
					}
				});
			}
			else if (FunctionBlock.isPiiSelectable(fb)) {
				if (approvedPiiFbs.contains(fb)) {
					keptFbs.add(fb);
				}
			}
			else if (FunctionBlock.isDataShapeModifier(fb)) {
				// Data-shape modifiers only matter if some commodity is being granted.
				if (!grantedKinds.isEmpty()) {
					keptFbs.add(fb);
				}
			}
			else if (FunctionBlock.isImplicitBase(fb)) {
				// A requested base FB stays only while what it is the base of stays (#211).
				boolean relevant = (fb == 51)
						? scope.functionBlocks().stream().anyMatch(
								f -> FunctionBlock.isPiiSelectable(f) && approvedPiiFbs.contains(f))
						: !grantedKinds.isEmpty();
				if (relevant) {
					keptFbs.add(fb);
				}
			}
			else {
				// Unknown / non-screen-aware FB: preserve as-is (defensive — the AS will further
				// reject anything truly invalid).
				keptFbs.add(fb);
			}
		}

		// The customer may only narrow the requested scope, never widen it (#211): no Function
		// Block the Third Party did not request is ever added, implicit bases included. The AS
		// rejects an approved scope that is not a narrowing of the requested one.
		boolean anyPii = keptFbs.stream().anyMatch(FunctionBlock::isPiiSelectable);
		if (grantedKinds.isEmpty() && !anyPii) {
			return null;
		}
		return rebuildScope(scope, keptFbs);
	}

	// --- helpers --------------------------------------------------------------------------

	private List<AuthorizeScreenViewModel.CommoditySection> buildCommoditySections(
			EspiScope scope, List<UsagePointEntity> customerUsagePoints, Locale locale) {

		Set<ServiceKind> requestedKinds = scope.commodityServiceKinds();
		if (requestedKinds.isEmpty()) {
			return List.of();
		}

		// Group profile FBs and data-shape FBs by category for the section labels.
		List<Integer> profileFbsSorted = scope.functionBlocks().stream()
				.filter(FunctionBlock::isCommodityProfile)
				.sorted().toList();
		List<String> dataShapeLabels = scope.functionBlocks().stream()
				.filter(FunctionBlock::isDataShapeModifier)
				.sorted()
				.map(fb -> i18n("fb." + leftPad(fb) + ".label", locale))
				.toList();

		List<AuthorizeScreenViewModel.CommoditySection> sections = new ArrayList<>(requestedKinds.size());
		for (ServiceKind kind : sortedKinds(requestedKinds)) {
			List<AuthorizeScreenViewModel.UsagePointChoice> ups = customerUsagePoints.stream()
					.filter(up -> kind == toServiceKind(up.getServiceCategory()))
					.sorted(Comparator.comparing(UsagePointEntity::getId))
					.map(up -> new AuthorizeScreenViewModel.UsagePointChoice(
							up.getId(),
							describeUsagePoint(up, locale)))
					.toList();

			List<String> profileLabelsForKind = profileFbsSorted.stream()
					.filter(fb -> FunctionBlock.byId(fb)
							.flatMap(FunctionBlock::getServiceKind)
							.map(k -> k == kind).orElse(false))
					.map(fb -> i18n("fb." + leftPad(fb) + ".label", locale))
					.toList();

			sections.add(new AuthorizeScreenViewModel.CommoditySection(
					i18n("commodity." + kind.name().toLowerCase(Locale.ROOT) + ".title", locale),
					kind,
					ups,
					profileLabelsForKind,
					dataShapeLabels));
		}
		return sections;
	}

	private List<AuthorizeScreenViewModel.PiiOption> buildPiiOptions(EspiScope scope, Locale locale) {
		return scope.functionBlocks().stream()
				.filter(FunctionBlock::isPiiSelectable)
				.sorted()
				.map(fb -> new AuthorizeScreenViewModel.PiiOption(
						fb,
						i18n("fb." + leftPad(fb) + ".label", locale),
						i18n("fb." + leftPad(fb) + ".description", locale)))
				.toList();
	}

	private Set<Integer> registeredFbSet(ApplicationInformationEntity application) {
		Set<Integer> fbs = new TreeSet<>();
		for (String registered : application.getScope()) {
			try {
				fbs.addAll(EspiScope.parse(registered).functionBlocks());
			}
			catch (IllegalArgumentException ignored) {
				// A malformed registered scope is a registration-time bug; conservatively skip it.
			}
		}
		return fbs;
	}

	/** {@code client_name} is the name presented to the end user (RFC 7591); the description is not a name. */
	private String resolveTpDisplayName(ApplicationInformationEntity application) {
		String name = application.getClientName();
		if (name != null && !name.isBlank()) return name;
		return application.getClientId();
	}

	private String describeUsagePoint(UsagePointEntity up, Locale locale) {
		// Sandbox-friendly: kind + short id. Production utilities would override the template
		// or supply a localized description from their CRM.
		String kindLabel = up.getServiceCategory() != null
				? i18n("commodity." + up.getServiceCategory().name().toLowerCase(Locale.ROOT) + ".title", locale)
				: "Unknown";
		String shortId = up.getId() != null ? up.getId().toString().substring(0, 8) : "?";
		return kindLabel + " (" + shortId + ")";
	}

	private static EspiScope parseScope(String raw) {
		try {
			return EspiScope.parse(raw);
		}
		catch (IllegalArgumentException e) {
			throw new InvalidHandoffException("unparseable scope", e);
		}
	}

	private static String rebuildScope(EspiScope original, Set<Integer> keptFbs) {
		StringBuilder sb = new StringBuilder();
		sb.append("FB=").append(keptFbs.stream().map(String::valueOf).collect(Collectors.joining("_")));
		if (original.intervalDuration() != null) {
			sb.append(";IntervalDuration=").append(original.intervalDuration());
		}
		if (original.blockDuration() != null) {
			sb.append(";BlockDuration=").append(original.blockDuration());
		}
		if (original.historyLength() != null) {
			sb.append(";HistoryLength=").append(original.historyLength());
		}
		original.additionalParameters().forEach((k, v) -> {
			sb.append(';').append(k);
			if (!v.isEmpty()) sb.append('=').append(v);
		});
		return sb.toString();
	}

	private static ServiceKind toServiceKind(ServiceCategory category) {
		return ServiceKind.of(category).orElse(null);
	}

	private static List<ServiceKind> sortedKinds(Set<ServiceKind> kinds) {
		return kinds.stream().sorted(Comparator.comparingInt(ServiceKind::getValue)).toList();
	}

	private String i18n(String key, Locale locale) {
		return messages.getMessage(key, null, key, locale);
	}

	private static String leftPad(int fbId) {
		return fbId < 10 ? "0" + fbId : String.valueOf(fbId);
	}
}
