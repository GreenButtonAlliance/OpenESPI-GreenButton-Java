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

import org.greenbuttonalliance.espi.common.scope.EspiResource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.web.servlet.ResultMatcher;

import java.util.EnumSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Function Block gates in {@code SecurityConfiguration}, built from {@code ResourceFbPolicy} (#187).
 * "Refused by the FB gate" is the URL rule's 403: the {@code insufficient_scope} challenge with no handler.
 * "Passed the FB gate" is anything else: a controller answered (200, a row-scope 403, a 404), or no endpoint
 * exists yet (404).
 */
@DisplayName("Function Block gates from ResourceFbPolicy (#187)")
class ResourceFbGatesTest extends AbstractControllerMockTest {

	private static final String R = "/espi/1_1/resource";

	// Every identifier in a path is at least 48 bits, as CMD certification requires: UUID v5 ids, the
	// RetailCustomer's included (#368).
	private static final String RETAIL_CUSTOMER = "89b48a80-4453-5af4-beec-f80e151886f9";
	private static final String SUBSCRIPTION = "5c2e8a41-7d3b-5f96-a0c4-1e8b7d2f6a93";
	private static final String USAGE_POINT = "3f7a2c91-4e8d-5b06-9a1c-7d2e4f8b3c15";
	private static final String CUSTOMER = "8e4b1d72-5a9c-5f03-b6e2-2c7a9d4f1e68";
	private static final String ACCOUNT = "a1d93f6e-2b7c-5e48-8f05-6c3b1a9e7d24";
	private static final String AGREEMENT_ID = "4b8e2a17-9c3d-5f61-a7e0-3d5c8b1f2a96";
	private static final String LOCATION = "d63c7e29-1f4a-5b82-9e3d-8a2f6c4b1e07";
	private static final String STATEMENT = "2e9f4b83-6a1d-5c27-b8e4-9f3a7d1c5b62";
	private static final String DEVICE = "7c1a5e94-3d8b-5f20-a6c9-4e2b8f7d3a51";
	private static final String SUPPLIER = "e5b2c8f1-4a7d-5e93-b1c6-8d3f2a7e4b09";
	private static final String MAPPING = "93d6a1c4-8e2f-5b75-9c3a-1f7e5d8b2c46";

	/** A token holding every customer Function Block: what an unlisted customer path must still refuse. */
	private static final String[] EVERY_CUSTOMER_FB =
			{"FB_51", "FB_54", "FB_56", "FB_57", "FB_58", "FB_59", "FB_60", "FB_61", "FB_62", "FB_71"};

	/** Every customer FB, plus interval metering, electricity and every summary FB. */
	private static final String[] EVERY_FB = Stream.concat(Stream.of(EVERY_CUSTOMER_FB),
			Stream.of("FB_4", "FB_5", "FB_15", "FB_16", "FB_17", "FB_27", "FB_28")).toArray(String[]::new);

	private static final String AGREEMENT = path(
			"/RetailCustomer/{rc}/Customer/{customer}/CustomerAccount/{account}/CustomerAgreement/{agreement}");

	/** A path below {@code /espi/1_1/resource}, its placeholders replaced by the identifiers above. */
	private static String path(String template) {
		return R + ids(template);
	}

	private static String ids(String template) {
		return template.replace("{rc}", RETAIL_CUSTOMER).replace("{subscription}", SUBSCRIPTION)
				.replace("{usagePoint}", USAGE_POINT).replace("{customer}", CUSTOMER).replace("{account}", ACCOUNT)
				.replace("{agreement}", AGREEMENT_ID).replace("{location}", LOCATION)
				.replace("{statement}", STATEMENT).replace("{device}", DEVICE)
				.replace("{supplier}", SUPPLIER).replace("{mapping}", MAPPING);
	}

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
		mockMvc.perform(get(path("/Batch/Subscription/{subscription}")).with(bearer("FB_4", "FB_29")))
				.andExpect(refusedByTheFbGate());
	}

	@Test
	void aSummaryOnlyTokenReachesItsXPathSummariesPastTheUsageRule() throws Exception {
		mockMvc.perform(get(path("/RetailCustomer/{rc}/UsagePoint/{usagePoint}/UsageSummary"))
				.with(bearer("FB_15"))).andExpect(passedTheFbGate());
	}

	@Test
	void aNonUuidRetailCustomerPathSegmentIs400() throws Exception {
		// A 48-bit number, not a UUID: the old Long form of the id (#368)
		mockMvc.perform(get(R + "/RetailCustomer/169482659385044/UsagePoint/" + USAGE_POINT + "/MeterReading")
						.with(bearer("SCOPE_DataCustodian_Admin_Access")))
				.andExpect(status().isBadRequest());
	}

	@Test
	void aCustomerResourceNeedsFb51AndItsOwnFb() throws Exception {
		mockMvc.perform(get(R + "/Customer").with(bearer("FB_54"))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(R + "/Customer").with(bearer("FB_53", "FB_54"))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(R + "/Customer").with(bearer("FB_51", "FB_54"))).andExpect(passedTheFbGate());
	}

	@Test
	void theCustomerBatchNeedsFb51AndIsNotTakenByTheUsageBatchRule() throws Exception {
		mockMvc.perform(get(path("/Batch/RetailCustomer/{rc}")).with(bearer("FB_4", "FB_5")))
				.andExpect(refusedByTheFbGate());
		mockMvc.perform(get(path("/Batch/RetailCustomer/{rc}")).with(bearer("FB_51"))).andExpect(passedTheFbGate());
	}

	/** Each customer path is gated by its own resource's FB, not its parent's (REQ.21 v4.1 p. 168; the API sheet). */
	@ParameterizedTest(name = "{0}: {1} refused, {2} passes")
	@CsvSource({
			"/ServiceLocation/{location}/Meter,       FB_51 FB_54 FB_57 FB_58, FB_51 FB_60",
			"/ServiceLocation/{location}/EndDevice,   FB_51 FB_54 FB_57 FB_58, FB_51 FB_61",
			"/ServiceLocation,               FB_51 FB_54 FB_57,       FB_51 FB_58",
			"/ServiceSupplier,               FB_51 FB_54 FB_57,       FB_51 FB_59",
			"/ProgramDateIdMappings,         FB_51 FB_54 FB_57,       FB_51 FB_62",
			"'',                             FB_51 FB_54 FB_56,       FB_51 FB_57",
			// The entry forms below the agreement (third /code-review round of #369).
			"/ServiceLocation/{location},                   FB_51 FB_57, FB_51 FB_58",
			"/ServiceLocation/{location}/Meter/{device},    FB_51 FB_58, FB_51 FB_60",
			"/ServiceLocation/{location}/EndDevice/{device}, FB_51 FB_58, FB_51 FB_61",
			"/ServiceSupplier/{supplier},                   FB_51 FB_57, FB_51 FB_59",
			"/ProgramDateIdMappings/{mapping},              FB_51 FB_57, FB_51 FB_62"})
	void aDeepCustomerXPathNeedsItsOwnResourceFb(String below, String refused, String passes) throws Exception {
		mockMvc.perform(get(AGREEMENT + ids(below)).with(bearer(fbs(refused)))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(AGREEMENT + ids(below)).with(bearer(fbs(passes)))).andExpect(passedTheFbGate());
	}

	/** The policy refuses ProgramIdMappings to every Third Party token until its FB rule is defined (#168). */
	@Test
	void programIdMappingsIsRefusedToEveryThirdPartyToken() throws Exception {
		for (String template : new String[] {"/ProgramIdMappings", "/ProgramIdMappings/{mapping}"}) {
			mockMvc.perform(get(path(template)).with(bearer("FB_4", "FB_5", "FB_51", "FB_62")))
					.andExpect(refusedByTheFbGate());
			mockMvc.perform(get(path(template)).with(bearer("SCOPE_DataCustodian_Admin_Access")))
					.andExpect(passedTheFbGate());
		}
	}

	/**
	 * A customer path shape no rule lists is DataCustodian admin only, even for a token holding every customer FB:
	 * a rule names a collection and its entry, never everything below them (second /code-review round of #369).
	 */
	@ParameterizedTest(name = "{0}")
	@CsvSource({
			"/Customer/{customer}/CustomerAccount/{account}/Statement",
			"/CustomerAccount/{account}/CustomerAgreement/{agreement}/Statement",
			"/CustomerAgreement/{agreement}/ServiceLocation/{location}/Meter",
			"/ServiceLocation/{location}/Meter/{device}/EndDevice",
			"/Statement/{statement}/Customer",
			"/Customer/{customer}/Meter",
			"/RetailCustomer/{rc}/Customer/{customer}/Meter",
			"/RetailCustomer/{rc}/Customer/{customer}/CustomerAccount/{account}/CustomerAgreement/{agreement}/ServiceLocation/{location}/Statement",
			"/RetailCustomer/{rc}/Customer/{customer}/CustomerAccount/{account}/CustomerAgreement/{agreement}/ServiceLocation/{location}/Meter/{device}/EndDevice"})
	void anUnlistedCustomerPathIsAdminOnly(String template) throws Exception {
		mockMvc.perform(get(path(template)).with(bearer(EVERY_CUSTOMER_FB))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(path(template)).with(bearer("SCOPE_DataCustodian_Admin_Access")))
				.andExpect(passedTheFbGate());
	}

	@Test
	void aCustomerAccountUnderTheCustomerNeedsFb56() throws Exception {
		String account = path("/RetailCustomer/{rc}/Customer/{customer}/CustomerAccount/{account}");
		mockMvc.perform(get(account).with(bearer("FB_51", "FB_54"))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(account).with(bearer("FB_51", "FB_56"))).andExpect(passedTheFbGate());
	}

	/** The API sheet's short forms below a ROOT resource are gated by the resource they name. */
	@ParameterizedTest(name = "{0}: {1} refused, {2} passes")
	@CsvSource({
			"/Customer/{customer}/Statement,                  FB_51 FB_54, FB_51 FB_71",
			"/Customer/{customer}/Statement/{statement},      FB_51 FB_54, FB_51 FB_71",
			"/CustomerAccount/{account}/Statement/{statement}, FB_51 FB_56, FB_51 FB_71",
			"/ServiceLocation/{location}/Meter,               FB_51 FB_58, FB_51 FB_60",
			"/ServiceLocation/{location}/EndDevice/{device},  FB_51 FB_58, FB_51 FB_61",
			"/Statement,                                      FB_51 FB_54, FB_51 FB_71",
			"/RetailCustomer/{rc}/Customer/{customer}/Statement, FB_51 FB_54, FB_51 FB_71",
			// The XPath twins of the short forms, and the agreement collection without an id (final review, #187).
			"/RetailCustomer/{rc}/Customer/{customer}/CustomerAccount/{account}/Statement,              FB_51 FB_56, FB_51 FB_71",
			"/RetailCustomer/{rc}/Customer/{customer}/CustomerAccount/{account}/Statement/{statement},  FB_51 FB_56, FB_51 FB_71",
			"/RetailCustomer/{rc}/Customer/{customer}/CustomerAccount/{account}/CustomerAgreement/{agreement}/Statement, FB_51 FB_57, FB_51 FB_71",
			"/RetailCustomer/{rc}/Customer/{customer}/CustomerAccount/{account}/CustomerAgreement,      FB_51 FB_56, FB_51 FB_57",
			// The other short forms one level below a ROOT customer resource (/code-review of #369).
			"/Customer/{customer}/CustomerAccount,                         FB_51 FB_54, FB_51 FB_56",
			"/Customer/{customer}/CustomerAccount/{account},               FB_51 FB_54, FB_51 FB_56",
			"/CustomerAccount/{account}/CustomerAgreement,                 FB_51 FB_56, FB_51 FB_57",
			"/CustomerAccount/{account}/CustomerAgreement/{agreement},     FB_51 FB_56, FB_51 FB_57",
			"/CustomerAgreement/{agreement}/ServiceLocation,               FB_51 FB_57, FB_51 FB_58",
			"/CustomerAgreement/{agreement}/ServiceLocation/{location},    FB_51 FB_57, FB_51 FB_58",
			"/CustomerAgreement/{agreement}/ServiceSupplier,               FB_51 FB_57, FB_51 FB_59",
			"/CustomerAgreement/{agreement}/ServiceSupplier/{supplier},    FB_51 FB_57, FB_51 FB_59",
			"/CustomerAgreement/{agreement}/ProgramDateIdMappings,         FB_51 FB_57, FB_51 FB_62",
			"/CustomerAgreement/{agreement}/ProgramDateIdMappings/{mapping}, FB_51 FB_57, FB_51 FB_62",
			"/CustomerAgreement/{agreement}/Statement,                     FB_51 FB_57, FB_51 FB_71",
			"/CustomerAgreement/{agreement}/Statement/{statement},         FB_51 FB_57, FB_51 FB_71",
			// Every other listed shape opens on its own FBs, so dropping one from SecurityConfiguration fails a test
			// (third /code-review round of #369).
			"/RetailCustomer/{rc}/Customer,                FB_51, FB_51 FB_54",
			"/RetailCustomer/{rc}/Customer/{customer},     FB_51, FB_51 FB_54",
			"/Customer/{customer},                         FB_51, FB_51 FB_54",
			"/CustomerAccount,                             FB_51, FB_51 FB_56",
			"/CustomerAccount/{account},                   FB_51, FB_51 FB_56",
			"/CustomerAgreement,                           FB_51, FB_51 FB_57",
			"/CustomerAgreement/{agreement},               FB_51, FB_51 FB_57",
			"/ServiceLocation,                             FB_51, FB_51 FB_58",
			"/ServiceLocation/{location},                  FB_51, FB_51 FB_58",
			"/ServiceSupplier,                             FB_51, FB_51 FB_59",
			"/ServiceSupplier/{supplier},                  FB_51, FB_51 FB_59",
			"/ProgramDateIdMappings,                       FB_51, FB_51 FB_62",
			"/ProgramDateIdMappings/{mapping},             FB_51, FB_51 FB_62",
			"/Meter,                                       FB_51, FB_51 FB_60",
			"/Meter/{device},                              FB_51, FB_51 FB_60",
			"/EndDevice,                                   FB_51, FB_51 FB_61",
			"/EndDevice/{device},                          FB_51, FB_51 FB_61",
			"/Statement/{statement},                       FB_51, FB_51 FB_71",
			// A trailing slash keeps the resource's own gate, on a collection and on an entry.
			"/Customer/,                                   FB_51, FB_51 FB_54",
			"/Customer/{customer}/,                        FB_51, FB_51 FB_54",
			"/RetailCustomer/{rc}/Customer/{customer}/,    FB_51, FB_51 FB_54"})
	void theStatementAndTheShortFormsNeedTheirOwnFb(String template, String refused, String passes) throws Exception {
		mockMvc.perform(get(path(template)).with(bearer(fbs(refused)))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(path(template)).with(bearer(fbs(passes)))).andExpect(passedTheFbGate());
	}

	/** Every customer resource's unlisted deeper paths are admin only, whatever EspiResource holds (#369 round 3). */
	@ParameterizedTest(name = "{0}")
	@MethodSource("customerResources")
	void everyCustomerResourceRefusesAnUnlistedDeeperPath(EspiResource resource) throws Exception {
		String unlisted = path("/" + resource.pathName() + "/{customer}/Unlisted");
		mockMvc.perform(get(unlisted).with(bearer(EVERY_CUSTOMER_FB))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(unlisted).with(bearer("SCOPE_DataCustodian_Admin_Access"))).andExpect(passedTheFbGate());
	}

	/** The customer domain of EspiResource: CUSTOMER to STATEMENT, in declaration order. */
	static Stream<EspiResource> customerResources() {
		return EnumSet.range(EspiResource.CUSTOMER, EspiResource.STATEMENT).stream();
	}

	/** HEAD is answered by the GET handler, so it is DataCustodian admin only, never a way past a GET gate. */
	@ParameterizedTest(name = "{0}")
	@CsvSource({
			"/Customer/{customer}",
			"/RetailCustomer/{rc}/Customer/{customer}/CustomerAccount/{account}/Statement",
			"/UsagePoint/{usagePoint}",
			"/Batch/Subscription/{subscription}",
			"/Batch/RetailCustomer/{rc}"})
	void headIsAdminOnly(String template) throws Exception {
		mockMvc.perform(head(path(template)).with(bearer(EVERY_FB))).andExpect(refusedByTheFbGate());
		mockMvc.perform(head(path(template)).with(bearer("SCOPE_DataCustodian_Admin_Access")))
				.andExpect(passedTheFbGate());
	}

	/** ESPI Third Party access is read-only: a PATCH is DataCustodian admin only, like POST, PUT and DELETE. */
	@ParameterizedTest(name = "{0}")
	@CsvSource({
			"/Customer/{customer}",
			"/UsagePoint/{usagePoint}",
			"/Batch/Subscription/{subscription}"})
	void patchIsAdminOnly(String template) throws Exception {
		mockMvc.perform(patch(path(template)).with(bearer(EVERY_FB))).andExpect(refusedByTheFbGate());
		mockMvc.perform(patch(path(template)).with(bearer("SCOPE_DataCustodian_Admin_Access")))
				.andExpect(passedTheFbGate());
	}

	/** Nothing is served below a Batch id: a deeper path is admin only, not open on the Batch's FBs. */
	@ParameterizedTest(name = "{0}")
	@CsvSource({
			"/Batch/RetailCustomer/{rc}/Customer/{customer}/Statement",
			"/Batch/RetailCustomer/{rc}/UsagePoint",
			"/Batch/Subscription/{subscription}/UsagePoint"})
	void aPathBelowABatchIdIsAdminOnly(String template) throws Exception {
		mockMvc.perform(get(path(template)).with(bearer(EVERY_FB))).andExpect(refusedByTheFbGate());
		mockMvc.perform(get(path(template)).with(bearer("SCOPE_DataCustodian_Admin_Access")))
				.andExpect(passedTheFbGate());
	}
}
