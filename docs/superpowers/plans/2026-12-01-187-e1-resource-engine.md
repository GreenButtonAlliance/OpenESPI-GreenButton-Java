# #187 E1 Resource Engine (first PR) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One `ResourceFbPolicy` decides every ESPI Function Block (FB) gate and FB-based link choice, and one engine serves the six usage resources through thin controllers, with no change to paths, status codes, challenges or XML.

**Architecture:** `EspiResource` and `ResourceFbPolicy` (plain Java, openespi-common `common/scope/`) hold the FB rule per resource. The Data Custodian builds its `SecurityConfiguration` gates and `SubscriptionAccess` grants from the policy. A `ResourceEngine` (openespi-datacustodian `web/api/`) implements the ROOT collection, ROOT entry and RetailCustomer XPath collection for any `UsageResource` descriptor, reusing `SubscriptionAccess` (rows) and `UsageEntries` (links); each usage controller keeps its mappings and OpenAPI annotations and delegates. `BatchSubscriptionController` becomes `UsageSubscriptionController`, gated by the policy.

**Tech Stack:** Java 25, Spring Boot 4.2, Spring Security 7 (`AuthorizationManager`), JUnit 5, AssertJ, MockMvc, `EspiXmlSchemaValidator`.

**Spec:** GitHub issue #187 (rewritten 2026-12-01), "Decisions" and "Scope of the first PR". Owner rulings of 2026-12-01: new branch from `main`; shared engine with thin controllers; a Subscription controller per domain, `UsageSubscriptionController` (`Batch/Subscription/{subscriptionId}`, `espi.xsd`) now and `CustomerSubscriptionController` (`Batch/RetailCustomer/{retailCustomerId}`, `customer.xsd`) with #313. Owner rulings of 2026-12-02: **the policy is finished in this branch for #313** (`STATEMENT` on FB_51 + FB_71 with `FB_71` added to `FunctionBlock` from #358; a gate for each RetailCustomer XPath customer path; the `Batch/RetailCustomer` gate), so #313 adds endpoints and descriptions only; **`Batch/RetailCustomer/{retailCustomerId}` is opened by FB_51 alone** (the feed's contents still follow each resource's FB, in #313); **every customer resource, and Statement, is gated on FB_51 plus its own FB, not FB_53** (owner ruling 2026-12-02, after checking REQ.21 v4.1: p. 161-162 ties the Retail Customer resources and `customerResourceUri` to FB_51 in the scope; the ScopeFBTerms table, p. 62-64, defines FB_51 "Common (Retail Customer)" and FB_53 "Connect My Data (Retail Customer)" with no rule that a request needs FB_53; Table 1, p. 165, lists Common and Connect My Data FBs only as example scope members; the GBA DMD validator has `FB_51.xsl` and one file per customer resource, but no `FB_53.xsl`). The FB_53 base on `main` came from code written before June 2026, with no cited source.

**Branch:** `feature/187-e1-resource-engine` (from `main` 4a7b0b4e). Starting material from the deleted June branch (commit 8b5b1a04) is saved under the session scratchpad `e1-old/`: `EspiResource.java`, `ResourceFbPolicy.java`, `ResourceFbPolicyTest.java`. Copy and adapt them in Task 1; do not apply the June `SecurityConfiguration` diff (it predates #286, #290, #316).

## Global Constraints

- **Behaviour unchanged:** every existing test in openespi-datacustodian passes without modification, except tests that reference a class this plan renames (`BatchSubscriptionController` → `UsageSubscriptionController`), which change only that name. Three deliberate changes, all from the 2026-12-02 rulings: **the customer gates take FB_51 instead of FB_53** (a token with FB_53 + FB_54 and no FB_51 loses Customer; one with FB_51 + FB_54 gains it; existing tests that grant `FB_53` for a customer resource change that authority to `FB_51` and nothing else); `FB_71` is a known Function Block (so a scope with FB_71 is no longer UNKNOWN and the DC consent screen offers it as a customer choice, like FB_54-62), and a RetailCustomer XPath customer path deeper than Customer needs its own resource's FB instead of FB_53 + FB_54 (no endpoint serves those paths yet, so no response changes).
- No resource is addressed through `/Subscription/{id}/...` (#290). Paths stay exactly as on `main`.
- `limit` / `offset` stay on ROOT collections, for the DataCustodian admin only (`@RequestParam(defaultValue = "50") int limit`, `@RequestParam(defaultValue = "0") int offset`).
- Every ESPI response is `application/atom+xml` (`MediaType.APPLICATION_ATOM_XML`).
- `ResourceFbPolicy` is plain Java: no Spring imports. The DataCustodian admin override (`SCOPE_DataCustodian_Admin_Access`) stays outside the policy.
- The `@Transactional(readOnly = true)` on each controller stays (open-in-view is off; entries read lazy collections).
- Tests use one AssertJ chain per object (CLAUDE.md).
- Edit files with the Edit tool, never sed or awk (CLAUDE.md).
- Commits: Conventional Commits with `(#187)`, ending `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Docker-backed tests run in WSL; the DC suite: `mvn install -DskipTests -pl openespi-datacustodian -am && mvn verify -pl openespi-datacustodian` (run from WSL).

## Review Focus

1. **A token with FB_29 (temperature) and FB_4 only.** Usage resources accept it (FB_29 is a commodity FB), `Batch/Subscription` refuses it with 403 (FB_29 has no service kind). The policy must keep two different rules; test in Task 1 (`usageData` true, `usageSubscription` false) and in Task 2 (MockMvc: `/UsagePoint` 200, `/Batch/Subscription/{id}` 403).
2. **Rule order in `SecurityConfiguration`.** The summary and power-quality matchers (including `/RetailCustomer/*/UsagePoint/*/UsageSummary/**`) must still come before the broad usage matcher, or a summary-only token loses its XPath summaries. Test in Task 2: a token with FB_15 only gets 200 (not 403) on the XPath UsageSummary collection of its own UsagePoint.
3. **An empty collection.** A customer token whose subscription has no rows of a resource still gets a 200 feed named after the resource (`buildFeedOf` uses the resource name when there is no entry). Test in Task 3: the engine's collection with an empty list produces a feed whose title is the descriptor's feed title.
4. **The admin's paging parameters on a customer token.** `limit`/`offset` are ignored for a customer token (it gets every row it may read). Test in Task 3: a non-admin reader with `limit=1` gets all its rows.
5. **`Batch/RetailCustomer` caught by the usage rule.** The usage matcher includes `/espi/1_1/resource/Batch/**`; if the new `Batch/RetailCustomer` matcher is placed after it, a usage token opens the customer batch. Test in Task 2 (`theCustomerBatchNeedsFb51AndIsNotTakenByTheUsageBatchRule`).
6. **The feed and entry self hrefs keep the request's form.** ROOT entry `self` and the base for links come from the request URI (`ServletUriComponentsBuilder.fromCurrentRequestUri()`), so a request through a proxy prefix keeps it. The existing `FeedEndpointsIntegrationTest` and `CommittedDataUsageFeedIntegrationTest` pin the hrefs; they must pass unmodified (Tasks 4 and 5).

---

## File Structure

**openespi-common** (`src/main/java/org/greenbuttonalliance/espi/common/scope/`):
- Create `EspiResource.java`: the ESPI resources and their path names.
- Create `ResourceFbPolicy.java`: the FB rule per resource, plus the usage-data and usage-subscription rules.
- Test `src/test/java/.../common/scope/ResourceFbPolicyTest.java`.

**openespi-datacustodian** (`src/main/java/org/greenbuttonalliance/espi/datacustodian/`):
- Create `config/GrantedFunctionBlocks.java`: `FB_<n>` authorities → `Set<Integer>`.
- Modify `config/SecurityConfiguration.java`: gates from the policy.
- Modify `config/UsageFunctionBlockAuthorities.java`: lists derived from the policy, no FB ids of its own.
- Modify `web/api/SubscriptionAccess.java`: grants from the policy.
- Create `web/api/UsageResource.java`: the descriptor record.
- Create `web/api/UsageResources.java`: the six descriptors, one bean.
- Create `web/api/ResourceEngine.java`: collection, entry, XPath collection.
- Modify the six usage controllers to delegate to the engine.
- Rename `web/api/BatchSubscriptionController.java` → `web/api/UsageSubscriptionController.java`.
- Tests under `src/test/java/.../datacustodian/config/` and `.../web/api/`.

**Docs:** `CLAUDE.md` ("REST API Structure").

---

### Task 1: `EspiResource` and `ResourceFbPolicy` in openespi-common

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/scope/FunctionBlock.java:111` (add `FB_71`)
- Modify: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/scope/FunctionBlockTest.java` (only if it pins the FB count or the last FB)
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/scope/EspiResource.java` (start from `e1-old/EspiResource.java`)
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/scope/ResourceFbPolicy.java` (start from `e1-old/ResourceFbPolicy.java`)
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/scope/ResourceFbPolicyTest.java` (start from `e1-old/ResourceFbPolicyTest.java`)

**Interfaces:**
- Produces:
  - `FunctionBlock.FB_71(71, FunctionBlockCategory.CUSTOMER_PII, "Retail Customer Billing Statement")`, after `FB_70`. Update the `FunctionBlock` Javadoc that says the customer FBs are 54-62 to say 54-62 and 71.
  - `enum EspiResource` with the June constants (`USAGE_POINT`, `METER_READING`, `READING_TYPE`, `INTERVAL_BLOCK`, `USAGE_SUMMARY`, `ELECTRIC_POWER_QUALITY_SUMMARY`, `LOCAL_TIME_PARAMETERS`, `PROGRAM_ID_MAPPINGS`, `CUSTOMER`, `CUSTOMER_ACCOUNT`, `CUSTOMER_AGREEMENT`, `SERVICE_LOCATION`, `SERVICE_SUPPLIER`, `METER`, `END_DEVICE`, `PROGRAM_DATE_ID_MAPPINGS`) plus **`STATEMENT`**, and a new `String pathName()` (`"UsagePoint"`, `"MeterReading"`, `"ReadingType"`, `"IntervalBlock"`, `"UsageSummary"`, `"ElectricPowerQualitySummary"`, `"LocalTimeParameters"`, `"ProgramIdMappings"`, `"Customer"`, `"CustomerAccount"`, `"CustomerAgreement"`, `"ServiceLocation"`, `"ServiceSupplier"`, `"Meter"`, `"EndDevice"`, `"ProgramDateIdMappings"`, `"Statement"`).
  - `final class ResourceFbPolicy` (stateless; public no-arg constructor) with:
    - `boolean isAuthorized(EspiResource resource, Set<Integer> grantedFbs)`: the June switch with the customer base changed from FB_53 to **FB_51** (`FB_CUSTOMER_BASE = 51`, Javadoc "FB_51 Common (Retail Customer)", citing REQ.21 v4.1 p. 161-162), plus `STATEMENT` → FB_51 and FB_71.
    - `boolean customerSubscription(Set<Integer> grantedFbs)`: FB_51 alone (the `Batch/RetailCustomer/{retailCustomerId}` gate).
    - `boolean usageData(Set<Integer> grantedFbs)`: FB_4 and a commodity FB (the June `requiresEnergyIntervalBase`, renamed).
    - `boolean usageSubscription(Set<Integer> grantedFbs)`: FB_4 and a commodity FB **with a service kind** (`FunctionBlock.getServiceKind().isPresent()`, i.e. FB_5-FB_11; not FB_29).
    - `static Set<Integer> usageSummaryFbs()` → `{15, 16, 27, 28}`; `static Set<Integer> powerQualityFbs()` → `{17}`; `static Set<Integer> commodityFbs()`; `static Set<Integer> serviceCommodityFbs()`; `static int intervalMeteringFb()` → `4`.

- [ ] **Step 1: Write the failing tests** in `ResourceFbPolicyTest` (keep the June truth-table tests, adapted to the renamed method) and add:

```java
@Test
void temperatureCountsForUsageDataButNotForTheUsageSubscription() {
    assertThat(policy).returns(true, p -> p.usageData(Set.of(4, 29)))
            .returns(false, p -> p.usageSubscription(Set.of(4, 29)))
            .returns(true, p -> p.usageSubscription(Set.of(4, 5)))
            .returns(true, p -> p.usageSubscription(Set.of(4, 11)))
            .returns(false, p -> p.usageSubscription(Set.of(5)));
}

@Test
void theFbListsMatchTheGatesOnMain() {
    assertThat(ResourceFbPolicy.usageSummaryFbs()).containsExactlyInAnyOrder(15, 16, 27, 28);
    assertThat(ResourceFbPolicy.powerQualityFbs()).containsExactly(17);
    assertThat(ResourceFbPolicy.serviceCommodityFbs()).containsExactlyInAnyOrder(5, 6, 7, 8, 9, 10, 11);
    assertThat(ResourceFbPolicy.commodityFbs()).contains(5, 10, 11, 29).doesNotContain(4);
}

@Test
void customerResourcesNeedFb51NotFb53() {
    assertThat(policy).returns(true, p -> p.isAuthorized(EspiResource.CUSTOMER, Set.of(51, 54)))
            .returns(false, p -> p.isAuthorized(EspiResource.CUSTOMER, Set.of(53, 54)))
            .returns(true, p -> p.isAuthorized(EspiResource.METER, Set.of(51, 60)))
            .returns(false, p -> p.isAuthorized(EspiResource.METER, Set.of(51, 54)));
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
            .returns(false, p -> p.customerSubscription(Set.of()));
}

@Test
void everyResourceHasItsPathName() {
    assertThat(EspiResource.ELECTRIC_POWER_QUALITY_SUMMARY.pathName()).isEqualTo("ElectricPowerQualitySummary");
    assertThat(Arrays.stream(EspiResource.values()).map(EspiResource::pathName)).doesNotHaveDuplicates();
}
```

- [ ] **Step 2: Run** `mvn test -pl openespi-common -Dtest=ResourceFbPolicyTest` (WSL). Expected: compilation failure (classes missing).
- [ ] **Step 3: Implement** `EspiResource` and `ResourceFbPolicy` from the June files with the interface above. Commodity and service-commodity sets come from `FunctionBlock.values()` (`FunctionBlockCategory.COMMODITY`, `getServiceKind().isPresent()`), never literal lists. Keep the June Javadoc where still true; drop references to `/Subscription/{id}` XPath forms.
- [ ] **Step 4: Run** the test again. Expected: PASS. Then `mvn test -pl openespi-common` (WSL). Expected: all pass.
- [ ] **Step 5: Commit**

```bash
git add openespi-common/src/main/java/org/greenbuttonalliance/espi/common/scope openespi-common/src/test/java/org/greenbuttonalliance/espi/common/scope
git commit -m "feat(common): EspiResource and ResourceFbPolicy, one FB rule per ESPI resource; customer resources on FB_51; FB_71 Billing Statement (#187, #358)"
```

---

### Task 2: The Data Custodian's FB gates and grants from the policy

**Files:**
- Create: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/config/GrantedFunctionBlocks.java`
- Modify: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/config/SecurityConfiguration.java:100-231`
- Modify: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/config/UsageFunctionBlockAuthorities.java`
- Modify: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/api/SubscriptionAccess.java:116-130`
- Test: `openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/config/GrantedFunctionBlocksTest.java`
- Test: `openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/config/ResourceFbGatesTest.java`
- Modify (FB_53 → FB_51 only): `openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/web/api/CustomerRESTControllerTest.java:84-116`, `.../web/api/SubscriptionResourceScopingIntegrationTest.java:341`

**Interfaces:**
- Consumes: `ResourceFbPolicy`, `EspiResource` (Task 1).
- Produces:
  - `final class GrantedFunctionBlocks` with `static Set<Integer> of(Authentication authentication)`: the ids of the `FB_<n>` authorities (`n` all digits); others ignored; `null` → empty set.
  - A `ResourceFbPolicy` bean (`@Bean ResourceFbPolicy resourceFbPolicy()` in `SecurityConfiguration`), injected where needed.
  - In `SecurityConfiguration`, one private helper `AuthorizationManager<RequestAuthorizationContext> fbGate(AuthorizationManager<RequestAuthorizationContext> admin, Predicate<Set<Integer>> rule)` = admin OR `rule.test(GrantedFunctionBlocks.of(auth))`. Every FB gate is `fbGate(admin, fbs -> policy.isAuthorized(EspiResource.X, fbs))`, `fbGate(admin, policy::usageData)`, `fbGate(admin, policy::usageSubscription)` or `fbGate(admin, policy::customerSubscription)`.
  - **Tests that change** (customer gate FB_53 → FB_51, nothing else): `CustomerRESTControllerTest` lines 84-116 (the authorities and the display names that say FB_53 become FB_51; the "base alone" test grants `FB_51`), and `SubscriptionResourceScopingIntegrationTest:341` (`"FB_53"` → `"FB_51"`). `ScopeResolverTest:124` is not an FB gate test and keeps `FB_53`. Update the `SecurityConfiguration` comments that call FB_53 the customer base.
  - **New customer matchers** (owner ruling 2026-12-02), GET only, placed before the existing customer rules, deepest path first. The tree is REQ.21 v4.1 p. 168 (Customer → CustomerAccount → CustomerAgreement → ServiceLocation / ServiceSupplier / ProgramDateIdMappings; ServiceLocation → EndDevice / Meter). Statement is missing from that p. 168 table (an inconsistency in the standard), but REQ.21.4.3.1.1.10 (p. 130-131) defines it: `up` = the root `cust-feed/Statement`, `related` = its Customer (`cust-entry/Customer`, required), and optionally its CustomerAccount(s), CustomerAgreement(s) and UsageSummary(s); `cust:Customer` (REQ.21.4.3.1.1.2, p. 123) links `cust-feed/Statement` + `cust-entry/Statement`. The GBA UML model (`GBCMDUmlModel_ver1.1.qea`) agrees: `Customer 1 «link» 0..* Statement`. So Statement's XPath parent is Customer, as below; confirm the path spelling against the "DC Customer XPath APIs" sheet of `D:\Downloads\OpenESPI\API Website\Summary of API Website Usage & Customer API entries.xlsx`:

| Path pattern (under `/espi/1_1/resource`) | Gate |
|---|---|
| `/Batch/RetailCustomer/**` | `policy::customerSubscription` (FB_51); **before** the usage rule's `/espi/1_1/resource/Batch/**` |
| `/Statement/**` | `STATEMENT` |
| `/RetailCustomer/*/Customer/*/CustomerAccount/*/CustomerAgreement/*/ServiceLocation/*/Meter/**` | `METER` |
| `/RetailCustomer/*/Customer/*/CustomerAccount/*/CustomerAgreement/*/ServiceLocation/*/EndDevice/**` | `END_DEVICE` |
| `/RetailCustomer/*/Customer/*/CustomerAccount/*/CustomerAgreement/*/ServiceLocation/**` | `SERVICE_LOCATION` |
| `/RetailCustomer/*/Customer/*/CustomerAccount/*/CustomerAgreement/*/ServiceSupplier/**` | `SERVICE_SUPPLIER` |
| `/RetailCustomer/*/Customer/*/CustomerAccount/*/CustomerAgreement/*/ProgramDateIdMappings/**` | `PROGRAM_DATE_ID_MAPPINGS` |
| `/RetailCustomer/*/Customer/*/CustomerAccount/*/CustomerAgreement/**` | `CUSTOMER_AGREEMENT` |
| `/RetailCustomer/*/Customer/*/CustomerAccount/**` | `CUSTOMER_ACCOUNT` |
| `/RetailCustomer/*/Customer/*/Statement/**` | `STATEMENT` |
| `/RetailCustomer/*/Customer/**` (exists on `main`) | `CUSTOMER` |
  - `UsageFunctionBlockAuthorities.USAGE_SUMMARY`, `POWER_QUALITY`, `COMMODITY`, `SERVICE_COMMODITY`, `USAGE_DATA` keep their names and values but are derived from the policy's static sets (`"FB_" + id`); `INTERVAL_METERING` = `"FB_" + ResourceFbPolicy.intervalMeteringFb()`.
  - `SubscriptionAccess.grants(...)` computes its usage-summary and power-quality flags with `policy.isAuthorized(EspiResource.USAGE_SUMMARY, fbs)` and `policy.isAuthorized(EspiResource.ELECTRIC_POWER_QUALITY_SUMMARY, fbs)`; the service kinds stay `UsageFunctionBlockAuthorities.serviceKinds(authentication)`.

- [ ] **Step 1: Write the failing tests.**
  - `GrantedFunctionBlocksTest`: `FB_4`, `FB_29`, `SCOPE_DataCustodian_Admin_Access`, `FB_x`, `ROLE_USER` → `{4, 29}`; `null` → empty.
  - `ResourceFbGatesTest` (`extends AbstractControllerMockTest`, MockMvc with `SecurityMockMvcRequestPostProcessors.opaqueToken().authorities(...)`), one test per Review Focus item 1 and 2, plus the PII gate:

```java
@Test
void temperatureAloneReadsUsageButNotTheUsageSubscription() throws Exception {
    // FB_4 + FB_29: usage gate open (200 or 403 from row access, never the FB gate's 403 with insufficient_scope)
    // Batch/Subscription: 403 with WWW-Authenticate error="insufficient_scope"
}

@Test
void aSummaryOnlyTokenReachesItsXPathSummariesPastTheUsageRule() throws Exception { /* FB_15 only: not refused by the FB gate */ }

@Test
void aCustomerResourceNeedsFb51AndItsOwnFb() throws Exception {
    // /Customer with FB_54 only: 403; with FB_53+FB_54: 403; with FB_51+FB_54: not refused by the FB gate
}

@Test
void theCustomerBatchNeedsFb51AndIsNotTakenByTheUsageBatchRule() throws Exception {
    // /Batch/RetailCustomer/{retailCustomerId} (a 48-bit id) with FB_4+FB_5 (passes the usage rule): 403 insufficient_scope
    // with FB_51 only: not refused by the FB gate (404: no endpoint until #313)
}

@Test
void aDeepCustomerXPathNeedsItsOwnResourceFb() throws Exception {
    // .../CustomerAgreement/{agreementId}/ServiceLocation/{serviceLocationId}/Meter (UUID v5 ids) with FB_51+FB_54 only: 403
    // with FB_51+FB_60: not refused by the FB gate (404: no endpoint until #313)
}
```

  Assert the FB gate's refusal by status 403 **and** `WWW-Authenticate` containing `error="insufficient_scope"`; assert "not refused by the FB gate" by status not 403, or by a 403 from row access whose challenge is the same (use the existing `EspiErrorResponses` helpers to tell them apart; if they cannot be told apart, stub the repositories so row access passes and expect 200).
- [ ] **Step 2: Run** `mvn test -pl openespi-datacustodian -Dtest='GrantedFunctionBlocksTest,ResourceFbGatesTest'` (WSL). Expected: compilation failure.
- [ ] **Step 3: Implement** `GrantedFunctionBlocks`, the policy bean, `fbGate`, and replace each gate built from `UsageFunctionBlockAuthorities` lists or `piiGate(...)` with a policy gate. Keep every `requestMatchers(...)` path and its order exactly as on `main`. `piiGate` is removed. Derive the `UsageFunctionBlockAuthorities` lists from the policy. Change `SubscriptionAccess.grants` as above.
- [ ] **Step 4: Run** the two tests, then the whole DC suite (WSL). Expected: all pass, existing tests unmodified.
- [ ] **Step 5: Commit**

```bash
git add openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/config openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/api/SubscriptionAccess.java openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/config
git commit -m "refactor(datacustodian): FB gates and subscription grants from ResourceFbPolicy (#187)"
```

---

### Task 3: `UsageResource` descriptor and `ResourceEngine`

**Files:**
- Create: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/api/UsageResource.java`
- Create: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/api/ResourceEngine.java`
- Test: `openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/web/api/ResourceEngineTest.java`

**Interfaces:**
- Consumes: `EspiResource` (Task 1); `SubscriptionAccess` / `SubscriptionAccess.Reader`, `UsageEntries`, `BaseExportService` and `BaseExportService.FeedEntry` (existing).
- Produces:

```java
/** How the engine serves one usage resource. */
public record UsageResource<E extends IdentifiedObject>(
        EspiResource resource,
        String feedTitle,                                  // e.g. "MeterReading Feed", as on main
        BaseExportService exportService,
        Function<Pageable, List<E>> adminPage,             // repository.findAll(page).getContent()
        Function<SubscriptionAccess.Reader, List<E>> readable,           // e.g. Reader::meterReadings
        BiFunction<SubscriptionAccess.Reader, UUID, E> find,             // e.g. Reader::meterReading (404 inside)
        EntryBuilder<E> entry) {

    @FunctionalInterface
    public interface EntryBuilder<E> {
        BaseExportService.FeedEntry build(SubscriptionAccess.Reader reader, String base, E entity);
    }
}

@Component
public class ResourceEngine {
    public ResourceEngine(SubscriptionAccess subscriptionAccess) { ... }

    /** ROOT collection: the admin gets PageRequest.of(offset, limit); anyone else every row it may read. */
    public <E extends IdentifiedObject> ResponseEntity<byte[]> collection(UsageResource<E> resource, int limit,
            int offset, Authentication authentication);

    /** ROOT entry: the resource's find (404 when the token may not read it). */
    public <E extends IdentifiedObject> ResponseEntity<byte[]> entry(UsageResource<E> resource, UUID id,
            Authentication authentication);

    /** A RetailCustomer XPath collection: the rows chosen by the caller from the reader. */
    public <E extends IdentifiedObject> ResponseEntity<byte[]> collectionOf(UsageResource<E> resource,
            Authentication authentication, Function<SubscriptionAccess.Reader, List<E>> rows);
}
```

  The engine does exactly what the controllers do on `main`: `feedHref = ServletUriComponentsBuilder.fromCurrentRequestUri().toUriString()`, `base = UsageEntries.resourceBase(feedHref)` (for an entry, the base from the request URI), `exportService.buildFeedOf(feedHref, resource.resource().pathName(), resource.feedTitle(), entries)` or `exportService.buildEntry(entry)`, `exportService.exportDto(dto, out)`, `ResponseEntity.ok().contentType(MediaType.APPLICATION_ATOM_XML).body(bytes)`. The `Reader` is fetched once per request with `subscriptionAccess.reader(authentication)`. The engine is not `@Transactional`; the controllers stay `@Transactional(readOnly = true)`.

- [ ] **Step 1: Write the failing tests** in `ResourceEngineTest` (plain unit test with Mockito mocks of `SubscriptionAccess`, `Reader`, a `BaseExportService` and a `MockHttpServletRequest` bound with `RequestContextHolder`):
  - `adminCollectionIsPaged`: reader admin, `limit=2, offset=1` → `adminPage` called with `PageRequest.of(1, 2)`; `readable` never called.
  - `customerCollectionIgnoresPaging` (Review Focus 4): non-admin, `limit=1` → `readable` called, every row is passed to `buildFeedOf`, `adminPage` never called.
  - `emptyCollectionIsAFeedNamedAfterTheResource` (Review Focus 3): `readable` → empty list → `buildFeedOf(feedHref, "MeterReading", "MeterReading Feed", List.of())`.
  - `entryUsesFind`: `find` returns an entity → `buildEntry` gets the `FeedEntry` from `entry.build(reader, base, entity)`; response content type `application/atom+xml`.
  - `xpathCollectionUsesTheGivenRows`: `collectionOf(..., r -> rows)` → those rows, no paging.
- [ ] **Step 2: Run** `mvn test -pl openespi-datacustodian -Dtest=ResourceEngineTest` (WSL). Expected: compilation failure.
- [ ] **Step 3: Implement** `UsageResource` and `ResourceEngine` with the interface above.
- [ ] **Step 4: Run** the test. Expected: PASS.
- [ ] **Step 5: Commit**

```bash
git add openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/api/UsageResource.java openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/api/ResourceEngine.java openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/web/api/ResourceEngineTest.java
git commit -m "feat(datacustodian): ResourceEngine serves any described usage resource (#187)"
```

---

### Task 4: The six usage controllers on the engine

**Files:**
- Create: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/api/UsageResources.java`
- Modify: `UsagePointController.java`, `MeterReadingController.java`, `ReadingTypeRESTController.java`, `IntervalBlockRESTController.java`, `UsageSummaryRESTController.java`, `ElectricPowerQualitySummaryRESTController.java` (all in `web/api/`)
- Test: `openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/web/api/UsageResourcesSchemaTest.java`

**Interfaces:**
- Consumes: `UsageResource`, `ResourceEngine` (Task 3); the repositories, export services and `UsageEntries` methods each controller uses on `main`.
- Produces: `@Component class UsageResources` with six getters returning `UsageResource<...>`: `usagePoints()`, `meterReadings()`, `readingTypes()`, `intervalBlocks()`, `usageSummaries()`, `qualitySummaries()`. Feed titles exactly as on `main` (`"UsagePoint Feed"`, `"MeterReading Feed"`, `"ReadingType Feed"`, `"IntervalBlock Feed"`, `"UsageSummary Feed"`, and the ElectricPowerQualitySummary title the controller uses on `main`). Entry builders: `usageEntries::usagePoint`, `usageEntries::meterReading`, `usageEntries::readingType`, and for the three whose `UsageEntries` method takes no reader, `(reader, base, e) -> usageEntries.intervalBlock(base, e)` (likewise `usageSummary`, `qualitySummary`).

Each controller keeps its class name, `@RestController`, `@RequestMapping("/espi/1_1/resource")`, `@Tag`, `@SecurityRequirement`, `@Transactional(readOnly = true)`, every `@GetMapping` path and `produces`, every `@Operation` / `@ApiResponse` / `@Parameter`, and its method names and parameters. Each method body is one engine call:
- ROOT collection → `engine.collection(resources.meterReadings(), limit, offset, authentication)`
- ROOT entry → `engine.entry(resources.meterReadings(), meterReadingId, authentication)`
- XPath collection → `engine.collectionOf(resources.meterReadings(), authentication, reader -> reader.meterReadingsOf(reader.usagePoint(retailCustomerId, usagePointId, false)))` (each XPath lambda is the expression the controller uses on `main`, unchanged).
The controllers' constructors take only `ResourceEngine` and `UsageResources`.

- [ ] **Step 1: Write the failing test** `UsageResourcesSchemaTest` (`extends AbstractControllerMockTest` or the `CommittedDataUsageFeedIntegrationTest` setup, whichever serves real data): for each of the six resources, the admin's ROOT collection and one ROOT entry validate against `espi.xsd` with `EspiXmlSchemaValidator`, and the feed's `<title>` is the descriptor's feed title. Reference `UsageResources`, so it fails to compile.
- [ ] **Step 2: Run** `mvn test -pl openespi-datacustodian -Dtest=UsageResourcesSchemaTest` (WSL). Expected: compilation failure.
- [ ] **Step 3: Implement** `UsageResources` and move the six controllers onto the engine, one controller at a time; after each, run that controller's existing test class (e.g. `-Dtest=MeterReadingControllerTest`), expected PASS unmodified.
- [ ] **Step 4: Run** the whole DC suite (WSL). Expected: all pass; `UsagePointControllerTest`, `MeterReadingControllerTest`, `ReadingTypeRESTControllerTest`, `IntervalBlockRESTControllerTest`, `UsageSummaryRESTControllerTest`, `ElectricPowerQualitySummaryRESTControllerTest`, `FeedEndpointsIntegrationTest`, `CommittedDataUsageFeedIntegrationTest`, `SubscriptionResourceScopingIntegrationTest`, `AdminRowScopeTest`, `EspiAtomMediaTypeIntegrationTest`, `EspiRejectionIntegrationTest` unmodified.
- [ ] **Step 5: Commit**

```bash
git add openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/api openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/web/api/UsageResourcesSchemaTest.java
git commit -m "refactor(datacustodian): the six usage controllers are thin controllers on ResourceEngine (#187)"
```

---

### Task 5: `UsageSubscriptionController`, and the docs

**Files:**
- Rename: `web/api/BatchSubscriptionController.java` → `web/api/UsageSubscriptionController.java` (`git mv`)
- Modify: tests that name `BatchSubscriptionController` (find with `grep -rn BatchSubscriptionController openespi-datacustodian/src`), only the name
- Modify: `CLAUDE.md` ("REST API Structure")

**Interfaces:**
- Consumes: the `usageSubscription` gate (Task 2) already guards `/espi/1_1/resource/Batch/Subscription/**`.
- Produces: `UsageSubscriptionController`, same mapping (`/Batch/Subscription/{subscriptionId}`), same behaviour; its Javadoc says it is the usage (`espi.xsd`) Subscription controller and that the customer one, `CustomerSubscriptionController` for `Batch/RetailCustomer/{retailCustomerId}` (`customer.xsd`), comes with #313. `@Tag(name = "Batch", ...)` unchanged so Swagger UI groups stay as they are.

- [ ] **Step 1: Rename** with `git mv` and update the class name, its constructor and any test reference.
- [ ] **Step 2: Run** `mvn test -pl openespi-datacustodian -Dtest='BatchSubscriptionIntegrationTest,ResourceFbGatesTest'` (WSL). Expected: PASS.
- [ ] **Step 3: Update `CLAUDE.md`** "REST API Structure": `web/api/` serves the usage resources through `ResourceEngine` with thin controllers (descriptors in `UsageResources`), FB gates come from `ResourceFbPolicy` (openespi-common `common/scope/`), `Batch/Subscription` is `UsageSubscriptionController`; remove "The ten per-resource controllers duplicate find/map/marshal logic" and the paragraph about the unmerged `feature/187-e1-resource-engine-usagepoint-triad` branch; in "REST Controller Development", the FB single source of truth is `ResourceFbPolicy` (no longer "once #187 merges").
- [ ] **Step 4: Run** the whole DC suite and `mvn test -pl openespi-common` (WSL). Expected: all pass.
- [ ] **Step 5: Commit**

```bash
git add -A openespi-datacustodian/src CLAUDE.md
git commit -m "refactor(datacustodian): Batch/Subscription is UsageSubscriptionController; CLAUDE.md describes the engine (#187)"
```

---

## After the tasks (not code)

- Open the PR (`refactor(datacustodian): ...` title per `pr-title`), closing nothing: #187 stays open for the customer resources (#313) and the follow-ups. The PR description lists the owner's 2026-12-01 decisions.
- Add a comment to #313: the policy and the customer gates are done in this PR (every customer resource, `STATEMENT`, each RetailCustomer XPath path, `Batch/RetailCustomer` on FB_51 alone), so #313 adds the endpoints and descriptions only, including `CustomerSubscriptionController` for `Batch/RetailCustomer/{retailCustomerId}` (`customer.xsd`, the token's `customerResourceURI`), whose feed holds only the resources whose own FB is granted.
- Add a comment to #358: `FB_71` is in `FunctionBlock` and `STATEMENT` is gated on FB_51 + FB_71 by this PR; the Statement endpoint itself comes with #313. Its Atom links follow REQ.21.4.3.1.1.10 (p. 130-131) and the UML model: `up` `cust-feed/Statement`, `related` Customer (required), CustomerAccount / CustomerAgreement / UsageSummary (optional; UsageSummary as `espi-*`, not the PDF's `cust-*`, per the DataSDK link matrix).
- `/code-review high <PR>` (security-sensitive: FB gates decide what data is released), per CLAUDE.md.
