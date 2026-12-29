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

package org.greenbuttonalliance.espi.common.scope;

import org.greenbuttonalliance.espi.common.domain.usage.enums.ServiceKind;

import java.time.Instant;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Immutable value object for one parsed NAESB ESPI 4.0 OAuth scope string.
 *
 * <p>ESPI scope grammar is a {@code ;}-delimited list of {@code key=value} terms, e.g.
 * {@code FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000}. The {@code FB}
 * term carries a {@code _}-delimited set of Function Block ids.</p>
 *
 * <p>{@code IntervalDuration} and {@code HistoryLength} are both in seconds (REQ.21.6.1.2.1,
 * REQ.21.4.2.1.3.3). {@code HistoryLength} is the most history the Data Custodian makes available, so
 * {@code 34128000} is 395 days (about 13 months) and {@code 31536000} is 365 days. It is not a month or
 * day count: {@code HistoryLength=13} means 13 seconds.</p>
 *
 * <p>{@code PreferredAuthEndDate} and {@code MinAuthEndDate} are {@code timeType} terms, Int64UTC epoch
 * seconds (REQ.21.6.1.2.1). They are validated (a non-negative {@code long}) and kept in
 * {@link #additionalParameters()} under their canonical key; read them with {@link #preferredAuthEndDate()}
 * and {@link #minAuthEndDate()}.</p>
 *
 * <p>The parser is intentionally <strong>FB-agnostic</strong>: it carries whatever FB ids appear
 * in the string (including spec-deprecated or future ids) without consulting the catalog. Semantic
 * questions &mdash; category, commodity {@link ServiceKind} &mdash; are answered on demand via
 * {@link FunctionBlock}. Unrecognized non-{@code FB} terms are preserved in
 * {@link #additionalParameters()} so no information is lost.</p>
 *
 * <p>This object holds <em>no</em> OAuth, HTTP, persistence, or resource knowledge. It is the shared
 * foundation for grant&rarr;subscription candidate resolution and resource-server enforcement (#122).</p>
 *
 * @param raw                  the original scope string as parsed
 * @param functionBlocks       FB ids from the {@code FB=} term, sorted ascending and immutable
 * @param intervalDuration     {@code IntervalDuration} term in seconds, or {@code null} if absent
 * @param blockDuration        {@code BlockDuration} term (e.g. {@code monthly}), or {@code null} if absent
 * @param historyLength        {@code HistoryLength} term in seconds, or {@code null} if absent
 * @param additionalParameters any other {@code key=value} terms (and bare tokens, with empty value),
 *                             insertion-ordered and immutable
 * @see FunctionBlock
 * @see FunctionBlockCategory
 */
public record EspiScope(
		String raw,
		Set<Integer> functionBlocks,
		Integer intervalDuration,
		String blockDuration,
		Integer historyLength,
		Map<String, String> additionalParameters
) {

	/** Canonical key of the {@code PreferredAuthEndDate} term (REQ.21.6.1.2.1, epoch seconds). */
	public static final String PREFERRED_AUTH_END_DATE = "PreferredAuthEndDate";

	/** Canonical key of the {@code MinAuthEndDate} term (REQ.21.6.1.2.1, epoch seconds). */
	public static final String MIN_AUTH_END_DATE = "MinAuthEndDate";

	/** Canonical constructor; defensively copies collections into sorted/insertion-ordered immutable views. */
	public EspiScope {
		functionBlocks = functionBlocks == null
				? Collections.emptySortedSet()
				: Collections.unmodifiableSortedSet(new TreeSet<>(functionBlocks));
		additionalParameters = additionalParameters == null
				? Collections.emptyMap()
				: Collections.unmodifiableMap(new LinkedHashMap<>(additionalParameters));
	}

	/**
	 * Parse an ESPI scope string into an {@code EspiScope}.
	 *
	 * <p>Tolerant of surrounding whitespace, stray/empty {@code ;} segments, and mixed-case term
	 * keys. The recognized keys ({@code FB}, {@code IntervalDuration}, {@code BlockDuration},
	 * {@code HistoryLength}) are matched case-insensitively; every other {@code key=value} term is
	 * preserved in {@link #additionalParameters()}, and a bare token with no {@code =} is preserved
	 * with an empty value.</p>
	 *
	 * @param scope the scope string (e.g. {@code FB=4_5_15;IntervalDuration=3600})
	 * @return the parsed value object
	 * @throws IllegalArgumentException if {@code scope} is null/blank, or an {@code FB},
	 *                                  {@code IntervalDuration}, or {@code HistoryLength} value is
	 *                                  not an integer, or {@code HistoryLength} is not positive (it is
	 *                                  a number of seconds of history, REQ.21.6.1.2.1), or a
	 *                                  {@code PreferredAuthEndDate} or {@code MinAuthEndDate} value is not
	 *                                  a non-negative {@code long} of epoch seconds
	 */
	public static EspiScope parse(String scope) {
		if (scope == null || scope.isBlank()) {
			throw new IllegalArgumentException("ESPI scope must not be null or blank");
		}

		Set<Integer> fbs = new TreeSet<>();
		Integer intervalDuration = null;
		String blockDuration = null;
		Integer historyLength = null;
		Map<String, String> extras = new LinkedHashMap<>();

		for (String segment : scope.split(";")) {
			String term = segment.trim();
			if (term.isEmpty()) {
				continue;
			}
			int eq = term.indexOf('=');
			if (eq < 0) {
				extras.put(term, "");
				continue;
			}
			String key = term.substring(0, eq).trim();
			String value = term.substring(eq + 1).trim();
			switch (key.toLowerCase(Locale.ROOT)) {
				case "fb" -> {
					for (String token : value.split("_")) {
						String fb = token.trim();
						if (!fb.isEmpty()) {
							fbs.add(parseIntTerm(key, fb));
						}
					}
				}
				case "intervalduration" -> intervalDuration = parseIntTerm(key, value);
				case "historylength" -> historyLength = parsePositiveIntTerm(key, value);
				case "blockduration" -> blockDuration = value;
				case "preferredauthenddate" -> extras.put(PREFERRED_AUTH_END_DATE, epochSecondsTerm(key, value));
				case "minauthenddate" -> extras.put(MIN_AUTH_END_DATE, epochSecondsTerm(key, value));
				default -> extras.put(key, value);
			}
		}

		return new EspiScope(scope, fbs, intervalDuration, blockDuration, historyLength, extras);
	}

	/**
	 * The last second of year 9999 (9999-12-31T23:59:59Z): the latest end date a Third Party may ask for, the
	 * same bound as the Authorization Server's grant term and the back-channel's {@code authorized_period}.
	 */
	public static final long MAX_AUTH_END_EPOCH_SECOND = 253_402_300_799L;

	/**
	 * Validates a {@code timeType} (Int64UTC epoch seconds) term, from 0 to {@link #MAX_AUTH_END_EPOCH_SECOND},
	 * and returns it as sent (already trimmed), so the approved scope rebuilt from the parsed terms repeats the
	 * Third Party's value exactly ({@code +5} stays {@code +5}; the typed accessors parse it). The message names
	 * only the key.
	 */
	private static String epochSecondsTerm(String key, String value) {
		long seconds;
		try {
			seconds = Long.parseLong(value);
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(
					"ESPI scope term '" + key + "' expected epoch seconds but was not a number", e);
		}
		if (seconds < 0) {
			throw new IllegalArgumentException(
					"ESPI scope term '" + key + "' must not be negative epoch seconds");
		}
		if (seconds > MAX_AUTH_END_EPOCH_SECOND) {
			throw new IllegalArgumentException(
					"ESPI scope term '" + key + "' must not be later than the end of year 9999");
		}
		// Stored exactly as sent (trimmed), so a rebuilt approved scope matches the request byte for byte.
		return value;
	}

	/**
	 * @return the {@code PreferredAuthEndDate} term (the end the Third Party asks for), or empty if absent
	 */
	public Optional<Instant> preferredAuthEndDate() {
		return epochTerm(PREFERRED_AUTH_END_DATE);
	}

	/**
	 * @return the {@code MinAuthEndDate} term (the earliest end the Third Party accepts), or empty if absent
	 */
	public Optional<Instant> minAuthEndDate() {
		return epochTerm(MIN_AUTH_END_DATE);
	}

	private Optional<Instant> epochTerm(String canonicalKey) {
		return Optional.ofNullable(additionalParameters.get(canonicalKey))
				.map(value -> Instant.ofEpochSecond(Long.parseLong(value)));
	}

	private static int parseIntTerm(String key, String value) {
		try {
			return Integer.parseInt(value);
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(
					"ESPI scope term '" + key + "' expected an integer but was '" + value + "'", e);
		}
	}

	private static int parsePositiveIntTerm(String key, String value) {
		int parsed = parseIntTerm(key, value);
		if (parsed <= 0) {
			throw new IllegalArgumentException(
					"ESPI scope term '" + key + "' must be a positive number of seconds but was '" + value + "'");
		}
		return parsed;
	}

	/** @return whether the given FB id is present in this scope. */
	public boolean containsFunctionBlock(int functionBlock) {
		return functionBlocks.contains(functionBlock);
	}

	/**
	 * @param category the category to filter by
	 * @return the FB ids in this scope that belong to {@code category}, sorted and immutable
	 */
	public Set<Integer> functionBlocksIn(FunctionBlockCategory category) {
		TreeSet<Integer> result = new TreeSet<>();
		for (int fb : functionBlocks) {
			if (FunctionBlock.categoryOf(fb) == category) {
				result.add(fb);
			}
		}
		return Collections.unmodifiableSortedSet(result);
	}

	/**
	 * @return the distinct {@link ServiceKind}s selected by the commodity FBs in this scope.
	 *         Commodity FBs with no XSD-defined kind (FB 29 / Temperature) contribute none.
	 */
	public Set<ServiceKind> commodityServiceKinds() {
		Set<ServiceKind> kinds = EnumSet.noneOf(ServiceKind.class);
		for (int fb : functionBlocks) {
			FunctionBlock.serviceKindOf(fb).ifPresent(kinds::add);
		}
		return Collections.unmodifiableSet(kinds);
	}

	/** @return whether this scope grants any customer/PII FB (54-62, 71). */
	public boolean includesCustomerPii() {
		return !functionBlocksIn(FunctionBlockCategory.CUSTOMER_PII).isEmpty();
	}

	/**
	 * Whether this scope indicates the Data Custodian's RetailCustomer resource, i.e. contains
	 * {@link FunctionBlock#FB_51} (Common, Retail Customer).
	 *
	 * <p>Per REQ.21.6.1.2 the token response's {@code customerResourceURI} is required only when the
	 * DC supports the RetailCustomer resource "as indicated by inclusion of FB_51" in the scope's
	 * FB terms. This is therefore the trigger for the customer subscription and its
	 * {@code customerResourceURI} &mdash; distinct from {@link #includesCustomerPii()}, which reports
	 * the individual PII resource FBs (54&ndash;62) that gate access to specific customer resources.</p>
	 *
	 * @return {@code true} iff FB 51 is present
	 */
	public boolean includesRetailCustomerResource() {
		return containsFunctionBlock(FunctionBlock.FB_51.getId());
	}

	/** @return whether this scope grants any energy data-shape FB (12, 15, 16, 17, 27, 28). */
	public boolean includesEnergyData() {
		return !functionBlocksIn(FunctionBlockCategory.ENERGY_DATA_SHAPE).isEmpty();
	}
}
