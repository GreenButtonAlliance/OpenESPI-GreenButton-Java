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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Arrays;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Truth-table tests for {@link ResourceFbPolicy}: the Function Blocks each ESPI resource needs (#187).
 * The usage cases match the Data Custodian's gates on {@code main} ({@code FB_4} + a commodity FB for
 * usage data, {@code FB_15/16/27/28} for summaries, {@code FB_17} for power quality); the customer cases
 * follow the owner's 2026-12-02 ruling (FB_51 plus the resource's own FB, REQ.21 v4.1 p. 161-162).
 */
class ResourceFbPolicyTest {

	private final ResourceFbPolicy policy = new ResourceFbPolicy();

	// --- Usage data: FB_4 AND a commodity FB ----------------------------------------------------

	@ParameterizedTest
	@EnumSource(value = EspiResource.class,
			names = {"USAGE_POINT", "METER_READING", "READING_TYPE", "INTERVAL_BLOCK", "LOCAL_TIME_PARAMETERS"})
	void usageDataNeedsFb4AndACommodity(EspiResource resource) {
		assertThat(policy).returns(true, p -> p.isAuthorized(resource, Set.of(4, 5)))
				.returns(false, p -> p.isAuthorized(resource, Set.of(4)))
				.returns(false, p -> p.isAuthorized(resource, Set.of(5)))
				.returns(false, p -> p.isAuthorized(resource, Set.of()));
	}

	@Test
	void usageDataAcceptsAnyCommodity() {
		assertThat(policy).returns(true, p -> p.usageData(Set.of(4, 10)))
				.returns(true, p -> p.usageData(Set.of(4, 11)))
				.returns(false, p -> p.usageData(Set.of(4)))
				.returns(false, p -> p.usageData(Set.of(5)))
				.returns(false, p -> p.usageData(null));
	}

	@Test
	void temperatureCountsForUsageDataButNotForTheUsageSubscription() {
		assertThat(policy).returns(true, p -> p.usageData(Set.of(4, 29)))
				.returns(false, p -> p.usageSubscription(Set.of(4, 29)))
				.returns(true, p -> p.usageSubscription(Set.of(4, 5)))
				.returns(true, p -> p.usageSubscription(Set.of(4, 11)))
				.returns(false, p -> p.usageSubscription(Set.of(5)))
				.returns(false, p -> p.usageSubscription(null));
	}

	@Test
	void theFbListsMatchTheGatesOnMain() {
		assertThat(ResourceFbPolicy.usageSummaryFbs()).containsExactlyInAnyOrder(15, 16, 27, 28);
		assertThat(ResourceFbPolicy.powerQualityFbs()).containsExactly(17);
		assertThat(ResourceFbPolicy.serviceCommodityFbs()).containsExactlyInAnyOrder(5, 6, 7, 8, 9, 10, 11);
		assertThat(ResourceFbPolicy.commodityFbs()).contains(5, 10, 11, 29).doesNotContain(4);
		assertThat(ResourceFbPolicy.intervalMeteringFb()).isEqualTo(4);
	}

	// --- Summaries ------------------------------------------------------------------------------

	@Test
	void aUsageSummaryNeedsASummaryFb() {
		assertThat(policy).returns(true, p -> p.isAuthorized(EspiResource.USAGE_SUMMARY, Set.of(15)))
				.returns(true, p -> p.isAuthorized(EspiResource.USAGE_SUMMARY, Set.of(16)))
				.returns(true, p -> p.isAuthorized(EspiResource.USAGE_SUMMARY, Set.of(27)))
				.returns(true, p -> p.isAuthorized(EspiResource.USAGE_SUMMARY, Set.of(28)))
				.returns(false, p -> p.isAuthorized(EspiResource.USAGE_SUMMARY, Set.of(4, 5)))
				.returns(false, p -> p.isAuthorized(EspiResource.USAGE_SUMMARY, Set.of()));
	}

	@Test
	void aPowerQualitySummaryNeedsFb17() {
		assertThat(policy).returns(true, p -> p.isAuthorized(EspiResource.ELECTRIC_POWER_QUALITY_SUMMARY, Set.of(17)))
				.returns(false, p -> p.isAuthorized(EspiResource.ELECTRIC_POWER_QUALITY_SUMMARY, Set.of(15)))
				.returns(false, p -> p.isAuthorized(EspiResource.ELECTRIC_POWER_QUALITY_SUMMARY, Set.of(4, 5)));
	}

	// --- Customer resources: FB_51 AND the resource's own FB -------------------------------------

	@Test
	void eachCustomerResourceNeedsFb51AndItsOwnFb() {
		assertThat(policy).returns(true, p -> p.isAuthorized(EspiResource.CUSTOMER, Set.of(51, 54)))
				.returns(true, p -> p.isAuthorized(EspiResource.CUSTOMER_ACCOUNT, Set.of(51, 56)))
				.returns(true, p -> p.isAuthorized(EspiResource.CUSTOMER_AGREEMENT, Set.of(51, 57)))
				.returns(true, p -> p.isAuthorized(EspiResource.SERVICE_LOCATION, Set.of(51, 58)))
				.returns(true, p -> p.isAuthorized(EspiResource.SERVICE_SUPPLIER, Set.of(51, 59)))
				.returns(true, p -> p.isAuthorized(EspiResource.METER, Set.of(51, 60)))
				.returns(true, p -> p.isAuthorized(EspiResource.END_DEVICE, Set.of(51, 61)))
				.returns(true, p -> p.isAuthorized(EspiResource.PROGRAM_DATE_ID_MAPPINGS, Set.of(51, 62)));
	}

	@Test
	void customerResourcesNeedFb51NotFb53() {
		assertThat(policy).returns(true, p -> p.isAuthorized(EspiResource.CUSTOMER, Set.of(51, 54)))
				.returns(false, p -> p.isAuthorized(EspiResource.CUSTOMER, Set.of(53, 54)))
				.returns(true, p -> p.isAuthorized(EspiResource.METER, Set.of(51, 60)))
				.returns(false, p -> p.isAuthorized(EspiResource.METER, Set.of(51, 54)));
	}

	@Test
	void theBaseAloneOrTheResourceFbAloneIsRefused() {
		assertThat(policy).returns(false, p -> p.isAuthorized(EspiResource.CUSTOMER, Set.of(51)))
				.returns(false, p -> p.isAuthorized(EspiResource.CUSTOMER, Set.of(54)))
				.returns(false, p -> p.isAuthorized(EspiResource.CUSTOMER_ACCOUNT, Set.of(56)))
				.returns(false, p -> p.isAuthorized(EspiResource.CUSTOMER_ACCOUNT, Set.of(51, 54)));
	}

	@Test
	void theStatementNeedsTheCustomerBaseAndFb71() {
		assertThat(policy).returns(true, p -> p.isAuthorized(EspiResource.STATEMENT, Set.of(51, 71)))
				.returns(false, p -> p.isAuthorized(EspiResource.STATEMENT, Set.of(71)))
				.returns(false, p -> p.isAuthorized(EspiResource.STATEMENT, Set.of(53, 71)))
				.returns(false, p -> p.isAuthorized(EspiResource.STATEMENT, Set.of(51, 56)));
		assertThat(FunctionBlock.byId(71)).hasValueSatisfying(fb -> assertThat(fb)
				.returns(FunctionBlockCategory.CUSTOMER_PII, FunctionBlock::getCategory));
	}

	@Test
	void theCustomerSubscriptionNeedsFb51Only() {
		assertThat(policy).returns(true, p -> p.customerSubscription(Set.of(51)))
				.returns(false, p -> p.customerSubscription(Set.of(53, 54)))
				.returns(false, p -> p.customerSubscription(Set.of()))
				.returns(false, p -> p.customerSubscription(null));
	}

	// --- Deferred, null safety, names ----------------------------------------------------------

	@Test
	void energyProgramIdMappingsIsRefusedUntil168() {
		assertThat(policy.isAuthorized(EspiResource.PROGRAM_ID_MAPPINGS, Set.of(4, 5))).isFalse();
	}

	@Test
	void nullArgumentsAreRefused() {
		assertThat(policy).returns(false, p -> p.isAuthorized(null, Set.of(4, 5)))
				.returns(false, p -> p.isAuthorized(EspiResource.USAGE_POINT, null));
	}

	@Test
	void everyResourceHasItsPathName() {
		assertThat(EspiResource.ELECTRIC_POWER_QUALITY_SUMMARY.pathName()).isEqualTo("ElectricPowerQualitySummary");
		assertThat(Arrays.stream(EspiResource.values()).map(EspiResource::pathName)).doesNotHaveDuplicates();
	}
}
