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

package org.greenbuttonalliance.espi.common.ids;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * The RetailCustomer UUID v5 derivation (#368): the GBA persistent-UUID procedure, a custodian
 * namespace from the DC's domain, and the name {@code "RetailCustomer:" + secret + ":" + partyId}.
 */
@DisplayName("ESPI resource UUID v5 ids from the custodian namespace (#368, #372)")
class CustodianIdGeneratorTest {

	private static final String SECRET = "0123456789abcdef0123456789abcdef";

	private final CustodianIdGenerator generator =
			new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET));

	@Test
	void theKnownAnswerVectorsPinTheAlgorithm() {
		assertThat(generator.custodianNamespace())
				.isEqualTo(UUID.fromString("cfbff0d1-9375-5685-968c-48ce8b15ae17"));
		assertThat(generator.retailCustomerId("1000123"))
				.isEqualTo(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"));
		assertThat(generator.retailCustomerId("user:dc-admin"))
				.isEqualTo(UUID.fromString("0db52297-397e-5eb6-9220-9a04387203fe"));
	}

	@Test
	void sameInputsGiveTheSameId() {
		CustodianIdGenerator another = new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET));

		assertThat(another.retailCustomerId("1000123")).isEqualTo(generator.retailCustomerId("1000123"));
	}

	@Test
	void aDifferentDomainSecretOrPartyIdGivesADifferentId() {
		UUID id = generator.retailCustomerId("1000123");

		assertThat(new CustodianIdGenerator(new EspiIdProperties("example.org", SECRET)).retailCustomerId("1000123"))
				.isNotEqualTo(id);
		assertThat(new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET + "x"))
				.retailCustomerId("1000123"))
				.isNotEqualTo(id);
		assertThat(generator.retailCustomerId("1000124")).isNotEqualTo(id);
	}

	@Test
	void theIdIsVersion5IetfVariant() {
		UUID id = generator.retailCustomerId("1000123");

		assertThat(id).extracting(UUID::version, UUID::variant).containsExactly(5, 2);
	}

	@Test
	void aSecretWithSurroundingWhitespaceGivesTheSameIds() {
		CustodianIdGenerator padded = new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET + "\n"));

		assertThat(padded.retailCustomerId("1000123"))
				.isEqualTo(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"));
	}

	@Test
	void theDomainIsCaseInsensitiveAndIgnoresATrailingDot() {
		CustodianIdGenerator mixedCase = new CustodianIdGenerator(new EspiIdProperties(" Example.COM. ", SECRET));

		assertThat(mixedCase.custodianNamespace())
				.isEqualTo(UUID.fromString("cfbff0d1-9375-5685-968c-48ce8b15ae17"));
	}

	@Test
	void partyIdIsTrimmed() {
		assertThat(generator.retailCustomerId(" 1000123 ")).isEqualTo(generator.retailCustomerId("1000123"));
	}

	/** A pasted id often carries a non-breaking or other Unicode space, a tab or a byte-order mark (M5). */
	@ParameterizedTest
	@ValueSource(strings = {" 1000123 ", " 1000123", "1000123 ", "﻿1000123", "\t1000123\r\n",
			"​1000123　"})
	void unicodeSpaceAroundThePartyIdIsStripped(String partyId) {
		assertThat(generator.retailCustomerId(partyId))
				.isEqualTo(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"));
	}

	@ParameterizedTest
	@ValueSource(strings = {"1000 123", "1000 123", "1000\t123", "1000\u0000123", "1000​123",
			"1000﻿123", "1000\u007F123"})
	void aPartyIdWithSpaceOrAControlCharacterInsideIsRejected(String partyId) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> generator.retailCustomerId(partyId))
				.withMessageContaining("partyId")
				.withMessageNotContaining("1000")
				.withMessageNotContaining("123");
	}

	@Test
	void normalizePartyIdStripsUnicodeSpaceOnly() {
		assertThat(new String[] {CustodianIdGenerator.normalizePartyId("  1000123﻿"),
				CustodianIdGenerator.normalizePartyId("1000 123"), CustodianIdGenerator.normalizePartyId(null)})
				.containsExactly("1000123", "1000 123", "");
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"  ", " ​", "12345678901234567890123456789012345678901234567890123456789012345"})
	void aBlankOrOverlongPartyIdIsRejected(String partyId) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> generator.retailCustomerId(partyId))
				.withMessageContaining("partyId")
				.withMessageNotContaining("1234567890");
	}

	// --- every ESPI resource (#372) ------------------------------------------------------------------------

	private static final UUID PARENT_A = UUID.fromString("cae190de-6d16-54af-80d8-a6c24e4f6476");
	private static final UUID PARENT_B = UUID.fromString("075c075d-bb6e-5b25-80dc-adae84ee69ba");
	private static final long START = 1735689600L;

	/**
	 * A method whose key the utility supplies: a label naming the method in test reports, its field name,
	 * the call, and a valid key.
	 */
	private record SuppliedKey(String label, String field, BiFunction<CustodianIdGenerator, String, UUID> id,
							   String validKey, boolean nullAllowed) {

		SuppliedKey(String field, BiFunction<CustodianIdGenerator, String, UUID> id, String validKey,
					boolean nullAllowed) {
			this(field, field, id, validKey, nullAllowed);
		}

		/** The longest key accepted: the column length where the key is stored in a longer column. */
		int maxLength() {
			return switch (field) {
				case "accountId", "agreementId" -> 256;
				case "clientId" -> 255;
				default -> 64;
			};
		}

		@Override
		public String toString() {
			return label;
		}
	}

	private static Stream<SuppliedKey> suppliedKeys() {
		return Stream.of(
				new SuppliedKey("grantKey", CustodianIdGenerator::authorizationId, "grant-1", false),
				new SuppliedKey("clientId", CustodianIdGenerator::applicationInformationId, "client-1", false),
				new SuppliedKey("servicePointKey", CustodianIdGenerator::usagePointId, "sp-1", false),
				new SuppliedKey("readingTypeKey", CustodianIdGenerator::readingTypeId, "rt-1", false),
				new SuppliedKey("channelKey", (g, k) -> g.meterReadingId(PARENT_A, k), "channel-1", false),
				new SuppliedKey("seriesKey (UsageSummary)", "seriesKey",
						(g, k) -> g.usageSummaryId(PARENT_A, k, START), "billing", false),
				new SuppliedKey("seriesKey (ElectricPowerQualitySummary)", "seriesKey",
						(g, k) -> g.electricPowerQualitySummaryId(PARENT_A, k, START), "epqs-daily", false),
				new SuppliedKey("timeConfigurationKey", CustodianIdGenerator::localTimeParametersId, "tz-1", false),
				new SuppliedKey("customerNumber", CustodianIdGenerator::customerId, "cust-1", false),
				new SuppliedKey("supplierKey", CustodianIdGenerator::serviceSupplierId, "eia:12345", false),
				new SuppliedKey("accountId", (g, k) -> g.customerAccountId(PARENT_B, k), "acct-1", false),
				new SuppliedKey("agreementId", (g, k) -> g.customerAgreementId(PARENT_B, k), "agr-1", false),
				new SuppliedKey("locationKey", CustodianIdGenerator::serviceLocationId, "premise-1", false),
				new SuppliedKey("deviceId (Meter)", "deviceId", CustodianIdGenerator::meterId, "dev-1", false),
				new SuppliedKey("deviceId (EndDevice)", "deviceId", CustodianIdGenerator::endDeviceId, "dev-1", false),
				new SuppliedKey("mappingKey", CustodianIdGenerator::programDateIdMappingsId, "pdim-1", false),
				new SuppliedKey("registrationId", (g, k) -> g.clientAuthorizationId(k, "alice"), "reg-1", false),
				new SuppliedKey("principalName", (g, k) -> g.clientAuthorizationId("reg-1", k), "alice", true));
	}

	/** Every id method, with two different keys (or parents) for the same resource. */
	private static Stream<Arguments> everyIdMethod() {
		Instant issued = Instant.parse("2026-01-31T00:00:00Z");
		return Stream.of(
				ids("Authorization", g -> g.authorizationId("grant-1"), g -> g.authorizationId("grant-2")),
				ids("Subscription", g -> g.subscriptionId(PARENT_A, SubscriptionKind.ENERGY),
						g -> g.subscriptionId(PARENT_A, SubscriptionKind.CUSTOMER)),
				ids("ApplicationInformation", g -> g.applicationInformationId("client-1"),
						g -> g.applicationInformationId("client-2")),
				ids("UsagePoint", g -> g.usagePointId("sp-1"), g -> g.usagePointId("sp-2")),
				ids("ReadingType", g -> g.readingTypeId("rt-1"), g -> g.readingTypeId("rt-2")),
				ids("MeterReading", g -> g.meterReadingId(PARENT_A, "channel-1"),
						g -> g.meterReadingId(PARENT_A, "channel-2")),
				ids("IntervalBlock", g -> g.intervalBlockId(PARENT_A, START), g -> g.intervalBlockId(PARENT_A, START + 1)),
				ids("UsageSummary", g -> g.usageSummaryId(PARENT_A, "billing", START),
						g -> g.usageSummaryId(PARENT_A, "billing", START + 1)),
				ids("ElectricPowerQualitySummary", g -> g.electricPowerQualitySummaryId(PARENT_A, "epqs-daily", START),
						g -> g.electricPowerQualitySummaryId(PARENT_A, "epqs-daily", START + 1)),
				ids("LocalTimeParameters", g -> g.localTimeParametersId("tz-1"), g -> g.localTimeParametersId("tz-2")),
				ids("Customer", g -> g.customerId("cust-1"), g -> g.customerId("cust-2")),
				ids("ServiceSupplier", g -> g.serviceSupplierId("eia:1"), g -> g.serviceSupplierId("eia:2")),
				ids("CustomerAccount", g -> g.customerAccountId(PARENT_B, "acct-1"),
						g -> g.customerAccountId(PARENT_B, "acct-2")),
				ids("CustomerAgreement", g -> g.customerAgreementId(PARENT_B, "agr-1"),
						g -> g.customerAgreementId(PARENT_B, "agr-2")),
				ids("ServiceLocation", g -> g.serviceLocationId("premise-1"), g -> g.serviceLocationId("premise-2")),
				ids("Meter", g -> g.meterId("dev-1"), g -> g.meterId("dev-2")),
				ids("EndDevice", g -> g.endDeviceId("dev-1"), g -> g.endDeviceId("dev-2")),
				ids("Statement", g -> g.statementId(PARENT_B, issued), g -> g.statementId(PARENT_B, issued.plusSeconds(1))),
				ids("ProgramDateIdMappings", g -> g.programDateIdMappingsId("pdim-1"),
						g -> g.programDateIdMappingsId("pdim-2")),
				ids("Feed", g -> g.feedId("https://dc.example.com/espi/1_1/resource/UsagePoint"),
						g -> g.feedId("https://dc.example.com/espi/1_1/resource/MeterReading")),
				ids("ClientAuthorization", g -> g.clientAuthorizationId("reg-1", "alice"),
						g -> g.clientAuthorizationId("reg-1", null)));
	}

	private static Arguments ids(String name, Function<CustodianIdGenerator, UUID> id,
								 Function<CustodianIdGenerator, UUID> other) {
		return Arguments.of(Named.of(name, id), other);
	}

	@Test
	void theRetailCustomerBulkSubscriptionHasItsOwnKeyAndId() {
		UUID auth = generator.authorizationId("2f1c1b9e-8a4d-4c3e-9f50-6b7a8c9d0e1f");

		assertThat(SubscriptionKind.CUSTOMER_BULK).extracting(SubscriptionKind::key).isEqualTo("customer_bulk");
		assertThat(generator.subscriptionId(auth, SubscriptionKind.CUSTOMER_BULK))
				.isNotEqualTo(generator.subscriptionId(auth, SubscriptionKind.BULK))
				.isNotEqualTo(generator.subscriptionId(auth, SubscriptionKind.CUSTOMER));
	}

	@Test
	void theKnownAnswerVectorsPinEveryResourceRule() {
		UUID auth = generator.authorizationId("2f1c1b9e-8a4d-4c3e-9f50-6b7a8c9d0e1f");
		UUID up = generator.usagePointId("sp-1000123");
		UUID mr = generator.meterReadingId(up, "channel-1");
		UUID supplier = generator.serviceSupplierId("eia:12345");
		UUID account = generator.customerAccountId(supplier, "acct-1000123");

		assertThat(List.of(auth,
				generator.subscriptionId(auth, SubscriptionKind.ENERGY),
				generator.subscriptionId(auth, SubscriptionKind.CUSTOMER),
				generator.subscriptionId(auth, SubscriptionKind.BULK),
				generator.applicationInformationId("third-party-client"), up,
				generator.readingTypeId("rt-kwh-15min"), mr,
				generator.intervalBlockId(mr, 1735689600L),
				generator.usageSummaryId(up, "billing", 1735689600L),
				generator.electricPowerQualitySummaryId(up, "epqs-daily", 1735689600L),
				generator.localTimeParametersId("tz-america-new-york"),
				generator.customerId("cust-1000123"), supplier, account,
				generator.customerAgreementId(supplier, "agr-1000123"),
				generator.serviceLocationId("premise-1000123"),
				generator.meterId("dev-1000123"), generator.endDeviceId("dev-1000123"),
				generator.statementId(account, Instant.parse("2026-01-31T00:00:00Z")),
				generator.programDateIdMappingsId("pdim-1"),
				generator.feedId("https://datacustodian.example.com/DataCustodian/espi/1_1/resource/UsagePoint"),
				generator.clientAuthorizationId("datacustodian-authorization-code", "alice"),
				generator.clientAuthorizationId("datacustodian-client-credentials", null)))
				.map(UUID::toString)
				.containsExactly(
						"4222bcfd-58d3-5750-823c-f74b8f35dfb0", "f91a0993-89ac-5e16-9640-abd83e12d9a9",
						"f2b770ae-8f6d-586c-ab02-4a8af5ebfdc1", "b430a6c6-055d-5d45-9238-8681f10fd8f6",
						"8b24b0bf-18c7-54bf-ba12-9eb50914d6f5", "cae190de-6d16-54af-80d8-a6c24e4f6476",
						"fc572453-8427-57a3-8f2c-cf4d4cdfc341", "e711be86-130f-5aa1-b3d6-2b47efb7a606",
						"4c3aa6c6-629f-5436-85a0-66e94c2c2820", "59406dac-43ef-536e-8231-22cb2a507f5a",
						"ec98c0fe-c5fc-5179-a2f7-436f69d4526d", "af352181-b0da-5439-a7a6-fc3f193804b6",
						"04ee0f52-6f9d-5b67-a865-cfb0e82437c2", "075c075d-bb6e-5b25-80dc-adae84ee69ba",
						"4906a126-5ddc-5d52-8a84-f7e78464bf14", "eef7d688-9b38-5b29-968f-f76714ef0869",
						"03aa0f30-3d83-58e7-bf2e-3ddc67030110", "2d99aa06-4550-548f-b318-905cf87e1178",
						"aaccfb70-c534-500b-9dc6-01ea434c1376", "a8e3e956-0c14-5cd9-ba64-11273fc3d22c",
						"23030f22-e733-5a94-aa2b-022387a253dd", "27216d68-217e-509a-ad95-8ca4c05d8907",
						"91ad7517-77f7-5fd6-9cad-61722e9d8287", "90f5a3f3-c2aa-5de6-842b-ad11d9f6ec40");
	}

	/** Account and agreement numbers and client ids may be as long as their columns (checkpoint 1). */
	@Test
	void keysStoredInLongerColumnsMayBeAsLongAsTheColumn() {
		assertThat(List.of(generator.customerAccountId(PARENT_B, "a".repeat(256)),
				generator.customerAgreementId(PARENT_B, "a".repeat(256)),
				generator.applicationInformationId("c".repeat(255))))
				.doesNotContainNull();
		assertThat(Map.<String, ThrowingCallable>of(
				"accountId", () -> generator.customerAccountId(PARENT_B, "a".repeat(257)),
				"agreementId", () -> generator.customerAgreementId(PARENT_B, "a".repeat(257)),
				"clientId", () -> generator.applicationInformationId("c".repeat(256)),
				"servicePointKey", () -> generator.usagePointId("s".repeat(65))))
				.allSatisfy((field, call) -> assertThatIllegalArgumentException()
						.isThrownBy(call)
						.withMessageContaining(field + " is longer than"));
	}

	/** The Third Party's rows cannot collide with each other or with a DC grant's id (checkpoint 1). */
	@Test
	void clientAuthorizationIdsAreUnambiguous() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> generator.clientAuthorizationId("reg:alice", null))
				.withMessageContaining("registrationId must not contain ':'");
		assertThat(generator.clientAuthorizationId("reg-1", "alice"))
				.isNotEqualTo(generator.authorizationId("reg-1:alice"));
	}

	/** A format character outside the Basic Multilingual Plane is two UTF-16 units (checkpoint 1). */
	@Test
	void supplementaryInvisibleCharactersAreStrippedAndRejected() {
		String languageTag = "󠀁";

		assertThat(generator.usagePointId(languageTag + "sp-1" + languageTag)).isEqualTo(generator.usagePointId("sp-1"));
		assertThat(generator.retailCustomerId("1000123" + languageTag))
				.isEqualTo(UUID.fromString("072c1666-9b7b-5594-9176-18a6782ceb96"));
		assertThatIllegalArgumentException()
				.isThrownBy(() -> generator.usagePointId("sp" + languageTag + "1"))
				.withMessageContaining("servicePointKey must not contain");
	}

	@ParameterizedTest
	@MethodSource("everyIdMethod")
	void everyIdIsVersion5LowercaseAndRepeatable(Function<CustodianIdGenerator, UUID> id,
												 Function<CustodianIdGenerator, UUID> ignored) {
		UUID first = id.apply(generator);

		assertThat(first)
				.isEqualTo(id.apply(new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET))))
				.extracting(UUID::version, UUID::variant, u -> u.toString().equals(u.toString().toLowerCase()))
				.containsExactly(5, 2, true);
	}

	@ParameterizedTest
	@MethodSource("everyIdMethod")
	void aDifferentDomainOrSecretGivesADifferentId(Function<CustodianIdGenerator, UUID> id,
												   Function<CustodianIdGenerator, UUID> ignored) {
		assertThat(id.apply(generator))
				.isNotEqualTo(id.apply(new CustodianIdGenerator(new EspiIdProperties("example.org", SECRET))))
				.isNotEqualTo(id.apply(new CustodianIdGenerator(new EspiIdProperties("example.com", SECRET + "x"))));
	}

	@ParameterizedTest
	@MethodSource("everyIdMethod")
	void aDifferentKeyGivesADifferentId(Function<CustodianIdGenerator, UUID> id,
										Function<CustodianIdGenerator, UUID> other) {
		assertThat(id.apply(generator)).isNotEqualTo(other.apply(generator));
	}

	@Test
	void childIdsDependOnTheirParent() {
		assertThat(List.of(
				generator.intervalBlockId(PARENT_A, START), generator.intervalBlockId(PARENT_B, START),
				generator.usageSummaryId(PARENT_A, "billing", START), generator.usageSummaryId(PARENT_B, "billing", START),
				generator.customerAccountId(PARENT_A, "a"), generator.customerAccountId(PARENT_B, "a"),
				generator.meterReadingId(PARENT_A, "c"), generator.meterReadingId(PARENT_B, "c")))
				.doesNotHaveDuplicates();
	}

	@Test
	void summariesOfAnotherSeriesThatStartTogetherHaveDifferentIds() {
		// a daily and a monthly summary, or two tariffs, of one UsagePoint starting at 00:00 on the 1st (PR #383 review)
		assertThat(List.of(
				generator.usageSummaryId(PARENT_A, "billing-tariff-a", START),
				generator.usageSummaryId(PARENT_A, "billing-tariff-b", START),
				generator.electricPowerQualitySummaryId(PARENT_A, "epqs-daily", START),
				generator.electricPowerQualitySummaryId(PARENT_A, "epqs-monthly", START)))
				.doesNotHaveDuplicates();
	}

	@ParameterizedTest
	@MethodSource("suppliedKeys")
	void everySuppliedKeyIsNormalized(SuppliedKey key) {
		UUID clean = key.id().apply(generator, key.validKey());

		assertThat(List.of(key.id().apply(generator, "﻿" + key.validKey() + "\t"),
				key.id().apply(generator, " " + key.validKey() + " "),
				key.id().apply(generator, " " + key.validKey() + " ​")))
				.containsOnly(clean);
	}

	@ParameterizedTest
	@MethodSource("suppliedKeys")
	void aBlankOverlongOrInnerSpaceKeyIsRejected(SuppliedKey key) {
		List<String> bad = new java.util.ArrayList<>(List.of(" ", "x".repeat(key.maxLength() + 1), "a b"));
		if (!key.nullAllowed()) {
			bad.add(null);
		}
		assertThat(bad).allSatisfy(value -> assertThatIllegalArgumentException()
				.isThrownBy(() -> key.id().apply(generator, value))
				.withMessageContaining(key.field()));
	}

	@Test
	void aNullParentIdOrInstantIsRejected() {
		Map<String, ThrowingCallable> calls = Map.of(
				"usagePointId", () -> generator.meterReadingId(null, "c"),
				"meterReadingId", () -> generator.intervalBlockId(null, START),
				"serviceSupplierId", () -> generator.customerAccountId(null, "a"),
				"customerAccountId", () -> generator.statementId(null, Instant.EPOCH),
				"authorizationId", () -> generator.subscriptionId(null, SubscriptionKind.ENERGY),
				"issueDateTime", () -> generator.statementId(PARENT_A, null),
				"kind", () -> generator.subscriptionId(PARENT_A, null));

		assertThat(calls).allSatisfy((field, call) -> assertThatIllegalArgumentException()
				.isThrownBy(call)
				.withMessageContaining(field));
		assertThat(List.<ThrowingCallable>of(
				() -> generator.usageSummaryId(null, "billing", START),
				() -> generator.electricPowerQualitySummaryId(null, "epqs-daily", START)))
				.allSatisfy(call -> assertThatIllegalArgumentException()
						.isThrownBy(call)
						.withMessageContaining("usagePointId"));
	}

	@Test
	void aSupplierKeyNeedsAScheme() {
		assertThat(List.of("12345", ":12345", "EIA:1", "eia:")).allSatisfy(key -> assertThatIllegalArgumentException()
				.isThrownBy(() -> generator.serviceSupplierId(key))
				.withMessageContaining("supplierKey"));
		assertThatIllegalArgumentException()
				.isThrownBy(() -> generator.serviceSupplierId("12345"))
				.withMessageContaining("{scheme}:{number}");
		assertThat(List.of("eia:12345", "mrets:ABC-1", "utility:sample-utility"))
				.allSatisfy(key -> assertThat(generator.serviceSupplierId(key)).isNotNull());
	}

	@Test
	void aBlankFeedHrefIsRejected() {
		assertThat(java.util.Arrays.asList(null, " ")).allSatisfy(href -> assertThatIllegalArgumentException()
				.isThrownBy(() -> generator.feedId(href))
				.withMessageContaining("feedHref"));
		assertThat(generator.feedId("https://datacustodian.example.com/DataCustodian/espi/1_1/resource/UsagePoint"
				+ "?published-min=2026-01-01T00:00:00Z")).isNotNull();
	}

	@ParameterizedTest
	@MethodSource("suppliedKeys")
	void messagesNeverContainTheKeyOrTheSecret(SuppliedKey key) {
		assertThat(List.of("zz9 secret-key", "zz9".repeat(key.maxLength() / 3 + 1))).allSatisfy(value -> assertThatIllegalArgumentException()
				.isThrownBy(() -> key.id().apply(generator, value))
				.withMessageNotContaining("zz9")
				.withMessageNotContaining(SECRET));
	}
}
