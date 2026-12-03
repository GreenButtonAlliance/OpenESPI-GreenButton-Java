/*
 * Copyright 2025 Green Button Alliance, Inc.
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

import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The one place that says which ESPI Function Blocks a token needs for each {@link EspiResource} (#187).
 *
 * <p>The Data Custodian's endpoint gates and its row and link decisions are built from this policy, so
 * the rule that guards a GET and the rule that decides what a feed holds cannot drift apart.</p>
 *
 * <p>Plain Java, a predicate over the granted FB ids. The DataCustodian admin override is applied by each
 * caller around the policy, not inside it.</p>
 *
 * <ul>
 *   <li><b>Usage data</b> (UsagePoint, MeterReading, ReadingType, IntervalBlock, LocalTimeParameters):
 *       FB_4 Interval Metering and a commodity FB ({@link #usageData}).</li>
 *   <li><b>Summaries</b>: a usage summary FB (15, 16, 27, 28); FB_17 for power quality.</li>
 *   <li><b>{@code Batch/Subscription}</b>: FB_4 and a commodity FB with a service kind
 *       ({@link #usageSubscription}); FB_29 (temperature) has none.</li>
 *   <li><b>Customer resources and Statement</b>: FB_51 Common (Retail Customer) and the resource's own FB.
 *       REQ.21 v4.1 p. 161-162 ties the Retail Customer resources and {@code customerResourceUri} to FB_51
 *       in the scope; no rule requires FB_53 (owner ruling 2026-12-02).</li>
 *   <li><b>{@code Batch/RetailCustomer}</b>: FB_51 alone ({@link #customerSubscription}); the feed holds
 *       only the resources whose own FB is granted.</li>
 * </ul>
 */
public final class ResourceFbPolicy {

	/** FB_4 Interval Metering. */
	private static final int FB_INTERVAL_METERING = 4;
	private static final Set<Integer> COMMODITY_FBS = fbIds(fb -> fb.getCategory() == FunctionBlockCategory.COMMODITY);
	private static final Set<Integer> SERVICE_COMMODITY_FBS = fbIds(fb ->
			fb.getCategory() == FunctionBlockCategory.COMMODITY && fb.getServiceKind().isPresent());
	private static final Set<Integer> USAGE_SUMMARY_FBS = Set.of(15, 16, 27, 28);
	private static final Set<Integer> POWER_QUALITY_FBS = Set.of(17);

	/** FB_51 Common (Retail Customer). */
	private static final int FB_CUSTOMER_BASE = 51;
	private static final int FB_CUSTOMER = 54;
	private static final int FB_CUSTOMER_ACCOUNT = 56;
	private static final int FB_CUSTOMER_AGREEMENT = 57;
	private static final int FB_SERVICE_LOCATION = 58;
	private static final int FB_SERVICE_SUPPLIER = 59;
	private static final int FB_METER = 60;
	private static final int FB_END_DEVICE = 61;
	private static final int FB_PROGRAM_DATE_ID_MAPPINGS = 62;
	private static final int FB_STATEMENT = 71;

	/**
	 * @param resource   the resource asked for
	 * @param grantedFbs the FB ids the token carries
	 * @return whether those FBs open the resource
	 */
	public boolean isAuthorized(EspiResource resource, Set<Integer> grantedFbs) {
		if (resource == null || grantedFbs == null) {
			return false;
		}
		return switch (resource) {
			case USAGE_POINT, METER_READING, READING_TYPE, INTERVAL_BLOCK, LOCAL_TIME_PARAMETERS -> usageData(grantedFbs);
			case USAGE_SUMMARY -> intersects(grantedFbs, USAGE_SUMMARY_FBS);
			case ELECTRIC_POWER_QUALITY_SUMMARY -> intersects(grantedFbs, POWER_QUALITY_FBS);
			case PROGRAM_ID_MAPPINGS -> false;
			case CUSTOMER -> customer(grantedFbs, FB_CUSTOMER);
			case CUSTOMER_ACCOUNT -> customer(grantedFbs, FB_CUSTOMER_ACCOUNT);
			case CUSTOMER_AGREEMENT -> customer(grantedFbs, FB_CUSTOMER_AGREEMENT);
			case SERVICE_LOCATION -> customer(grantedFbs, FB_SERVICE_LOCATION);
			case SERVICE_SUPPLIER -> customer(grantedFbs, FB_SERVICE_SUPPLIER);
			case METER -> customer(grantedFbs, FB_METER);
			case END_DEVICE -> customer(grantedFbs, FB_END_DEVICE);
			case PROGRAM_DATE_ID_MAPPINGS -> customer(grantedFbs, FB_PROGRAM_DATE_ID_MAPPINGS);
			case STATEMENT -> customer(grantedFbs, FB_STATEMENT);
		};
	}

	/** @return whether the FBs open usage data: FB_4 and any commodity FB, FB_29 included */
	public boolean usageData(Set<Integer> grantedFbs) {
		return grantedFbs != null && grantedFbs.contains(FB_INTERVAL_METERING) && intersects(grantedFbs, COMMODITY_FBS);
	}

	/**
	 * @return whether the FBs open {@code Batch/Subscription/{id}}: FB_4 and a commodity FB with a service
	 *         kind (FB_5-FB_11), since the feed holds the UsagePoints of the granted service kinds
	 */
	public boolean usageSubscription(Set<Integer> grantedFbs) {
		return grantedFbs != null && grantedFbs.contains(FB_INTERVAL_METERING)
				&& intersects(grantedFbs, SERVICE_COMMODITY_FBS);
	}

	/** @return whether the FBs open {@code Batch/RetailCustomer/{retailCustomerId}}: FB_51 */
	public boolean customerSubscription(Set<Integer> grantedFbs) {
		return grantedFbs != null && grantedFbs.contains(FB_CUSTOMER_BASE);
	}

	/** @return the usage summary FBs: 15, 16, 27, 28 */
	public static Set<Integer> usageSummaryFbs() {
		return USAGE_SUMMARY_FBS;
	}

	/** @return the power quality FBs: 17 */
	public static Set<Integer> powerQualityFbs() {
		return POWER_QUALITY_FBS;
	}

	/** @return every commodity FB, FB_29 (temperature) included */
	public static Set<Integer> commodityFbs() {
		return COMMODITY_FBS;
	}

	/** @return the commodity FBs with a service kind (FB_5-FB_11) */
	public static Set<Integer> serviceCommodityFbs() {
		return SERVICE_COMMODITY_FBS;
	}

	/** @return FB_4 Interval Metering */
	public static int intervalMeteringFb() {
		return FB_INTERVAL_METERING;
	}

	private static boolean customer(Set<Integer> grantedFbs, int resourceFb) {
		return grantedFbs.contains(FB_CUSTOMER_BASE) && grantedFbs.contains(resourceFb);
	}

	private static boolean intersects(Set<Integer> grantedFbs, Set<Integer> required) {
		return required.stream().anyMatch(grantedFbs::contains);
	}

	private static Set<Integer> fbIds(Predicate<FunctionBlock> filter) {
		return Stream.of(FunctionBlock.values()).filter(filter).map(FunctionBlock::getId)
				.collect(Collectors.toUnmodifiableSet());
	}
}
