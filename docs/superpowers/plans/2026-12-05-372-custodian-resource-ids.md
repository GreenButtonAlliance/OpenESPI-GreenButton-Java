# #372 Custodian resource ids Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every ESPI resource id is `v5(custodianNamespace, "<Type>:" + nameSecret + ":" + key)`, built from a documented business key; no random or time-salted id remains.

**Architecture:** `CustodianIdGenerator` (#368) gains one method per resource; creators (DC back-channel, sample seed, export feeds, the Third Party's token store) call it with their key. `IdentifiedObject` loses its random default and refuses to persist without an id. The old href/time-salted generator methods and their dead callers are removed.

**Tech Stack:** Java 25, Spring Boot 4.0.1, JPA/Hibernate 7, JUnit 5 + AssertJ, Testcontainers (MySQL/PostgreSQL via `SharedContainers`).

**Spec:** `docs/superpowers/specs/2026-12-05-372-custodian-resource-ids-design.md`

> **Superseded for the summaries (PR #383 review, owner):** the UsageSummary and ElectricPowerQualitySummary keys are `{UsagePoint id}:{series key}:{start}`, so the signatures are `usageSummaryId(UUID usagePointId, String seriesKey, long billingPeriodStart)` and `electricPowerQualitySummaryId(UUID usagePointId, String seriesKey, long summaryIntervalStart)`. The spec table is authoritative; the plan's two-argument forms below are the original plan, kept as written.

## Global Constraints

- Name = `"<Type>:" + nameSecret + ":" + key`, in the custodian namespace `v5(DNS, espi.ids.custodian-domain)`; the one v5 routine is `EspiIdGeneratorService.uuid5(UUID, String)`.
- A key that contains another resource's id uses that id's lowercase `UUID.toString()`; `long` epoch-second fields are written in decimal; an `Instant` with `Instant.toString()`.
- Supplied keys (the part the utility provides): invisible characters stripped at both ends (`CustodianIdGenerator.normalizePartyId` rules); blank, longer than 64 characters, or a space/control/format character inside → `IllegalArgumentException`. Messages name the field, never the value or the secret.
- No v4 anywhere in ESPI resource or feed ids. Non-ESPI ids stay as they are: `StateServiceImpl`, the AS's ids, `SubscriptionFeedFetchEntity`, `Long`-keyed child tables.
- openespi-authserver does not change (it does not depend on openespi-common).
- Use the Edit tool for every source change (CLAUDE.md: never sed/awk). AssertJ: one chained assertion per object.
- Example ids ≥ 48 bits; lowercase UUIDs.
- Testcontainers tests run in WSL: `C:/Users/donal/AppData/Local/Temp/claude/s/956795645988/scratchpad/wmvn.sh <log> <mvn args>` (needs `JAVA_HOME=$HOME/.sdkman/candidates/java/25-tem`; propagates Maven's exit code). Never run Windows and WSL Maven at the same time. Pure unit tests may run with Windows `mvn`.
- Commits: subject carries `(#372)`; trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- **Checkpoint reviews (owner, 2026-12-05):** after Task 1 and after Task 3, a fresh reviewer (most capable model) reviews only the commits since the previous checkpoint against the spec and this plan. Execution stops there: every finding goes to the owner with a recommended resolution (fix, answer, or file) and nothing changes until the owner approves. The final whole-branch review and the PR's `/code-review high` cycle are unchanged.

## Review Focus

1. **A key pasted with a BOM, tab or non-breaking space** gives the same id as the clean key, for every supplied-key method, not only `partyId` → Task 1 `everySuppliedKeyIsNormalized`.
2. **A back-channel call with a blank or whitespace `correlation_id`** is refused with 400, never provisioned with a fallback id → Task 3 `aBlankCorrelationIdIsRefused` and the controller test.
3. **A second provisioning of the same grant** returns the same Authorization and Subscription ids and does not create rows (Spring Data `save` of an assigned id is a merge, so a derived-id collision would overwrite silently) → Task 3 `theSameCorrelationIdGivesTheSameIds`.
4. **A feed href with query parameters** (`published-min`, …) still gives a v5 id in the custodian namespace, and another custodian domain gives another id → Task 2 `feedIdsAreV5InTheCustodianNamespace`.
5. **An exception from any id method** contains neither the key nor the secret → Task 1 `messagesNeverContainTheKeyOrTheSecret`.

---

### Task 1: One id method per resource on `CustodianIdGenerator`

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/ids/CustodianIdGenerator.java`
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/ids/SubscriptionKind.java`
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/ids/CustodianIdGeneratorTest.java`

**Interfaces:**
- Produces (all `public UUID` on `CustodianIdGenerator`):
  `authorizationId(String grantKey)`, `subscriptionId(UUID authorizationId, SubscriptionKind kind)`,
  `applicationInformationId(String clientId)`, `usagePointId(String servicePointKey)`, `readingTypeId(String readingTypeKey)`,
  `meterReadingId(UUID usagePointId, String channelKey)`, `intervalBlockId(UUID meterReadingId, long intervalStart)`,
  `usageSummaryId(UUID usagePointId, long billingPeriodStart)`, `electricPowerQualitySummaryId(UUID usagePointId, long summaryIntervalStart)`,
  `localTimeParametersId(String timeConfigurationKey)`, `customerId(String customerNumber)`,
  `serviceSupplierId(String supplierKey)`, `customerAccountId(UUID serviceSupplierId, String accountId)`,
  `customerAgreementId(UUID serviceSupplierId, String agreementId)`, `serviceLocationId(String locationKey)`,
  `meterId(String deviceId)`, `endDeviceId(String deviceId)`, `statementId(UUID customerAccountId, Instant issueDateTime)`,
  `programDateIdMappingsId(String mappingKey)`, `feedId(String feedHref)`,
  `clientAuthorizationId(String registrationId, String principalName)` (the Third Party's own Authorization row; `principalName` null for client_credentials; key `registrationId` or `registrationId + ":" + principalName`, `<Type>` `Authorization`).
- Produces: `enum SubscriptionKind { ENERGY, CUSTOMER, BULK; public String key() }` → `"energy"`, `"customer"`, `"bulk"`.
- `retailCustomerId(String)` keeps its behaviour and messages; refactor it onto the shared private `requireKey(String field, String value)`.

- [ ] **Step 1: Write the failing tests** (same `generator` fixture: `example.com`, `SECRET`)

```java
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
            generator.usageSummaryId(up, 1735689600L),
            generator.electricPowerQualitySummaryId(up, 1735689600L),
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
            "4c3aa6c6-629f-5436-85a0-66e94c2c2820", "88ad5db9-0c97-5da2-8f29-88084b43d2b6",
            "0ccb768a-5d5a-5487-b088-1e8061a9c1ff", "af352181-b0da-5439-a7a6-fc3f193804b6",
            "04ee0f52-6f9d-5b67-a865-cfb0e82437c2", "075c075d-bb6e-5b25-80dc-adae84ee69ba",
            "4906a126-5ddc-5d52-8a84-f7e78464bf14", "eef7d688-9b38-5b29-968f-f76714ef0869",
            "03aa0f30-3d83-58e7-bf2e-3ddc67030110", "2d99aa06-4550-548f-b318-905cf87e1178",
            "aaccfb70-c534-500b-9dc6-01ea434c1376", "a8e3e956-0c14-5cd9-ba64-11273fc3d22c",
            "23030f22-e733-5a94-aa2b-022387a253dd", "27216d68-217e-509a-ad95-8ca4c05d8907",
            "74c7d904-dc46-5532-95c7-8fde59c38fc6", "55f671c6-4a59-5db3-aa24-bd43c12666b5");
}
```

(The vectors were computed with Python `uuid.uuid5` from the names above; RetailCustomer's existing vector `072c1666-…` reproduces with the same script.)

Also add, each one chained assertion:
- `everyIdIsVersion5LowercaseAndRepeatable` — a `@ParameterizedTest` over a `Function<CustodianIdGenerator, UUID>` per method: version 5, variant 2, `toString()` equals its lowercase, two generators with the same properties give the same id.
- `aDifferentDomainOrSecretGivesADifferentId` — same provider; `example.org`, and `SECRET + "x"`, each give a different id.
- `aDifferentKeyGivesADifferentId` — same provider with a second key.
- `childIdsDependOnTheirParent` — `intervalBlockId(mrA, t) != intervalBlockId(mrB, t)`; `usageSummaryId(upA, t) != usageSummaryId(upB, t)`; `customerAccountId(supA, "a") != customerAccountId(supB, "a")`.
- `everySuppliedKeyIsNormalized` — for each supplied-key method, `"\uFEFFk\t"` and `"\u00A0k "` give the id of `"k"`.
- `aBlankOverlongOrInnerSpaceKeyIsRejected` — for each supplied-key method: `null`, `" "`, 65 characters, `"a b"` → `IllegalArgumentException` whose message names the field (`grantKey`, `clientId`, `servicePointKey`, `readingTypeKey`, `channelKey`, `timeConfigurationKey`, `customerNumber`, `supplierKey`, `accountId`, `agreementId`, `locationKey`, `deviceId`, `mappingKey`, `registrationId`, `principalName`).
- `aNullParentIdOrInstantIsRejected` — `IllegalArgumentException` naming `usagePointId`, `meterReadingId`, `serviceSupplierId`, `customerAccountId`, `authorizationId`, `issueDateTime`, `kind`.
- `aSupplierKeyNeedsAScheme` — `"12345"` and `":12345"` rejected with a message containing `{scheme}:{number}`; `"eia:12345"`, `"mrets:ABC-1"`, `"utility:sample-utility"` accepted. Scheme pattern `[a-z][a-z0-9-]*`.
- `aBlankFeedHrefIsRejected` — `null`/`" "` → `IllegalArgumentException` naming `feedHref`; an href longer than 64 characters is accepted (not a supplied key).
- `messagesNeverContainTheKeyOrTheSecret` — for the rejected inputs above, `withMessageNotContaining(SECRET)` and not the offending key text (use a distinctive key such as `"zz9 secret-key"`).

- [ ] **Step 2: Run — Expected: compile failure (methods missing).**
Run: `mvn test -pl openespi-common -Dtest=CustodianIdGeneratorTest`

- [ ] **Step 3: Implement** the methods above on `CustodianIdGenerator` over one private `UUID id(String type, String key)` → `uuid5(custodianNamespace, type + ":" + nameSecret + ":" + key)`, plus `requireKey(field, value)` (normalize, then the three checks, returning the normalized key) and `requireParent(field, uuid)`. Class Javadoc: replace the RetailCustomer-only description with the naming table's rule and a pointer to the spec. `SubscriptionKind` in the same package.

- [ ] **Step 4: Run — Expected: PASS** (all old RetailCustomer tests still pass).

- [ ] **Step 5: Commit** `feat(common): an id method per ESPI resource on CustodianIdGenerator (#372)`

- [ ] **Checkpoint 1:** fresh review of `<branch base>..HEAD` (Task 1's commits): the naming rule, key validation, messages, the known-answer vectors against the spec's table. Stop for the owner's approval of every finding's resolution.

---

### Task 2: Feed ids in the custodian namespace

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/BaseExportService.java:308,378` and its nine subclasses in `service/impl/` (`ApplicationInformation`, `CustomerAccount`, `Customer`, `ElectricPowerQualitySummary`, `IntervalBlock`, `MeterReading`, `ReadingType`, `Usage`, `UsageSummary` `ExportService`)
- Modify tests constructing them: `CustomerDtoMarshallingTest`, `AtomFeedExportTest`, the seven `*ExportServiceTest` in `service/impl/`, DC `web/api/devtools/DevXmlSampleGenerator`
- Create: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/test/TestIds.java`
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/service/AtomFeedExportTest.java`

**Interfaces:**
- Consumes: `CustodianIdGenerator.feedId(String)`.
- Produces: `BaseExportService(CustodianIdGenerator ids)` (protected constructor); every subclass has a single public constructor taking `CustodianIdGenerator` (Spring injects it; they are `@Service`s).
- Produces: `TestIds` (common tests): `public static final CustodianIdGenerator GENERATOR` (domain `example.com`, secret `0123456789abcdef0123456789abcdef`, the `CustodianIdGeneratorTest` fixture); `public static UUID unique(String type)` → `GENERATOR`'s v5 of `type` and a fresh random key, for rows committed to the shared test database (test-only; never published). `TestDataBuilders` switches its private generator to `TestIds.GENERATOR`.

- [ ] **Step 1: Failing test** `feedIdsAreV5InTheCustodianNamespace` in `AtomFeedExportTest`: build a feed for `https://datacustodian.example.com/DataCustodian/espi/1_1/resource/UsagePoint?published-min=2026-01-01T00:00:00Z` with an export service on `TestIds.GENERATOR`; its id equals `"urn:uuid:" + TestIds.GENERATOR.feedId(thatHref)`, is version 5, and differs from the id built by a service on an `example.org` generator.
- [ ] **Step 2: Run — Expected: compile failure** (no such constructor). `mvn test -pl openespi-common -Dtest=AtomFeedExportTest`
- [ ] **Step 3: Implement**: the constructor, `feed.setId("urn:uuid:" + ids.feedId(feedHref))`, drop the static `ID_GENERATOR`; pass `TestIds.GENERATOR` in each test construction and the DC's generator bean in `DevXmlSampleGenerator` (read how it obtains its services first).
- [ ] **Step 4: Run** `mvn test -pl openespi-common -Dtest='*ExportService*Test,AtomFeedExportTest,CustomerDtoMarshallingTest'` — Expected: PASS. Then `mvn test-compile -pl openespi-datacustodian -am -q` — Expected: BUILD SUCCESS.
- [ ] **Step 5: Commit** `feat(common): feed ids in the custodian namespace (#372)`

---

### Task 3: DC Authorization and Subscription ids from the grant (security-sensitive)

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/impl/SubscriptionProvisioningServiceImpl.java:62,75-84,168-188,209-243`
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/service/impl/SubscriptionProvisioningServiceImplTest.java`
- Test: `openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/web/internal/backchannel/SubscriptionProvisioningControllerTest.java`

**Interfaces:**
- Consumes: `authorizationId(String)`, `subscriptionId(UUID, SubscriptionKind)`.
- Produces: the service depends on `CustodianIdGenerator` instead of `EspiIdGeneratorService`. Energy subscription → `ENERGY`, customer (FB_51) subscription → `CUSTOMER`. `correlation_id` is required: `validate` throws `IllegalArgumentException("correlation_id is required")`; the existing `@ExceptionHandler` maps it to 400. `hasCorrelationId` and its conditional branches go.

- [ ] **Step 1: Failing tests** (service test, with `TestIds.GENERATOR`):
  - `theAuthorizationIdIsDerivedFromTheCorrelationId` — result `authorizationId()` equals `GENERATOR.authorizationId(correlationId)`; resource subscription id `GENERATOR.subscriptionId(authId, ENERGY)`; customer subscription id `…CUSTOMER`.
  - `twoGrantsOfTheSameClientAndCustomerGetDifferentIds` — two correlation ids, same client and customer → all three ids differ.
  - `theSameCorrelationIdGivesTheSameIds` — second call (repository returns the first Authorization by `findByCorrelationId`) returns identical ids and `save` is called once.
  - `aBlankCorrelationIdIsRefused` — `@NullAndEmptySource` + `"  "` → `IllegalArgumentException` with message `correlation_id is required`; `authorizationRepository` never saves.
  - Controller test `aMissingCorrelationIdIs400` — POST without `correlation_id` → 400, body names `correlation_id`.
- [ ] **Step 2: Run** `mvn test -pl openespi-common -Dtest=SubscriptionProvisioningServiceImplTest` — Expected: FAIL (random/time-salted ids; blank id accepted).
- [ ] **Step 3: Implement** as in Interfaces. Update existing tests that sent no correlation id to send one.
- [ ] **Step 4: Run** the service test (Windows `mvn`), then `wmvn.sh <log> test -pl openespi-datacustodian -am -Dtest=SubscriptionProvisioningControllerTest -Dsurefire.failIfNoSpecifiedTests=false` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(common): Authorization and Subscription ids from the grant's correlation id; correlation_id required (#372)`

- [ ] **Checkpoint 2:** fresh review of the commits since Checkpoint 1 (Tasks 2–3), with the security focus of a `high` review on the back-channel: the 400 for a missing `correlation_id`, replay and collision handling, nothing of the key or secret in logs or responses. Stop for the owner's approval of every finding's resolution.

---

### Task 4: Sample seed from business keys

**Files:**
- Modify: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/sample/LocalSampleDataSeedRunner.java` (fields ~128, `run`, every `setId`, helper `id(String)` at ~398)
- Modify: `docs/LOCAL_TESTING.md:98`
- Test: `openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/sample/LocalSampleDataSeedRunnerTest.java`

**Interfaces:**
- Consumes: the Task 1 methods. The runner depends on `CustodianIdGenerator` (drop `EspiIdGeneratorService`).
- Produces: package-private `static final` sample keys: `SAMPLE_SUPPLIER_KEY = "utility:sample-utility"`, `SAMPLE_SERVICE_POINT_KEY = "sample-service-point-1"`, `SAMPLE_CHANNEL_KEY = "sample-channel-1"`, `SAMPLE_READING_TYPE_KEY = "sample-reading-type-1"`, `SAMPLE_TIME_CONFIGURATION_KEY = "sample-time-config-1"`, `SAMPLE_CUSTOMER_NUMBER = "sample-customer-1"`, `SAMPLE_LOCATION_KEY = "sample-premise-1"`, `SAMPLE_METER_DEVICE_ID = "sample-meter-1"`. ApplicationInformation uses `THIRD_PARTY_CLIENT_ID`; IntervalBlocks their interval start; UsageSummary its billing period start; the quality summary its summary interval start; CustomerAccount/Agreement their existing `SAMPLE-ACCT-0001`/`SAMPLE-AGR-0001` qualified by `serviceSupplierId(SAMPLE_SUPPLIER_KEY)`. Package-private `UUID usagePointId()` replaces `id("UsagePoint/1")` for the test.
- Ruling recorded in the plan: the ServiceSupplier row is **not** persisted (it has no repository yet, CLAUDE.md); its id is still derived so the account and agreement ids are final.

- [ ] **Step 1: Update the test first**: replace `runner.id("UsagePoint/1")` / `runner.id("IntervalBlock/" + n)` with the expected ids built from `TestIds`-style generator matching the test profile's properties (read the test's setup for its `EspiIdProperties`), e.g. `ids.usagePointId("sample-service-point-1")` and `ids.intervalBlockId(ids.meterReadingId(up, "sample-channel-1"), start)`; add `theSeedIdsAreBusinessKeyIdsNotHrefIds` asserting the customer account id equals `ids.customerAccountId(ids.serviceSupplierId("utility:sample-utility"), "SAMPLE-ACCT-0001")`.
- [ ] **Step 2: Run** `wmvn.sh <log> test -pl openespi-datacustodian -am -Dtest=LocalSampleDataSeedRunnerTest -Dsurefire.failIfNoSpecifiedTests=false` — Expected: FAIL (href ids).
- [ ] **Step 3: Implement**; keep the skip-if-the-UsagePoint-exists check (it is the existence check). `LOCAL_TESTING.md`: "the same ids" now come from fixed sample business keys in the custodian namespace (#372).
- [ ] **Step 4: Run** the same — Expected: PASS.
- [ ] **Step 5: Commit** `feat(datacustodian): sample seed ids from sample business keys (#372)`

---

### Task 5: Customer services never invent an id

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/customer/impl/{CustomerAccount,CustomerAgreement,Customer,EndDevice,Meter,ServiceLocation}ServiceImpl.java` (`save`)
- Test: the matching `*ServiceImplTest` / `*ServiceTest` under `openespi-common/src/test/java/.../service/customer/` (find with Glob; create a unit test where none covers `save`)

**Interfaces:**
- Produces: each `save(entity)` with `entity.getId() == null` throws `IllegalArgumentException("<Type> id is required: derive it with CustodianIdGenerator (#372)")` and saves nothing. The `EspiIdGeneratorService` dependency goes from the three services that had it.

- [ ] **Step 1: Failing test** per service, `aNewEntityWithoutAnIdIsRefused`: mock repository; `save(new XEntity())` → `IllegalArgumentException` containing `id is required`; `verifyNoInteractions(repository)`.
- [ ] **Step 2: Run** `mvn test -pl openespi-common -Dtest='*Customer*Service*Test,*EndDevice*Service*Test,*Meter*Service*Test,*ServiceLocation*Service*Test'` — Expected: FAIL.
- [ ] **Step 3: Implement**; existing tests that relied on the fallback set an id with `TestIds`.
- [ ] **Step 4: Run** the same — Expected: PASS.
- [ ] **Step 5: Commit** `fix(common): customer services refuse an entity without an id instead of a random or time-salted one (#372)`

---

### Task 6: Third Party's Authorization rows on its own generator

**Files:**
- Modify: `openespi-thirdparty/src/main/java/org/greenbuttonalliance/espi/thirdparty/oauth/EspiAuthorizationOAuth2AuthorizedClientService.java:28,74,80,177-184`
- Modify: `openespi-thirdparty/src/main/java/org/greenbuttonalliance/espi/thirdparty/config/SecurityConfiguration.java:25,185-195`
- Test: the service's existing test in `openespi-thirdparty/src/test/java/.../oauth/`

**Interfaces:**
- Consumes: `clientAuthorizationId(String registrationId, String principalName)`.
- Produces: the service's constructor takes `CustodianIdGenerator` in place of `EspiIdGeneratorService`; `authorizationId(registration, principalName)` returns `ids.clientAuthorizationId(registrationId, isClientCredentials ? null : principalName)`. One row per registration and principal, as today.

- [ ] **Step 1: Failing test** `theRowIdIsTheThirdPartysCustodianId`: with a generator for `thirdparty.dev.invalid` + the dev secret, the authorization_code row id equals `ids.clientAuthorizationId(regId, "alice")` and the client_credentials row id `ids.clientAuthorizationId(regId, null)`.
- [ ] **Step 2: Run** `mvn test -pl openespi-thirdparty -am -Dtest=EspiAuthorizationOAuth2AuthorizedClientService*Test -Dsurefire.failIfNoSpecifiedTests=false` — Expected: compile failure.
- [ ] **Step 3: Implement**; the bean method takes `CustodianIdGenerator` (already a bean via `EspiIdConfiguration` since #368 — confirm the TP imports it).
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(thirdparty): its Authorization rows use its own custodian id generator (#372)`

---

### Task 7: Remove the href and time-salted generators and their dead callers; docs

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/EspiIdGeneratorService.java` (keep only `public static UUID uuid5(UUID, String)` and its private helpers; final class, private constructor, no `@Service`)
- Modify: `IdentifiedObject.java:28,173-184` (delete `generateEspiCompliantId`)
- Modify: `SubscriptionService` / `SubscriptionServiceImpl` (delete `createSubscription`, no callers); `AuthorizationService` / `AuthorizationServiceImpl` (delete `createAuthorizationEntity`, no callers); `DtoExportService`, `DtoExportServiceImpl`, `DtoExportServiceFacade` (delete `createAtomFeed`, `createAtomEntry`, no callers, and the generator field); `SubscriptionEntity.java:131,141,246` (Javadoc and message point to `CustodianIdGenerator.subscriptionId`)
- Modify tests constructing `DtoExportServiceImpl` with a generator (`dto/customer/*DtoTest.java`, `config/SpringBootTestConfiguration.java`), `openespi-thirdparty/.../ThirdPartyApplication.java:41` comment
- Modify: `CLAUDE.md` ("RetailCustomer ids (#368)" → "Resource ids (#368, #372)": the rule, the key table pointer to the spec, "the secret is permanent once ids are published: changing it changes every id", `correlation_id` required on the back-channel); root `README.md` deployment/configuration section gets the same permanence sentence for `ESPI_IDS_NAME_SECRET` (add a short "Deployment settings" subsection if none exists)

**Interfaces:**
- Consumes: Tasks 2–6 removed every live caller.
- Produces: `grep -rn "generateEspiId\|generateEntityId\|generateSubscriptionId\|generateEspiCompliantId" --include=*.java .` (excluding `target`) prints nothing.

- [ ] **Step 1: Run the grep** above — Expected: only the definitions and the dead methods listed.
- [ ] **Step 2: Delete** as listed; compile: `mvn -q test-compile -pl openespi-common,openespi-datacustodian,openespi-thirdparty -am` — Expected: BUILD SUCCESS.
- [ ] **Step 3: Run the grep again** — Expected: no output.
- [ ] **Step 4: Run** `mvn test -pl openespi-common -Dtest='*DtoTest,*IdGenerator*Test,*Subscription*Test,*Authorization*Test'` — Expected: PASS.
- [ ] **Step 5: Commit** `refactor(common): remove the href and time-salted id generators and their dead callers; document the id rule (#372)`

---

### Task 8: No random default in `IdentifiedObject`; openespi-common tests

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/domain/common/IdentifiedObject.java:300-310`
- Create test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/domain/IdentifiedObjectIdGuardTest.java` (extends `AbstractMySqlIntegrationTest`)
- Modify: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/test/TestDataBuilders.java` first, then every openespi-common test the run reports

**Interfaces:**
- Produces: the protected no-arg constructor leaves `id` null; `@PrePersist protected void requireAssignedId()` throws `IllegalStateException(getClass().getSimpleName() + " id must be assigned before persisting: derive it with CustodianIdGenerator (#372)")`.

- [ ] **Step 1: Failing test** `IdentifiedObjectIdGuardTest.persistingWithoutAnIdFails`: `new UsagePointEntity()` has `getId() == null` and `usagePointRepository.save(it)` throws (root cause `IllegalStateException` containing `id must be assigned before persisting`); and `aPersistedEntityKeepsItsAssignedId` with `TestIds.unique("UsagePoint")`.
- [ ] **Step 2: Run** `wmvn.sh <log> test -pl openespi-common -Dtest=IdentifiedObjectIdGuardTest` — Expected: FAIL (`getId()` is a random v4).
- [ ] **Step 3: Implement** the constructor change and the guard. Note: `save` of a null-id entity calls `persist` (so the guard fires); verify in the test, not by assumption.
- [ ] **Step 4: Run the full common suite** `wmvn.sh <log> test -pl openespi-common` and fix each failure: in `TestDataBuilders` set ids with `TestIds.unique(type)` (one change fixes many tests), elsewhere add `setId(TestIds.unique("<Type>"))` or a deterministic `TestIds.GENERATOR` id where the test asserts on it. Use Edit per file. Expected at the end: BUILD SUCCESS, same test count as before plus the new tests.
- [ ] **Step 5: Commit** `feat(common): an ESPI resource without an assigned id cannot be persisted; tests use TestIds (#372)`

---

### Task 9: DataCustodian and Third Party tests on assigned ids

**Files:**
- Create if needed: `openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/TestIds.java`, `openespi-thirdparty/src/test/java/org/greenbuttonalliance/espi/thirdparty/TestIds.java` (same shape as common's; common's test classes are not shared, no test-jar)
- Modify: every DC and TP test the runs report; `openespi-thirdparty/src/main/java/.../utils/factories/Factory.java` (test-only factory in main: set ids with a caller-supplied generator or move into the TP tests, whichever is smaller)

**Interfaces:**
- Consumes: Task 8's null default.
- Ruling recorded in the plan: the live TP placeholders (`AdministratorController:67,75`, `MeterReadingController:52-53`, `UsagePointController:157`) build entities for a view and never persist or publish them, so they keep a null id; they are legacy controllers to port or delete (CLAUDE.md), not #372. If a run shows one is persisted, rule on it in the ledger.

- [ ] **Step 1: Run** `wmvn.sh <log> test -pl openespi-datacustodian,openespi-thirdparty -am` — Expected: failures from null ids (record the list in the ledger).
- [ ] **Step 2: Fix each** with `TestIds` (Edit per file).
- [ ] **Step 3: Run the whole build** `wmvn.sh <log> verify` — Expected: BUILD SUCCESS for every module, including openespi-authserver.
- [ ] **Step 4: Run the performance suite** `wmvn.sh <log> test -pl openespi-common -Dgroups=performance` — Expected: PASS.
- [ ] **Step 5: Commit** `test(datacustodian,thirdparty): assign ids from TestIds now that there is no random default (#372)`

---

## After the tasks

Open the PR (`feat: custodian-namespace UUID v5 ids for every ESPI resource (#372)`, body ends with the Claude Code line) and run `/code-review high <PR>`: Task 3 changes the back-channel.
