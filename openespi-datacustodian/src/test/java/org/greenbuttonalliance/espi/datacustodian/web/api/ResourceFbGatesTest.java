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

package org.greenbuttonalliance.espi.datacustodian.web.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.ResultMatcher;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The Function Block gates in {@code SecurityConfiguration}, built from {@code ResourceFbPolicy} (#187).
 * "Refused by the FB gate" is the URL rule's 403: the {@code insufficient_scope} challenge with no handler.
 * "Passed the FB gate" is anything else: a controller answered (200, a row-scope 403, a 404), or no endpoint
 * exists yet (404).
 */
@DisplayName("Function Block gates from ResourceFbPolicy (#187)")
class ResourceFbGatesTest extends AbstractControllerMockTest {

	private static final String R = "/espi/1_1/resource";
	private static final String AGREEMENT = R + "/RetailCustomer/1/Customer/2/CustomerAccount/3/CustomerAgreement/4";

	private static ResultMatcher refusedByTheFbGate() {
		return result -> {
			EspiErrorResponses.insufficientScope().match(result);
			assertThat(result.getHandler()).as("the URL rule refuses before any handler").isNull();
		};
	}

	private static ResultMatcher passedTheFbGate() {
		return result -> assertThat(result).satisfiesAnyOf(
				r -> assertThat(r.getResponse().getStatus()).as("status").isNotEqualTo(403),
				r -> assertThat(r.getHandler()).as("the controller that answered").isNotNull());
	}

	private static String[] fbs(String list) {
		return list.split(" ");
	}

	@Test
	void temperatureAloneReadsUsageButNotTheUsageSubscription() throws Exception {
		mockMvc.perform(get(R + "/UsagePoint").with(bearer("FB_4", "FB_29"))).andExpect(passedTheFbGate());
		mockMvc.perform(get(R + "/Batch/Subscription/1").with(bearer("FB_4", "FB_29")))
				.andExpect(refusedByTheFbGate());
	}

	@Test
	void aSummaryOnlyTokenReachesItsXPathSummariesPastTheUsageRule() throws Exception {
		mockMvc.perform(get(R + "/RetailCustomer/1/UsagePoint/" + UUID.randomUUID() + "/UsageSummary")
				.with(bearer("FB_15"))).andExpect(passedTheFbGate());
	}

	@Test
	void aCustomerResourceNeedsFb51AndItsOwnFb() throws Exception {
		mockMvc.perform(get(R + "/Customer").with(bearer("FB_54"))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(R + "/Customer").with(bearer("FB_53", "FB_54"))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(R + "/Customer").with(bearer("FB_51", "FB_54"))).andExpect(passedTheFbGate());
	}

	@Test
	void theCustomerBatchNeedsFb51AndIsNotTakenByTheUsageBatchRule() throws Exception {
		mockMvc.perform(get(R + "/Batch/RetailCustomer/1").with(bearer("FB_4", "FB_5")))
				.andExpect(refusedByTheFbGate());
		mockMvc.perform(get(R + "/Batch/RetailCustomer/1").with(bearer("FB_51"))).andExpect(passedTheFbGate());
	}

	/** Each customer path is gated by its own resource's FB, not its parent's (REQ.21 v4.1 p. 168; the API sheet). */
	@ParameterizedTest(name = "{0}: {1} refused, {2} passes")
	@CsvSource({
			"/ServiceLocation/5/Meter,       FB_51 FB_54 FB_57 FB_58, FB_51 FB_60",
			"/ServiceLocation/5/EndDevice,   FB_51 FB_54 FB_57 FB_58, FB_51 FB_61",
			"/ServiceLocation,               FB_51 FB_54 FB_57,       FB_51 FB_58",
			"/ServiceSupplier,               FB_51 FB_54 FB_57,       FB_51 FB_59",
			"/ProgramDateIdMappings,         FB_51 FB_54 FB_57,       FB_51 FB_62",
			"'',                             FB_51 FB_54 FB_56,       FB_51 FB_57"})
	void aDeepCustomerXPathNeedsItsOwnResourceFb(String below, String refused, String passes) throws Exception {
		mockMvc.perform(get(AGREEMENT + below).with(bearer(fbs(refused)))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(AGREEMENT + below).with(bearer(fbs(passes)))).andExpect(passedTheFbGate());
	}

	@Test
	void aCustomerAccountUnderTheCustomerNeedsFb56() throws Exception {
		String account = R + "/RetailCustomer/1/Customer/2/CustomerAccount/3";
		mockMvc.perform(get(account).with(bearer("FB_51", "FB_54"))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(account).with(bearer("FB_51", "FB_56"))).andExpect(passedTheFbGate());
	}

	/** The API sheet's short forms below a ROOT resource are gated by the resource they name. */
	@ParameterizedTest(name = "{0}: {1} refused, {2} passes")
	@CsvSource({
			"/Customer/2/Statement,           FB_51 FB_54, FB_51 FB_71",
			"/Customer/2/Statement/6,         FB_51 FB_54, FB_51 FB_71",
			"/CustomerAccount/3/Statement/6,  FB_51 FB_56, FB_51 FB_71",
			"/ServiceLocation/5/Meter,        FB_51 FB_58, FB_51 FB_60",
			"/ServiceLocation/5/EndDevice/7,  FB_51 FB_58, FB_51 FB_61",
			"/Statement,                      FB_51 FB_54, FB_51 FB_71",
			"/RetailCustomer/1/Customer/2/Statement, FB_51 FB_54, FB_51 FB_71"})
	void theStatementAndTheShortFormsNeedTheirOwnFb(String path, String refused, String passes) throws Exception {
		mockMvc.perform(get(R + path).with(bearer(fbs(refused)))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(R + path).with(bearer(fbs(passes)))).andExpect(passedTheFbGate());
	}
}
