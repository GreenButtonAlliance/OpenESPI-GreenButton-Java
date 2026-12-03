# #368: RetailCustomer UUID v5 ids and 48-bit example identifiers: design

**Issue:** #368. **Owner decisions:**
- [option (c)](https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/issues/368#issuecomment-7359852309): RetailCustomer becomes a UUID v5;
- [key, option A](https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/issues/368#issuecomment-7384663609): the name is a party id plus a DC secret;
- [accounts, option 3](https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/issues/368#issuecomment-7384861703): every row gets an immutable `partyId`;
- the builder-check answers: the explicit list of dev-value profiles (matching #374), and the `user:` prefix for non-customer accounts;
- all dated 2026-12-02 and 2026-12-03.

**Related:** #372 (every other resource id follows the same GBA procedure), #373 (separate TP users and the DC admin from `RetailCustomerEntity`), #313 (`Batch/RetailCustomer`, the first endpoint to publish the id).

## Intent

Every ESPI identifier must be at least 48 bits, and every generated UUID v5 must be unique and repeatable (owner rules). An id that breaks either rule cannot be CMD certified, and examples get copied into implementations.

`RetailCustomerEntity` breaks both rules today:
- Its id is a generated `Long`: `BIGINT AUTO_INCREMENT` on H2 and MySQL, `BIGSERIAL` on PostgreSQL. Ids start at 1, so a real DC would publish `.../Batch/RetailCustomer/1`.
- Example URIs across tests, docs and contracts use short ids (`Batch/RetailCustomer/503888`, `Batch/Subscription/12345`).

This change lands before #313, so no `customerResourceURI` is ever published in the old form. No module has been released, and the AS is not released before the DC and TP migrations are complete. The AS↔DC contract and the Flyway V1/V2 scripts can therefore change in place, with no compatibility path.

## Goals

1. **`RetailCustomerEntity.id` becomes a UUID v5**, generated per the GBA [Generating Persistent UUIDs](https://www.greenbuttonalliance.org/generating-persistent-uuids) procedure:
   - The **custodian namespace** is `v5(DNS namespace, <custodian domain>)`.
   - The **id** is `v5(custodian namespace, "RetailCustomer:" + <secret> + ":" + partyId)`.
   - The id is lowercase in every URI and document.
2. **Every row gets an immutable `partyId`:** required, unique, set once at creation, and never editable.
   - DC customers: the customer's party id in the utility's billing system (Oracle CC&B Person ID, SAP IS-U Business Partner number).
   - DC admin logins and the Third Party's own users: `"user:"` plus the username at creation, frozen in `partyId` (owner, 2026-12-03). `username` stays editable.
     - The prefix means a username can never take a real customer's billing party id: billing ids never start with `user:`.
     - The prefixed rows go away with #373.
3. **Two new required properties** (shared, in openespi-common):
   - the custodian domain;
   - the name secret, which keeps a guessable party id from being found by hashing every candidate.
4. **Every use of the customer id moves from `Long` to `UUID`:**
   - the database (`retail_customers.id` and the `retail_customer_id` foreign keys);
   - openespi-common, the DC, the TP;
   - the AS↔DC contract: the handoff principal, the back-channel `retail_customer_id`, the AS grant attributes;
   - `contracts/`.
5. **Part 1 of #368:** every example identifier in tests, docs, contracts and OpenAPI examples is at least 48 bits.
   - UUID v5 values for resources, `{placeholder}`s in prose.
   - This covers the files listed in #368, plus a search for other resource names and for ids in Javadoc and Markdown.
6. **CLAUDE.md** drops "RetailCustomer intentionally keeps its `Long` id" and describes the new rule.

## Non-goals

- Re-keying any other resource, or switching the rest of `EspiIdGeneratorService` to the custodian namespace. That is #372, which reuses the namespace and secret introduced here.
- Splitting the TP users and the DC admin out of `RetailCustomerEntity`. That is #373.
- Any migration path for existing data. Nothing has been released, so V1/V2 change in place.
- Publishing any RetailCustomer endpoint. That is #313.

## Anti-goals (failure even if it works)

- **A second id rule:** a special case for admins, TP users or tests that doesn't go through the one derivation.
- **`partyId` or the secret leaking.** Neither may appear in:
  - logs or error responses (no PII leaks);
  - ESPI XML, Atom links, the handoff or the back-channel. Only the id crosses the wire.
- **A `partyId` that can change.** A rename, an admin edit or a re-save must never change `partyId` or the id.
- **A default secret or domain silently used in a deployment.** Outside the local and dev profiles, the application must fail to start without both properties.
- **An id that is not repeatable.** Never mix in a timestamp, a random value or `nanoTime`.

## Constraints

- Java 25, Spring Boot 4.0, Hibernate 7, Jakarta Persistence 3.2.
- **UUID columns are `CHAR(36)` on all three vendors**, like every other id column (`usage_points.id`).
- Flyway shared V1 plus vendor V2 for H2, MySQL and PostgreSQL. Each foreign key to `retail_customers` (`authorizations`, `subscriptions`, `usage_points`) changes with it.
- **The AS does not depend on openespi-common.** It carries the id as an opaque string, validated as a UUID; it never derives one.
- **openespi-handoff carries no ESPI domain types.** The principal stays a `String` (`id.toString()`).
- **Test discipline:** AssertJ, one chain per object; tests written to fail first. Full suites run in WSL; Testcontainers runs MySQL and PostgreSQL.
- **Security-sensitive** (identity, the handoff, the back-channel): the PR gets `/code-review high`.

## Approaches considered

### The name the id is derived from (owner chose A)

| Option | Trade-off |
|---|---|
| **A. Party id + DC secret (chosen)** | One id per customer for life; repeatable; can't be enumerated; the same rule as #372. Cost: a secret kept forever, never rotated. |
| B. Account number | Wrong cardinality (several per customer, can change on a move); PII printed on bills; can be enumerated. Already modeled as `CustomerAccount.accountId`. |
| C. Random key stored at enrollment | Not repeatable from source data; a DC database rebuild re-keys every customer; the one exception to the #372 rule. |

The username was rejected: the admin can edit it (DC `RetailCustomerController`).

### Accounts that aren't utility customers (owner chose option 3)

| Option | Trade-off |
|---|---|
| 1. One immutable `partyId` on every row | One field and one rule; the entity still serves three roles. |
| 2. Split the accounts first | Cleanest, but a large change in the TP's security and portal that delays #313. |
| **3. Option 1 now, file option 2 (chosen)** | The schedule of option 1, with the cleanup tracked as #373. |

## The design, as decided

### Id derivation (openespi-common)

- **The derivation:**
  - Input: the custodian domain, the secret and `partyId`.
  - Steps: compute `custodianNamespace = v5(RFC 4122 DNS namespace, domain)` once at startup. Then `id = v5(custodianNamespace, "RetailCustomer:" + secret + ":" + partyId)`.
  - Use the existing SHA-1 v5 routine in `EspiIdGeneratorService`, not a second implementation.
- **Properties:** `espi.ids.custodian-domain` and `espi.ids.name-secret`, from the environment variables `ESPI_IDS_CUSTODIAN_DOMAIN` and `ESPI_IDS_NAME_SECRET`.
  - **Fixed dev values only in an explicit list of profiles** (owner, 2026-12-03, matching #374): `local`, `dev-mysql`, `dev-postgresql`, `test`, `test-mysql`, `test-postgresql`, and `test-postgres` until #374 renames it.
    - The list is exact names, never a `test*` or `dev*` pattern.
    - Every other profile (`prod`, `docker`, `aws-sandbox`, or any added later) fails at startup if either property is missing or blank. The TP's https `base-url` check is the precedent.
    - The AS's `testcontainers` profile is not affected: the AS never derives ids.
  - The secret has a minimum length of 32 characters, like the handoff signing key.
- **Inputs are trimmed.** A blank `partyId` is rejected.

### Entity

- **`id`:** `UUID`, assigned by the application. No `@GeneratedValue`.
- **`partyId`:** `String`, `@Column(name = "party_id", nullable = false, unique = true, updatable = false)`, max 64 characters.
  - No setter after creation. It is set through the constructor or a factory that also assigns the id.
  - `toString()` omits `partyId`.
- **Creating a row computes the id from `partyId`.** Creating one without `partyId` fails.

### Creation paths

**Data Custodian:**
- The admin create form (`web/custodian/RetailCustomerController`) gets a required "Billing party id" field for customers. For admins, `partyId` = `"user:"` + the username. A billing party id starting with `user:` is rejected.
- The edit form shows `partyId` read-only.
- `LocalSampleDataSeedRunner` uses fixed sample party ids. `DevSandboxAdminSeedRunner` uses the username.

**Third Party:**
- `LocalDevAccountSeedRunner`, the TP `RetailCustomerController` and `utils/factories/Factory` use `"user:"` + the username at creation.
- The TP has its own custodian domain and secret properties: its rows live in its own database.

### Database (in place, V1 and V2 for all three vendors)

- `retail_customers.id`: `CHAR(36) PRIMARY KEY`. Add `party_id VARCHAR(64) NOT NULL UNIQUE`.
- `authorizations.retail_customer_id`, `subscriptions.retail_customer_id`, `usage_points.retail_customer_id`: `CHAR(36)`, with the same foreign keys and `ON DELETE CASCADE`.
- Fix the outdated "Column type changed to BIGINT" comments.

### Java callers (`Long` → `UUID`)

- **openespi-common:** `RetailCustomerService` and its implementation, `RetailCustomerRepository`, `UsagePointRepository`, `AuthorizationRepository`, `SubscriptionRepository`, `SubscriptionProvisioningServiceImpl` and the provisioning command. The back-channel `SubscriptionProvisionRequest.retailCustomerId` becomes a UUID.
- **Data Custodian:**
  - the `{retailCustomerId}` path variables in every controller;
  - `SubscriptionAccess`, `ScopeResolver`, `UsageEntries`, `ResourceScope`;
  - the authorize screen and the handoff principal (`id.toString()`);
  - the back-channel controller.
- **Authorization Server:**
  - `BackchannelRequest.retailCustomerId` and `GrantContext.retailCustomerId` become `String`, holding a validated UUID.
  - `AuthorizeContinueController.parseRetailCustomerId` validates with `UUID.fromString`. On failure it still rejects with `InvalidHandoffException`, and the message never echoes the principal.
  - `GrantBackchannelTokenCustomizer` stops calling `Long.valueOf`.
  - The grant attribute `espi.retail_customer_id` keeps its name; its value becomes the UUID string.
- **Third Party:** the REST repositories and controllers that take a `Long` customer id.

### Contracts

- `backchannel-subscription-request.json`: `retail_customer_id` becomes a UUID string.
- `backchannel-subscription-response.json` and `token-response-subscription.json`: `customerResourceURI` uses a UUID.
- `notification-batchlist.xml`: 48-bit or UUID example ids.
- The contracts README.
- The wire-contract tests on both sides (`AS↔DC back-channel wire contract`) follow.

### Tests (each fails first)

- **Derivation:**
  - the same domain, secret and `partyId` give the same id;
  - a different domain, secret or `partyId` gives a different id;
  - the result is version 5, IETF variant;
  - a fixed known-answer vector pins the exact algorithm.
- **Immutability:** saving an entity with a changed username keeps `partyId` and the id. `party_id` can't be updated, and the repository test proves it.
- **Startup:** a non-dev profile without either property fails to start. A secret shorter than 32 characters fails.
- **No leaks:** `partyId` appears in no log line, error response or ESPI XML.
- **Handoff and back-channel:**
  - a UUID principal round-trips DC → AS → DC;
  - a non-UUID principal is rejected with 400, and the message doesn't contain the principal.
- **Flyway:** the existing Testcontainers tests apply V1/V2 on MySQL and PostgreSQL, and H2 runs in the normal suite.
- **Part 1:** a one-time search before the PR (not a permanent test) finds no numeric id under 48 bits after an ESPI resource name.
  - It covers live code, tests, contracts and current docs.
  - Out of scope: the historical files CLAUDE.md lists (`PHASE_*.md`, `ISSUE_101_*.md`, `MULTI_PHASE_SCHEMA_COMPLIANCE_PLAN.md`, `openespi-authserver/MIGRATION_ROADMAP.md`, …) and the broken SQL seeds under `openespi-common/etc/`.

## Left to the builder

- Class and method names for the derivation and the property binding (a `@ConfigurationProperties` record is expected).
- How a new entity with an assigned id is persisted. Spring Data calls `merge` when the id is set; `Persistable` or a version column are acceptable if a test needs it.
- The field label, help text and layout of the admin form's party id.
- The fixed dev values and the known-answer vector.
- How to split the commits within the one PR.

## Calls I made (for the owner to check)

1. **Part 1 is in the same PR.** Most of the listed files change anyway when the id type changes.
2. **The property names** are `espi.ids.custodian-domain` and `espi.ids.name-secret`, shared by the DC and the TP. #372 reuses them.
3. **The secret is at least 32 characters**, the same as the handoff signing key.
4. **`party_id` is at most 64 characters.** Billing party ids are short. Overflow is rejected, never truncated.
5. **The TP derives its rows' ids in its own custodian namespace** (its own domain and secret). Its users are not DC resources.
6. **The AS's legacy `DataCustodianIntegrationService` / `UserInfoService` are out of scope.** They pass the username, not the customer id.
7. **The AS keeps the id as a validated `String`**, not a `UUID` type, in its JSON records. That matches its handling of opaque principals and keeps the contract a plain JSON string.
