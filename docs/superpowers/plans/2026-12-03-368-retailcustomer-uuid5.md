# #368 RetailCustomer UUID v5 ids and 48-bit example identifiers: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `RetailCustomerEntity` gets an immutable `partyId` and a UUID v5 id derived from it, replacing the generated `Long` across every module, the database and the AS↔DC contract. Every example identifier becomes at least 48 bits.

**Architecture:**
- **openespi-common:**
  - `CustodianIdGenerator` builds the custodian namespace from `espi.ids.custodian-domain` and derives `v5(ns, "RetailCustomer:" + secret + ":" + partyId)`, reusing the existing SHA-1 v5 routine.
  - `RetailCustomerFactory` is the only way to create a row: `customer(billingPartyId, …)` or `account(username, …)`, which prefixes `user:`.
- **Every other layer** changes its type from `Long` to `UUID`.
- **The AS** carries the id as a validated `String`.

**Tech Stack:** Java 25, Spring Boot 4.0, Hibernate 7, Flyway (H2, MySQL, PostgreSQL), JUnit 5, AssertJ, MockMvc, Testcontainers.

**Spec:** `docs/superpowers/specs/2026-12-03-368-retailcustomer-uuid5-design.md` (owner-approved 2026-12-03).

## Global Constraints

- **Derivation:**
  - custodian namespace = `v5(RFC 4122 DNS namespace 6ba7b810-9dad-11d1-80b4-00c04fd430c8, custodianDomain)`;
  - id = `v5(namespace, "RetailCustomer:" + nameSecret + ":" + partyId)`;
  - lowercase in every URI.
- **Properties:** `espi.ids.custodian-domain` and `espi.ids.name-secret`, from the environment variables `ESPI_IDS_CUSTODIAN_DOMAIN` and `ESPI_IDS_NAME_SECRET`.
  - `name-secret` is at least 32 characters.
  - Both are required. No default is allowed in any base `application.yml`.
- **Dev values only in these exact profiles:** `local`, `dev-mysql`, `dev-postgresql`, `test`, `test-mysql`, `test-postgresql`, `test-postgres`.
  - Never a `test*` or `dev*` pattern.
  - Any other active profile set that uses the dev secret fails at startup.
- **The dev secret** is `dev-only-espi-ids-name-secret-not-for-deployment`. The DC dev domain is `datacustodian.dev.invalid`, the TP dev domain `thirdparty.dev.invalid`.
- **`partyId`:**
  - required, trimmed, 1 to 64 characters; overflow is rejected, never truncated;
  - unique, `updatable = false`, with no setter;
  - billing party ids never start with `user:`;
  - DC admins and TP users: `"user:" + username`, as at creation.
- **`partyId` and the secret never appear** in logs, error responses, `toString()`, ESPI XML, Atom links, the handoff or the back-channel.
- **UUID columns are `CHAR(36)`**, mapped like `IdentifiedObject.id` (`@JdbcTypeCode(SqlTypes.CHAR)`). V1/V2 change in place; there is no migration path.
- **The AS does not depend on openespi-common.** openespi-handoff carries no ESPI types; the principal stays a `String`.
- **AssertJ:** one chain per object. Every test fails before its code exists.
- **Edits:** use the Edit tool, never sed or awk.
- **Commits:** every commit message ends with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- **Test commands:**
  - targeted runs on Windows: `mvn -o -q test -pl <module> -Dtest=<Class>`;
  - full suites in WSL: `wsl.exe -d Ubuntu-22.04 -e bash -lc 'export JAVA_HOME=$HOME/.sdkman/candidates/java/25-tem; export PATH=$JAVA_HOME/bin:$PATH; cd /mnt/d/Git/greenbuttonalliance/OpenESPI-GreenButton-Java && mvn -B -o -Dmaven.repo.local=/mnt/c/Users/donal/.m2/repository clean install -pl <module> -am'`;
  - never run both at once, and never leave the shell's working directory inside `target/`.

## Review Focus

1. **A new `RetailCustomerEntity` saved through Spring Data with an assigned id** must INSERT, not merge into a detached copy. The caller's instance must be the managed one. (Task 2: `saveInsertsAndReturnsTheSameInstance`.)
2. **The admin edit form or a re-save** must not change `partyId` or the id, even if the request carries a `partyId` field. (Task 3: `editIgnoresASubmittedPartyId`.)
3. **A deployed profile with the committed dev secret** must not start, even when the operator copies a dev yml. (Task 1: `theDevSecretOutsideTheDevProfilesFailsToStart`.)
4. **A malformed handoff principal**, e.g. the old numeric form `42`, must be refused with 400, and the response and log must not echo the principal. (Task 4: `aNonUuidPrincipalIsRejectedWithoutEchoingIt`.)
5. **A billing party id with leading or trailing spaces** must give the same id as the trimmed one. A form submit with stray whitespace must not create a second customer. (Task 1: `partyIdIsTrimmed`.)

---

### Task 1: Custodian namespace, id properties and the RetailCustomer id derivation (openespi-common)

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/EspiIdGeneratorService.java`. Add `public static UUID uuid5(UUID namespace, String name)`, wrapping the existing private SHA-1 routine; `generateUUID5` and the other methods delegate to it.
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/ids/EspiIdProperties.java`
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/ids/CustodianIdGenerator.java`
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/ids/EspiIdConfiguration.java`
- Modify: `openespi-common/src/test/resources/application-test.yml`. Add the dev values.
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/ids/CustodianIdGeneratorTest.java`
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/ids/EspiIdConfigurationTest.java`

**Interfaces:**
- Produces:
  - `record EspiIdProperties(String custodianDomain, String nameSecret)`, `@ConfigurationProperties("espi.ids")`;
  - `public static final String EspiIdProperties.DEV_NAME_SECRET = "dev-only-espi-ids-name-secret-not-for-deployment"`;
  - `public static final Set<String> EspiIdProperties.DEV_PROFILES = Set.of("local","dev-mysql","dev-postgresql","test","test-mysql","test-postgresql","test-postgres")`;
  - `CustodianIdGenerator(EspiIdProperties)`, with `UUID custodianNamespace()` and `UUID retailCustomerId(String partyId)`;
  - `@Configuration @EnableConfigurationProperties(EspiIdProperties.class) EspiIdConfiguration` with `@Bean CustodianIdGenerator custodianIdGenerator(EspiIdProperties, Environment)`. It runs the startup checks and throws `IllegalStateException` with a message naming the property, never its value.

- [ ] **Step 1: Write the failing tests**

`CustodianIdGeneratorTest`:
- **Known-answer vector:**
  - `custodianDomain = "example.com"`, `nameSecret = "0123456789abcdef0123456789abcdef"`;
  - `custodianNamespace()` = `cfbff0d1-9375-5685-968c-48ce8b15ae17`;
  - `retailCustomerId("1000123")` = `072c1666-9b7b-5594-9176-18a6782ceb96`;
  - `retailCustomerId("user:dc-admin")` = `0db52297-397e-5eb6-9220-9a04387203fe`.
- `sameInputsGiveTheSameId`.
- `aDifferentDomainSecretOrPartyIdGivesADifferentId`.
- `theIdIsVersion5IetfVariant`: `version() == 5` and `variant() == 2`.
- `partyIdIsTrimmed`: `" 1000123 "` gives the same id as `"1000123"`.
- `aBlankOrOverlongPartyIdIsRejected`: `""`, `"  "`, `null` and 65 characters each throw `IllegalArgumentException`. The message does not contain the value.

`EspiIdConfigurationTest`, using `ApplicationContextRunner`:
- `aMissingDomainOrSecretFailsToStart`: profile `prod`, either property absent.
- `aSecretShorterThan32CharactersFailsToStart`.
- `theDevSecretOutsideTheDevProfilesFailsToStart`: profile `prod`, or `docker`, or no profile, with `DEV_NAME_SECRET` → context fails.
- `theDevSecretInADevProfileStarts`: each of the 7 `DEV_PROFILES` → context has a `CustodianIdGenerator`.
- `aRealSecretInProdStarts`.
- Each failure message names the property and does not contain the secret.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn -o -q test -pl openespi-common -Dtest='CustodianIdGeneratorTest,EspiIdConfigurationTest'`
Expected: compilation failure (the classes don't exist).

- [ ] **Step 3: Implement** `EspiIdGeneratorService.uuid5`, `EspiIdProperties`, `CustodianIdGenerator` (namespace computed once in the constructor) and `EspiIdConfiguration`.
  - Checks, in order:
    1. domain non-blank;
    2. secret non-blank;
    3. secret at least 32 characters;
    4. if the secret equals `DEV_NAME_SECRET`, at least one active profile must be in `DEV_PROFILES`.
  - Add `espi.ids.custodian-domain: datacustodian.dev.invalid` and `espi.ids.name-secret: dev-only-espi-ids-name-secret-not-for-deployment` to common's `application-test.yml`, `application-test-mysql.yml` and `application-test-postgresql.yml`.
    - `DataCustodianApplicationMysqlTest` activates `test-mysql` alone, so that overlay needs the values too.
  - `DataCustodianApplicationPostgresTest` activates `test-postgres`, which has no file. Give it the two values with `@SpringBootTest(properties = …)`. Do not add an `application-test-postgres.yml`: #374 renames the profile.

- [ ] **Step 4: Run them to verify they pass**, with the same command. Expected: PASS.

- [ ] **Step 5: Commit**: `feat(common): custodian namespace and RetailCustomer UUID v5 derivation (#368)`.

---

### Task 2: RetailCustomerEntity with UUID id and partyId; factory; Flyway; common repositories and services

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/domain/usage/RetailCustomerEntity.java`
  - `UUID id`, mapped like `IdentifiedObject.id`, no `@GeneratedValue`, `@Setter(AccessLevel.NONE)`.
  - `String partyId`: `@Column(name = "party_id", length = 64, nullable = false, unique = true, updatable = false)`, `@Setter(AccessLevel.NONE)`.
  - `implements Persistable<UUID>`, with a `@Transient boolean isNew = true` cleared in `@PostPersist`/`@PostLoad`.
  - The no-args constructor becomes `protected`.
  - Replace both public constructors with `public RetailCustomerEntity(UUID id, String partyId, String username, String firstName, String lastName, String email, String role)`. It requires a non-null `id` and `partyId`.
  - `toString()` omits `partyId` and the password.
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/RetailCustomerFactory.java`, a `@Component`.
- Modify, changing `Long` to `UUID` (the inventory is the `git grep` in the Task 2 notes):
  - `RetailCustomerRepository` (`JpaRepository<RetailCustomerEntity, UUID>`);
  - `AuthorizationRepository`, `UsagePointRepository`;
  - `RetailCustomerService` and its implementation;
  - `AuthorizationService` and its implementation;
  - `UsagePointService` and its implementation;
  - `SubscriptionProvisioningService` (the command's `retailCustomerId`) and its implementation;
  - `SubscriptionServiceImpl`.
- Modify: `openespi-common/src/main/resources/db/migration/V1__Create_Base_Tables.sql`: `authorizations.retail_customer_id` and `subscriptions.retail_customer_id` become `CHAR(36)`.
- Modify: `openespi-common/src/main/resources/db/vendor/{h2,mysql,postgres}/V2__*_Specific_Tables.sql`:
  - `retail_customers.id` becomes `CHAR(36) PRIMARY KEY`;
  - add `party_id VARCHAR(64) NOT NULL UNIQUE`;
  - `usage_points.retail_customer_id` becomes `CHAR(36)`;
  - fix the "Column type changed to BIGINT" comments.
- Modify: every openespi-common test that builds a `RetailCustomerEntity` or passes a `Long` customer id. Use fixed UUID v5 literals, or `RetailCustomerFactory` with a `CustodianIdGenerator` built from the Task 1 test vector.
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/service/RetailCustomerFactoryTest.java`
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/repositories/usage/RetailCustomerRepositoryTest.java` (create, or extend the existing one)

**Interfaces:**
- Consumes: `CustodianIdGenerator.retailCustomerId(String)` (Task 1).
- Produces:
  - `RetailCustomerFactory(CustodianIdGenerator)`.
  - `RetailCustomerEntity customer(String billingPartyId, String username, String firstName, String lastName, String email)`: role `ROLE_USER`. Rejects a `billingPartyId` starting with `user:` with `IllegalArgumentException`.
  - `RetailCustomerEntity account(String username, String firstName, String lastName, String email, String role)`: `partyId = "user:" + username.trim()`.
  - `RetailCustomerEntity.getId(): UUID`; `getPartyId(): String`.
  - Every service and repository signature above takes or returns `UUID` where it took `Long`.

- [ ] **Step 1: Write the failing tests**

`RetailCustomerFactoryTest`:
- `customerDerivesTheIdFromTheBillingPartyId`: `customer("1000123", …).getId()` = `072c1666-9b7b-5594-9176-18a6782ceb96` with the Task 1 vector, and `getPartyId()` = `"1000123"`.
- `accountPrefixesTheUsername`: `account("dc-admin", …)` gives `partyId` `"user:dc-admin"` and id `0db52297-397e-5eb6-9220-9a04387203fe`.
- `aBillingPartyIdStartingWithUserIsRejected`.
- `toStringOmitsThePartyId`: `toString()` does not contain `"1000123"`.

`RetailCustomerRepositoryTest` (H2):
- `saveInsertsAndReturnsTheSameInstance`: `repository.save(e)` returns `e` itself. `findById(e.getId())` finds it, with `partyId` intact.
- `thePartyIdCannotBeUpdated`: change the username, save and flush, reload. The username has changed; `partyId` and the id have not. A native `UPDATE … SET party_id` is not issued by Hibernate.
- `aDuplicatePartyIdIsRefused`: saving a second entity with the same `partyId` throws `DataIntegrityViolationException`.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn -o -q test -pl openespi-common -Dtest='RetailCustomerFactoryTest,RetailCustomerRepositoryTest'`
Expected: compilation failure.

- [ ] **Step 3: Implement** the entity, the factory, the Flyway changes and the `Long` → `UUID` signature changes.
  - In `SubscriptionProvisioningServiceImpl`, keep the message `"Unknown retail_customer_id: " + id`. The id is not PII.
  - `EspiBatchUri.batchRetailCustomer(String, Object)` already takes `Object`. Leave it alone.

- [ ] **Step 4: Run them to verify they pass**, with the same command. Expected: PASS.

- [ ] **Step 5: Run the full openespi-common suite in WSL**, MySQL and PostgreSQL Testcontainers included:
  `… clean install -pl openespi-common -am` → BUILD SUCCESS, 0 failures.
  The downstream modules don't compile until Tasks 3 to 5. That is expected within this branch.

- [ ] **Step 6: Commit**: `feat(common): RetailCustomer id is a UUID v5 of an immutable partyId (#368)`.

Task 2 notes, the inventory command: `git grep -nE "\bLong\b[^;]*retailCustomer|RetailCustomerEntity, ?Long|getRetailCustomer\(\)\.getId\(\)" -- 'openespi-common/src/*.java'`

---

### Checkpoint after Task 2 (owner decision, 2026-12-03)

Execution is native, in two sections. After Tasks 1 and 2:
1. A fresh reviewer, on the most capable model, reviews only the Task 1 and 2 commits against the spec. It checks:
   - the derivation and the startup checks;
   - `partyId` immutability, and insert vs merge;
   - the `CHAR(36)` foreign keys on H2, MySQL and PostgreSQL;
   - `RetailCustomerFactory` as the only way to create a row;
   - the `UUID` signatures Tasks 3 to 5 consume.
2. Its findings go to the owner, each with a recommended resolution. Nothing changes without the owner's approval.
3. Approved fixes are made test-first.
4. Tasks 3 to 7 follow on the reviewed foundation.

**Checkpoint result (2026-12-03, all resolutions approved by the owner):**
- **Fixed in openespi-common, in the checkpoint fix commit:**
  - **I1:** the dev secret is allowed only when every active profile is one of the seven `DEV_PROFILES`, and only with a custodian domain ending in `.invalid`.
  - **I2:** `EspiIdProperties` trims the secret, and lowercases the domain and drops its trailing dot. The domain must be a bare host name.
  - **M1:** `isNew` is cleared in `@PrePersist`.
  - **M3:** MySQL `party_id` uses `COLLATE utf8mb4_bin`, and the `user:` prefix check ignores case.
  - **M4:** `account()` stores the trimmed username.
  - The public no-args constructor is documented: it must stay public.
- **Carried into the remaining tasks:**
  - **Tasks 3 and 5 (I3):** before saving a new row, check `existsById(ids.retailCustomerId(partyId))` and reject with a message that contains no value. Never log the database message on that path. Add a no-leak test for the duplicate case, on both the admin form and the seed runners.
  - **Tasks 3 and 5:** the seed runners must be idempotent through `findById(derivedId)`. A second persist of the same partyId fails, where it used to merge.
  - **Tasks 3 and 5:** every `@SpringBootTest` context in the DC and TP needs `espi.ids.*` from its profile files. `@DataJpaTest` slices get no `RetailCustomerFactory`, and common's `TestDataBuilders` is not visible to DC or TP tests, so build test rows with a factory over a test `CustodianIdGenerator`.
  - **Task 3 (M4):** the admin form validates the username's length, so a long username is reported as a username error, not a partyId error.
  - **Task 7 (M2):** check that `new RetailCustomerEntity(` with arguments appears in main code only in `RetailCustomerFactory`:
    `git grep -n "new RetailCustomerEntity([^)]" -- '*/src/main/*.java'`
- **Filed:** #375, error responses include exception messages in deployed profiles.

---

### Task 3: Data Custodian: UUID customer ids, the admin form, seeds, the handoff principal, the back-channel

**Files:**
- Modify, changing `Long` to `UUID`:
  - `web/api/`: `ElectricPowerQualitySummaryRESTController`, `IntervalBlockRESTController`, `MeterReadingController`, `UsageSummaryRESTController`, `SubscriptionAccess`, `UsageEntries`;
  - `web/api/scope/`: `ResourceScope` (`Set<UUID> retailCustomerIds`, `permitsRetailCustomer(UUID)`; fix its Javadoc saying RetailCustomer is a `Long`) and `ScopeResolver`;
  - `web/authorize/AuthorizeScreenService`;
  - `web/custodian/`: `AssociateUsagePointController`, `RetailCustomerController`;
  - `web/customer/`: `CustomerDownloadMyDataController`, `MeterReadingController`, `UsagePointController`, `CustomerAuthorizationController`;
  - `web/internal/backchannel/dto/SubscriptionProvisionRequest` (`@NotNull UUID retailCustomerId`).
- Modify `web/custodian/RetailCustomerController.create`:
  - It takes `@RequestParam("partyId") String partyId` plus the bound form fields.
  - It builds the row with `RetailCustomerFactory.customer(partyId, …)` for `ROLE_USER`, or `RetailCustomerFactory.account(username, …)` for any other role, then copies the password hash and `enabled`.
  - An `IllegalArgumentException` from the factory becomes a field error on `partyId`. A `DataIntegrityViolationException` stays "That username is already taken", or names the billing party id when it is the duplicate.
  - `update` never reads `partyId`.
- Modify `templates/custodian/retailcustomers/form.html`: a required "Billing party id" input in create mode; read-only text in edit mode.
- Modify `templates/custodian/retailcustomers/show.html`: show the billing party id (admin only).
- Modify `sample/LocalSampleDataSeedRunner`: use `RetailCustomerFactory.customer` with fixed sample billing ids `"4800000000001"` and up, one per sample customer.
- Modify `security/DevSandboxAdminSeedRunner`: use `RetailCustomerFactory.account`.
- Modify `web/authorize/AuthorizeScreenController:155`: the principal is `customer.getId().toString()`. The line stays the same; only the type changes.
- Modify `src/main/resources/application-local.yml`, `application-dev-mysql.yml` and `application-dev-postgresql.yml`; `src/test/resources/application-test.yml`. Each adds `espi.ids.custodian-domain: datacustodian.dev.invalid` and `espi.ids.name-secret: dev-only-espi-ids-name-secret-not-for-deployment`. **Not** `application.yml`.
- Modify: every DC test using a `Long` customer id or `new RetailCustomerEntity(…)`:
  - `ResourceFbGatesTest.RETAIL_CUSTOMER` becomes a fixed UUID v5 string (lowercase);
  - `BackchannelWireContractTest` and the back-channel tests send a UUID string.
- Test: `openespi-datacustodian/src/test/java/org/greenbuttonalliance/espi/datacustodian/web/custodian/RetailCustomerControllerPartyIdTest.java`

**Interfaces:**
- Consumes: `RetailCustomerFactory`, the `UUID`-typed services (Task 2).
- Produces:
  - the back-channel JSON field `retail_customer_id` as a lowercase UUID string;
  - the handoff principal as a lowercase UUID string;
  - `{retailCustomerId}` path variables as `UUID`. A non-UUID path segment gives 400, never 500.

- [ ] **Step 1: Write the failing tests**

`RetailCustomerControllerPartyIdTest`, MockMvc as DataCustodian admin:
- `createRequiresAPartyIdForACustomer`: a missing or blank `partyId` re-renders the form with a `partyId` field error, and nothing is saved.
- `createDerivesTheIdFromThePartyId`: the saved row's id = `CustodianIdGenerator.retailCustomerId("4800000000999")`.
- `aBillingPartyIdStartingWithUserIsRejected`.
- `editIgnoresASubmittedPartyId`: POST the update with `partyId=other`. The reloaded `partyId` and id are unchanged.

Back-channel:
- `aUuidRetailCustomerIdProvisions`.
- `aNumericRetailCustomerIdIs400`: `"retail_customer_id": 42`.

API:
- `aNonUuidRetailCustomerPathSegmentIs400`: `/espi/1_1/resource/RetailCustomer/42/UsagePoint` as admin gives 400.

- [ ] **Step 2: Run them to verify they fail**

Run: `mvn -o -q test -pl openespi-datacustodian -Dtest='RetailCustomerControllerPartyIdTest,SubscriptionProvisioningControllerTest'`. Install common first (`mvn -o -q install -DskipTests -pl openespi-common -am`).
Expected: compilation failure or assertion failures.

- [ ] **Step 3: Implement** the changes listed under Files.

- [ ] **Step 4: Run the targeted tests, then the full DC suite in WSL** (`… clean install -pl openespi-datacustodian -am`).
Expected: BUILD SUCCESS, 0 failures.

- [ ] **Step 5: Commit**: `feat(datacustodian): UUID RetailCustomer ids; billing party id on the admin form (#368)`.

---

### Task 4: Authorization Server: the customer id is a validated UUID string

**Files:**
- Modify, changing `Long retailCustomerId` to `String retailCustomerId` (a canonical lowercase UUID):
  - `backchannel/BackchannelRequest.java`;
  - `grant/GrantContext.java` (fix its Javadoc saying the id is numeric);
  - `grant/GrantContextEnrichingAuthorizationService.java`.
- Modify: `service/GrantBackchannelTokenCustomizer.java`. Drop the `Long.valueOf` and pass the attribute string through.
- Modify: `web/delegate/AuthorizeContinueController.java`.
  - `parseRetailCustomerId` becomes `static String parseRetailCustomerId(String principal)`: `UUID.fromString(principal).toString()`. It also requires the round trip to equal the lowercase input, so non-canonical forms are refused.
  - On failure it throws `InvalidHandoffException("principal is not a UUID")`, with no principal in the message.
  - Fix the Javadoc at line 272.
- Modify: the AS tests using a numeric id (`git grep -n "retailCustomerId\|retail_customer_id" -- 'openespi-authserver/src/test'`).
- Test: extend `openespi-authserver/src/test/java/.../web/delegate/AuthorizeContinueControllerTest.java`. If that class doesn't exist, add the cases to the existing test of `/oauth2/authorize/continue`.

**Interfaces:**
- Consumes: the DC's handoff principal and the back-channel JSON (Task 3).
- Produces: `retail_customer_id` sent as a JSON string.

- [ ] **Step 1: Write the failing tests**
  - `aUuidPrincipalIsCarriedToTheBackchannel`: the back-channel request body's `retail_customer_id` equals the principal.
  - `aNonUuidPrincipalIsRejectedWithoutEchoingIt`: principal `42` → 400. Neither the response body nor the captured log contains `42`.
  - `anUppercaseUuidPrincipalIsRejected`.

- [ ] **Step 2: Run them to verify they fail**: `mvn -o -q test -pl openespi-authserver -Dtest='<the test class>'`. Expected: FAIL.

- [ ] **Step 3: Implement** the changes listed under Files.

- [ ] **Step 4: Run the AS full suite in WSL** (`… clean install -pl openespi-authserver -am`; it includes the MySQL and PostgreSQL Testcontainers tests). Expected: BUILD SUCCESS.

- [ ] **Step 5: Commit**: `feat(authserver): retail_customer_id is a validated UUID string (#368)`.

---

### Task 5: Third Party: UUID ids and seeded accounts

**Files:**
- Modify, changing `Long` to `UUID`:
  - `repository/MeterReadingRESTRepository`, `repository/UsagePointRESTRepository` and their implementations;
  - `service/MeterReadingRESTService` and its implementation;
  - `web/MeterReadingController`, `web/UsagePointController`, `web/custodian/RetailCustomerController`.
- Modify: `security/LocalDevAccountSeedRunner` and `utils/factories/Factory`. Use `RetailCustomerFactory.account(…)`.
- Modify: the TP's own create path for its users, if any (`web/custodian/RetailCustomerController`). Use `RetailCustomerFactory.account(…)`.
- Modify: `src/main/resources/application-local.yml`, `application-dev-mysql.yml` and `application-dev-postgresql.yml`; `src/test/resources/application-test.yml`. Each adds `espi.ids.custodian-domain: thirdparty.dev.invalid` and the dev secret.
- Modify: the TP tests using a `Long` customer id or `new RetailCustomerEntity(…)`.
- Test: `openespi-thirdparty/src/test/java/org/greenbuttonalliance/espi/thirdparty/security/LocalDevAccountSeedRunnerTest.java` (create or extend).

**Interfaces:**
- Consumes: `RetailCustomerFactory.account` and the `UUID`-typed services (Task 2).

- [ ] **Step 1: Write the failing test**: `seededAccountsHaveAUserPrefixedPartyIdAndAVersion5Id`. Each seeded account's `partyId` starts with `user:`, and its `getId().version()` is 5.
- [ ] **Step 2: Run it to verify it fails**: `mvn -o -q test -pl openespi-thirdparty -Dtest=LocalDevAccountSeedRunnerTest`. Expected: FAIL.
- [ ] **Step 3: Implement** the changes listed under Files.
- [ ] **Step 4: Run the TP full suite in WSL** (`… clean install -pl openespi-thirdparty -am`). Expected: BUILD SUCCESS. `DevMysqlProfileSchemaTest` and `DevPostgresqlProfileSchemaTest` pass with the dev values.
- [ ] **Step 5: Commit**: `feat(thirdparty): UUID RetailCustomer ids; seeded accounts use the user: party id (#368)`.

---

### Task 6: Contracts, 48-bit example identifiers, and docs

**Files:**
- Modify `contracts/`:
  - `backchannel-subscription-request.json`: `"retail_customer_id"` becomes a UUID string;
  - `backchannel-subscription-response.json` and `token-response-subscription.json`: `customerResourceURI` uses the same UUID;
  - `notification-batchlist.xml`: UUID v5 ids;
  - `README.md`: the type of `retail_customer_id`.
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/dto/usage/AuthorizationDto.java`. Its OpenAPI examples use UUID v5 ids.
- Modify: the #368 Part 1 files not already changed in Tasks 2 to 5, as listed in the #368 issue body (common, DC and TP tests; the TP `subscription/*.xml` test feeds). Resource ids become UUID v5; prose uses `{placeholder}`s.
- Modify: `CLAUDE.md`.
  - Drop "RetailCustomer intentionally keeps its `Long` id - it is not an Atom resource".
  - State the rule: an immutable `partyId` (the billing party id, or `user:` + username for admins and TP users), the custodian namespace, the `espi.ids.*` properties and where their dev values live.
  - Point to #372 and #373.
- Modify: `docs/` files with short example ids (found by the search below).
- Test: the contract tests that read these files (`BackchannelWireContractTest` and the AS consumer test) already run in Tasks 3 and 4. Re-run them.

- [ ] **Step 1: Run the Part 1 search**, before the edits:
  ```bash
  git grep -nE "(RetailCustomer|Subscription|Authorization|UsagePoint|MeterReading|IntervalBlock|ReadingType|UsageSummary|ElectricPowerQualitySummary|Customer|CustomerAccount|CustomerAgreement|ServiceLocation|ServiceSupplier|Meter|EndDevice|Statement|BatchList|Bulk)/[0-9]{1,14}([^0-9A-Za-z-]|$)" -- ':!PHASE_*.md' ':!ISSUE_101_*.md' ':!MULTI_PHASE_SCHEMA_COMPLIANCE_PLAN.md' ':!openespi-authserver/MIGRATION_ROADMAP.md' ':!openespi-common/Phase_A-Flyway_Migration_Inventory.md' ':!openespi-common/PROFILE_MIGRATION_SUMMARY.md' ':!openespi-datacustodian/controll-update-status.md' ':!openespi-common/etc/*' ':!.junie/*'
  ```
  Expected: the list of remaining short ids.
  - 14 decimal digits is the most that fits under 2^48 (281474976710656 has 15).
  - The trailing class stops a UUID that starts with digits, such as `12345678-…`, from matching.

- [ ] **Step 2: Edit each hit** to a UUID v5 id, or to a `{placeholder}` in prose.

- [ ] **Step 3: Run the search again.** Expected: no output. Then run `mvn -o -q test -pl openespi-datacustodian -Dtest=BackchannelWireContractTest` and the AS contract test. Expected: PASS.

- [ ] **Step 4: Commit**: `docs: 48-bit example identifiers; contracts and CLAUDE.md for UUID RetailCustomer ids (#368)`.

---

### Task 7: Whole-branch verification

- [ ] **Step 1:** Run the full build in WSL, one module at a time, never at the same time as a Windows run:
  - `clean install` from the root;
  - or `-pl openespi-authserver -am`, then `-pl openespi-thirdparty,openespi-datacustodian -am`.
  - Expected: BUILD SUCCESS for every module, 0 failures.
- [ ] **Step 2:** Confirm the leak checks:
  - `git grep -n "partyId" -- '*.java' | grep -iE "log\.|ResponseEntity|Exception\("` gives no hit where `partyId` is logged or put in an exception message;
  - `git grep -n "dev-only-espi-ids-name-secret" -- '*/application.yml'` gives no hit.
- [ ] **Step 3:** No commit unless a step found a problem. If one did, fix it test-first and commit `fix: … (#368)`.
