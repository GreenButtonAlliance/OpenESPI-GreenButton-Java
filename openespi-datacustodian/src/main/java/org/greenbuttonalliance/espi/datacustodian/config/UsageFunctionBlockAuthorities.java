/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.datacustodian.config;

import org.greenbuttonalliance.espi.common.domain.usage.enums.ServiceKind;
import org.greenbuttonalliance.espi.common.scope.FunctionBlock;
import org.greenbuttonalliance.espi.common.scope.ResourceFbPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The Function Block authorities ({@code FB_<n>}, from {@link EspiScopeOpaqueTokenIntrospector}) that grant
 * each kind of usage data. {@link SecurityConfiguration}'s URL rules and the {@code Batch/Subscription} feed
 * (#279), which holds several resource types behind one URL, read them here. The lists are derived from
 * {@link ResourceFbPolicy} (#187), so the rule is stated once.
 */
public final class UsageFunctionBlockAuthorities {

	/** Interval metering: the base for UsagePoint, MeterReading, ReadingType, IntervalBlock, LocalTimeParameters. */
	public static final String INTERVAL_METERING = "FB_" + ResourceFbPolicy.intervalMeteringFb();

	/** Usage summaries (the data-shape FBs). */
	public static final List<String> USAGE_SUMMARY = authorities(ResourceFbPolicy.usageSummaryFbs());

	/** Power-quality summary. */
	public static final List<String> POWER_QUALITY = authorities(ResourceFbPolicy.powerQualityFbs());

	/** Every commodity FB (electricity, gas, water, ...): at least one is needed with {@link #INTERVAL_METERING}. */
	public static final List<String> COMMODITY = authorities(ResourceFbPolicy.commodityFbs());

	/**
	 * The commodity FBs that cover a UsagePoint service category (FB_5 to FB_9 electricity, FB_10 gas, FB_11
	 * water): one is needed with {@link #INTERVAL_METERING} for {@code Batch/Subscription}. FB_29 (temperature,
	 * no service kind yet: #283) is not one of them.
	 */
	public static final List<String> SERVICE_COMMODITY = authorities(ResourceFbPolicy.serviceCommodityFbs());

	/**
	 * Every usage-data FB: interval metering, the commodities, the usage summaries and power quality. A scope
	 * with any of them is a usage scope whose {@code HistoryLength} limits usage data.
	 */
	public static final List<String> USAGE_DATA = Stream.of(
					List.of(INTERVAL_METERING), COMMODITY, USAGE_SUMMARY, POWER_QUALITY)
			.flatMap(List::stream)
			.toList();

	private UsageFunctionBlockAuthorities() {
	}

	/**
	 * The UsagePoint service kinds the token's commodity Function Blocks grant, from each FB's service kind:
	 * FB_5 to FB_9 grant ELECTRICITY, FB_10 GAS, FB_11 WATER. A commodity FB without a service kind (FB_29,
	 * temperature: #283) grants none, nor does interval metering (FB_4) alone. A UsagePoint's kind is
	 * {@link ServiceKind#of}, the mapping the consent screen uses.
	 */
	public static Set<ServiceKind> serviceKinds(Authentication authentication) {
		Set<ServiceKind> kinds = EnumSet.noneOf(ServiceKind.class);
		if (authentication == null) {
			return kinds;
		}
		for (GrantedAuthority granted : authentication.getAuthorities()) {
			String name = granted.getAuthority();
			if (name != null && SERVICE_COMMODITY.contains(name)) {
				FunctionBlock.serviceKindOf(Integer.parseInt(name.substring(3))).ifPresent(kinds::add);
			}
		}
		return kinds;
	}

	/**
	 * The same for a set of Function Block ids, such as a stored grant's parsed scope (#256): the token path above
	 * and a stored grant use one rule.
	 */
	public static Set<ServiceKind> serviceKinds(Set<Integer> functionBlocks) {
		Set<ServiceKind> kinds = EnumSet.noneOf(ServiceKind.class);
		for (Integer fb : functionBlocks) {
			if (fb != null && SERVICE_COMMODITY.contains("FB_" + fb)) {
				FunctionBlock.serviceKindOf(fb).ifPresent(kinds::add);
			}
		}
		return kinds;
	}

	private static List<String> authorities(Set<Integer> fbIds) {
		return fbIds.stream().sorted().map(id -> "FB_" + id).toList();
	}
}
