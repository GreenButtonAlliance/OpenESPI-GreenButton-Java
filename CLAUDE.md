# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

OpenESPI-GreenButton-Java is a monorepo implementation of the NAESB REQ.21 Energy Services Provider Interface (ESPI) specification for Green Button energy data standards, targeting REQ.21 version 4.1 (whose official schemas are content-identical to 4.0 — see "ESPI Compliance" below). The project runs on Java 25, Jakarta EE 11 and Spring Boot 4.2 (versions under "Key Technologies").

## Build and Test Commands

### Build All Modules
```bash
# From repository root - builds all modules (handoff, common, datacustodian, thirdparty, authserver)
mvn clean install

# Build only core modules (common, datacustodian, thirdparty) - omits authserver
# NOTE: this profile's module list does not include openespi-handoff, which openespi-datacustodian requires
mvn clean install -Pspring-boot-only
```

### Run Tests
```bash
# Test all modules
mvn test

# Test specific module with dependencies
mvn test -pl openespi-datacustodian -am

# Test specific module only
cd openespi-common && mvn test

# TestContainers tests run as part of the normal surefire `mvn test` (requires Docker).
# There are no failsafe *IT classes and no separate integration-test profile.
mvn test -pl openespi-common

# openespi-common's load test (PerformanceConstraintTest, @Tag("performance")) is out of the default run (#376);
# CI runs it in its own job, test (openespi-common performance). To run it alone (-Dtest=PerformanceConstraintTest
# without -Dgroups runs nothing: the default run excludes the tag):
mvn test -pl openespi-common -Dgroups=performance

# What CI runs per module (matrix in .github/workflows/ci.yml): install upstream, then verify.
# For openespi-authserver this is the full suite (unit + MySQL Testcontainers tests) since #129;
# add -Dgroups=testcontainers-it to run only the Docker-backed integration tests.
mvn install -DskipTests -pl <module> -am && mvn verify -pl <module>
```

### Run Applications
```bash
# Data Custodian (spring-boot:run defaults to dev-mysql via the pom's spring-boot.run.profiles, as does the AS's,
# the TP's to local; the default applies only while SPRING_PROFILES_ACTIVE is unset, so the variable still chooses)
cd openespi-datacustodian && mvn spring-boot:run
# A packaged DC, TP or AS jar has no default profile (#368, GHSA-4h4v-hh24-64hj): set SPRING_PROFILES_ACTIVE, or it
# refuses to start (no profile is held to the deployment rule for configured secrets)

# With specific profile
cd openespi-datacustodian && mvn spring-boot:run -Dspring-boot.run.profiles=dev-postgresql

# Authorization Server
cd openespi-authserver && mvn spring-boot:run

# Third Party
cd openespi-thirdparty && mvn spring-boot:run
```

### Run Single Test
```bash
# Always name the module with -pl: run from the root without it, -Dtest fails in every module that lacks the class
mvn test -pl openespi-common -Dtest=UsagePointRepositoryTest

# One method: most test classes group their methods in @Nested classes, addressed as Outer$Nested
# (quote it in bash; in PowerShell put --% before -Dtest)
mvn test -pl openespi-common -Dtest='UsagePointRepositoryTest$CrudOperationsTest#shouldSaveAndRetrieveUsagePointSuccessfully'
```

## Architecture

### Module Dependencies
The monorepo has five modules with these dependencies:
- **openespi-handoff** → Pure-infrastructure signed-handoff codec (HMAC + Jackson + JPA `handoff_nonces`) for the AS↔DC customer-flow redirect contract. Carries NO ESPI domain types.
- **openespi-common** → Foundation ESPI library (no dependencies on other modules)
- **openespi-datacustodian** → Depends on openespi-common and openespi-handoff (handoff is used by `web/authorize/` and contributes Flyway `V4__Create_Handoff_Nonces.sql`)
- **openespi-authserver** → Depends on openespi-handoff only (NO dependency on openespi-common)
- **openespi-thirdparty** → Depends on openespi-common

IMPORTANT: The Authorization Server (openespi-authserver) does NOT depend on openespi-common. It has its own entity definitions, repositories, and services for OAuth2 authorization. Its only shared module is openespi-handoff, which must stay free of ESPI domain types to preserve this invariant.

### Domain Model Structure
The domain model is organized in `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/domain/`:
- **domain/common/** - Shared base entities (IdentifiedObject, LinkType, etc.)
- **domain/usage/** - ESPI energy usage entities (UsagePoint, MeterReading, IntervalBlock, ReadingType, RetailCustomer, etc.)
- **domain/customer/** - Customer entities from customer.xsd schema (CustomerAccount, CustomerAgreement, ServiceSupplier, Meter, etc.)

All ESPI domain entities extend `IdentifiedObject` which provides:
- UUID primary key (`id`)
- Self-reference URI (`selfLink`)
- Up-reference URI (`upLink`)
- XML marshalling support

### Service Layer Pattern
Services follow a consistent interface-implementation pattern:
- **Interfaces**: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/`
- **Implementations**: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/impl/`

Services are organized by domain:

**Usage Domain Services** (energy data from usage.xsd):
- `UsagePointService` - Energy usage point management
- `MeterReadingService` - Meter reading data
- `IntervalBlockService` - Time-series interval data
- `ReadingTypeService` - Reading type metadata
- `UsageSummaryService` - Usage aggregation summaries
- `ElectricPowerQualitySummaryService` - Power quality metrics
- `TimeConfigurationService` - Timezone and time parameters
- `RetailCustomerService` - Retail customer management (part of usage.xsd)

**Customer Domain Services** (from customer.xsd, in `service/customer/`):
- `CustomerAccountService` - Customer account management
- `CustomerAgreementService` - Customer agreements
- `CustomerService` - Customer information
- `EndDeviceService` - End device information
- `MeterService` - Meter device information
- `ProgramDateIdMappingsService` - Program date/ID mappings
- `ServiceLocationService` - Service location data
- `StatementService` - Billing statements

Note: ServiceSupplier has an entity, DTO, and mapper but no repository or service yet.

**Cross-Cutting Services**:
- `AuthorizationService` - OAuth2 authorization management
- `SubscriptionService` - Third-party subscriptions
- `ApplicationInformationService` - Application registration
- `NotificationService` - Event notifications
- `BatchListService` - Batch operations
- `DtoExportService` - Entity to DTO mapping and XML export

### REST API Structure
REST controllers are in `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/`:
- **web/api/** - ESPI RESTful API endpoints. GET-only (feed + entry) for ApplicationInformation, Authorization, Customer, CustomerAccount, UsagePoint, MeterReading, ReadingType, IntervalBlock, UsageSummary, ElectricPowerQualitySummary, plus `Batch/Subscription/{id}` (#279: `UsageSubscriptionController` + `SubscriptionFeedAssembler`, one feed of the subscription's usage data; access via `ScopeResolver.canReadSubscription`; its customer counterpart `CustomerSubscriptionController` for `Batch/RetailCustomer/{id}` comes with #313). The six usage resources are thin controllers on the E1 resource engine (#187): `ResourceEngine` serves any resource described by a `UsageResource` (the six descriptors are in `UsageResources`). `web/api/scope/` holds `ScopeResolver`, `ResourceScope`, `EspiQueryOptions` (`ResourceScope`/`EspiQueryOptions` not yet wired into the per-resource controllers).
- **web/custodian/** - Data custodian admin portal (home, BatchList notification send, settings)
- **web/customer/** - Retail customer portal; most classes here are original legacy code with `@Controller` commented out
- **web/authorize/** - Customer authorization (per-FB consent) screen delegated from the AS
- **internal/backchannel/** - AS→DC subscription-provisioning back-channel

Current state (see the #255 roadmap for priorities, and epic #119 "Remediation: ESPI REST controller modernization" for the controller work):
- All write endpoints (POST/PUT/DELETE) were deliberately removed in #166 and are deferred.
- Not yet implemented: `Batch/Bulk`, `Batch/RetailCustomer`, `Subscription/{id}`, RetailCustomer-scoped URIs, LocalTimeParameters, ReadServiceStatus, and the CustomerAgreement/ServiceSupplier/ServiceLocation/Meter/EndDevice/Statement/ProgramIdMappings endpoints.
- **No resource is addressed through `/Subscription/{id}/...`** (#290). A Subscription is tied to one access token and Authorization, so such an href would change with every grant, violating REQ.21.6.1.1.6's unique, repeatable identifiers (owner ruling, CMDTest#1036). Usage resources are served and linked only in the ROOT form (`UsagePoint/{id}`, `MeterReading/{id}`, ...) and the RetailCustomer XPath collections (`RetailCustomer/{retailCustomerId}/UsagePoint/{id}/MeterReading`, `.../MeterReading/{id}/IntervalBlock`, `.../UsageSummary`, `.../ElectricPowerQualitySummary`). `Batch/Subscription/{id}` takes nothing after the id.
- Row-level access (#286): `web/api/SubscriptionAccess.reader(auth)` is the one place the usage controllers ask which rows a token may read. The DataCustodian admin reads every row; a customer token the rows of its own subscription (`resourceURI`): the UsagePoints its commodity FBs cover and their MeterReadings, IntervalBlocks and ReadingTypes, and those UsagePoints' summaries (any UsagePoint's in the subscription for a token with summary FBs only); IntervalBlocks and summaries within its `HistoryLength` (`Grants.withinHistory`, the same ceiling as `Batch/Subscription`). Any other token gets 403. A root collection holds the reader's rows; a root entry it may not read is 404. A RetailCustomer XPath path is 403 unless the token's own retail customer. `/Customer` and `/CustomerAccount` stay DataCustodian admin only until the customer-scoped paths exist (#291).
- Atom links: `web/api/UsageEntries` builds every usage entry, the same in `Batch/Subscription`, the root and XPath feeds and read on its own (`BaseExportService.buildEntry`): `self` and `up` (its root collection), and the `related` links of the GBA model's `<<link>>` associations, both ends, per DataSDK `REQ21_atom-link-matrix.md`. A UsagePoint links its LocalTimeParameters, and its MeterReadings and summaries each as an `espi-entry` link plus an `espi-feed` link to the XPath collection; a MeterReading its ReadingType, its UsagePoint and its IntervalBlocks (likewise); an IntervalBlock its MeterReading; a summary its UsagePoint; a ReadingType its MeterReadings; a LocalTimeParameters (in `Batch/Subscription`) its UsagePoints. Reverse links are always entries; links to children name only those the token may read. Link types are `espi-...` for usage and `cust-...` for customer resources (`BaseExportService.linkTypePrefix`). The usage feeds do not yet apply the `published-*`/`updated-*` query parameters (only `Batch/Subscription` does).
- ESPI defines no pagination: a customer token's feeds hold every entry it may read. The `limit`/`offset` parameters on the root collections apply to the DataCustodian admin only: a non-ESPI admin convenience, not part of the API a Third Party uses.
- FB gates (#187): `ResourceFbPolicy` + `EspiResource` (openespi-common `common/scope/`, beside `FunctionBlock`) say which Function Blocks each resource needs; usage resources FB_4 + a commodity FB, `Batch/Subscription` FB_4 + an electricity/gas/water FB, customer resources FB_51 + their own FB (FB_71 for Statement), `Batch/RetailCustomer` FB_51. The customer endpoints (#313) are to be built on the engine.

### DTO and Mapping Layer
The project uses MapStruct for entity-to-DTO mappings:
- **DTOs**: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/dto/`
- **Mappers**: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/mapper/`

DTOs mirror ESPI XML schema structure and are used exclusively for XML representations. JSON is only used by openespi-authserver for OAuth2 operations.

#### JAXB Annotation Guidelines
**CRITICAL: JAXB annotations MUST only be applied to DTO classes, NEVER to entity or embeddable classes.**

- **Entity/Embeddable Classes** (`domain/` packages):
  - Use JPA annotations only: `@Entity`, `@Table`, `@Column`, `@Embeddable`, etc.
  - **ABSOLUTELY NO JAXB annotations**: Do not use `@XmlType`, `@XmlAccessorType`, `@XmlElement`, `@XmlRootElement`
  - Purpose: JPA persistence layer only

- **DTO Classes** (`dto/` packages):
  - Use JAXB annotations: `@XmlType`, `@XmlAccessorType`, `@XmlElement`, `@XmlRootElement`
  - NO JPA annotations
  - Purpose: XML marshalling/unmarshalling only

**If an embeddable class needs XML serialization but has no DTO:** Create a corresponding DTO class rather than adding JAXB annotations to the embeddable. This rule has NO exceptions.

**Rationale:** When both entity and DTO classes have JAXB annotations with the same XML type name and namespace, JAXB throws `IllegalAnnotationsException` due to duplicate type definitions when both are loaded in the same context. This strict separation ensures:
1. Clean architecture (persistence vs. presentation layers)
2. No JAXB namespace conflicts
3. Entities can be refactored without affecting XML schema
4. DTOs can be optimized for XML without affecting database schema

## Database Management

### Supported Databases
- **MySQL 8.0+** (primary development database)
- **PostgreSQL 15+** (production recommended)
- **H2** in memory: the `local` profiles and the `test` test profiles only (Testcontainers run MySQL and PostgreSQL, never H2)

### Spring Profiles
Application profiles (`src/main/resources`):
- DC, TP and AS: `local` (H2; the TP's `mvn spring-boot:run` default), `dev-mysql` (the DC's and the AS's `mvn spring-boot:run` default), `dev-postgresql`. A packaged jar has no default profile (#368).
- AS only: `prod` (TLS 1.3, every secret from the environment) and `espi40`; its Docker image adds `docker` from `openespi-authserver/docker/config/application-docker.yml`.
- openespi-common's jar still ships `docker`, `prod`, `aws-sandbox` and `local` files that leak into the DC and TP (#273); #374 reduces every app to `local`, `dev-mysql`, `dev-postgresql` and `prod`.

Test profiles (`src/test/resources`): `test` (H2; common, DC, TP), `test-mysql` and `test-postgresql` (common's Testcontainers bases), `testcontainers` (AS).

### Database Migrations
Flyway manages database schema migrations. The DC and TP share one version sequence: V1 and V3 (common), V2 (common, per vendor), V4 (handoff nonces, DC only), V5 and V6 (common), V7 (TP only).
- **Shared scripts**: `openespi-common/src/main/resources/db/migration/` - `V1__Create_Base_Tables.sql`, `V3__Create_additiional_Base_Tables.sql`, `V5__Add_authorization_correlation_id.sql`, `V6__Add_authorization_client_registration_id.sql`
- **Vendor-specific scripts**: `openespi-common/src/main/resources/db/vendor/{mysql,postgres,h2}/V2__*_Specific_Tables.sql`
- **Third Party**: `openespi-thirdparty/src/main/resources/db/thirdparty/{mysql,postgres,h2}/V7__Create_subscription_feed_fetches.sql` (#89) runs after the common scripts; V7 is reserved for it in the shared version sequence (V4 is the handoff nonces, used by the DC only)
- **Authorization Server**: has its own Flyway scripts under `openespi-authserver/src/main/resources/db/vendor/`; these currently diverge by vendor (MySQL V4–V6 are `.disabled` and there is no MySQL V3; see #145). The PostgreSQL set applies in full on a fresh database and `PostgreSqlTestcontainersIntegrationTest` runs it (#152)
- **Run migrations**: Automatically on application startup with `spring.flyway.enabled=true`

IMPORTANT: When adding/modifying entities, ensure Flyway migration scripts are updated to match JPA entity definitions.

**Until the initial release, every database is modifiable in place** (owner decision, 2026-12-07). Nothing has been released or deployed, so the Flyway migrations of every module (common, DC, TP, AS, handoff; every vendor) may be edited in place to fix a wrong definition: correct the migration that introduced it instead of adding a later migration that repairs existing rows. An existing database then fails Flyway validation (checksum mismatch) and is dropped and recreated; never `flyway repair` it, which would keep the old definition. After the initial release this no longer holds: applied migrations are never edited, and changes go in new migrations.

## Key Technologies

The one list of versions (as resolved on `main`, 2026-12-09). Spring Boot's parent pom manages everything except MapStruct and Lombok; Dependabot raises them, so check `pom.xml` before relying on a patch version.

- **Java** 25; **Jakarta EE** 11 (Servlet 6.1, Persistence 3.2)
- **Spring Boot** 4.2.0: **Spring Framework** 7.1, **Spring Security** 7.2 (OAuth2 resource server and client; Spring Authorization Server ships inside it, used by openespi-authserver only), **Spring Data** 2026.1
- **Hibernate ORM** 7.4, **Flyway** 12.11, **HikariCP** 7.1, **Jackson** 3.1 (the AS's OAuth2 JSON only)
- **Tests:** JUnit Jupiter 6.1, Mockito 5.24, Testcontainers 2.0 (MySQL and PostgreSQL)
- **Build:** Maven 3.9+, MapStruct 1.6.3, Lombok 1.18.48
- **UUID primary keys:** every entity uses UUID version 5, never `Long` ids
- **Spring Framework 7.1 deprecations to avoid in new code:** `RestTemplate` / `TestRestTemplate` (use `RestClient` / `RestTestClient`); `server.forward-headers-strategy` (use `server.request.header.forwarded.strategy`, #298)

## ESPI Compliance (REQ.21 v4.1)

This codebase implements NAESB REQ.21 ESPI for Green Button data exchange, targeting version 4.1. REQ.21 v4.1 changes no wire behavior or schema relative to 4.0; its only substantive change is the deprecation of SFTP bulk (FB_34, FB_66), already reflected in `FunctionBlock.DEPRECATED_IDS`.

### XML Schema Files
- **`schema/ESPI_4.0/`** (`openespi-common/src/main/resources/`): `espi.xsd` (usage data), `customer.xsd` (customer data). These are content-identical to the official REQ.21 v4.1 schemas (`version="4.0.20231213"`) and are the validation target for certification.
- **`schema/ESPI_4.1/customer_4.1.xsd`**: a deliberate GBA refactoring of the customer schema that simplifies the structure and removes unnecessary intermediate classes. It is NOT the official NAESB file. `ESPI_4.1/atom.xsd` is the Atom schema.

### Atom Feed Format
ESPI uses Atom XML feeds for data exchange. Key patterns:
- Each resource has both feed (collection) and entry (single item) representations
- Feed and Entry self-links use pattern: `https://{host}/DataCustodian/espi/1_1/resource/{resource}/{id}` (where {resource} is the entity being received or sent)
- Entry links include `rel="self"` (resource URL), `rel="up"` (parent collection), `rel="related"` (related resources)
- All IDs are Type 5 UUIDs in format: `urn:uuid:xxxxxxxx-xxxx-5xxx-xxxx-xxxxxxxxxxxx`
- Link type attributes use `espi-entry/{resource}` or `espi-feed/{resource}` format
- Each entry carries its resource inside a bare `<atom:content>` (no `type`); feeds and entries have no `atom:author` (privacy). This is an ESPI profile of RFC 4287: do not "fix" it to match the RFC. See `docs/ESPI_ATOM_PROFILE.md`; `EspiXmlSchemaValidator` (openespi-common `xml/`) validates against atom.xsd + espi.xsd + customer.xsd

### Resource ids (#368, #372)
- Every ESPI resource id is `v5(custodian namespace, "<Type>:" + secret + ":" + key)`, built by `CustodianIdGenerator` (openespi-common `ids/`), one method per resource; the business key of each resource is in `docs/superpowers/specs/2026-12-05-372-custodian-resource-ids-design.md`. Child keys contain the parent's stored id (`MeterReading` = `{UsagePoint id}:{channel key}`, `IntervalBlock` = `{MeterReading id}:{interval start}`, accounts and agreements qualified by their `ServiceSupplier` id). Feed ids are `feedId(feed href)`, also in the custodian namespace. No random (v4) or time-salted id anywhere; the creator derives the id and a service never invents one.
- A DC Authorization's id comes from the grant: `authorizationId(correlationId)`; its Subscriptions `subscriptionId(authorization id, ENERGY | CUSTOMER | BULK)`. The back-channel refuses a missing, padded or over-64-character `correlation_id`. A new `AuthorizationEntity` is persisted, not merged (`Persistable`), so a derived id already stored fails instead of overwriting.
- **The secret is permanent once ids are published**: changing `espi.ids.name-secret` (or the custodian domain) changes every id.
- `RetailCustomerEntity` has an immutable `partyId` (no setter, `updatable = false`): a utility customer's billing party id, or `"user:" + username` (as at creation) for a DC admin or a Third Party user. Its UUID v5 id is derived from it: `v5(custodian namespace, "RetailCustomer:" + secret + ":" + partyId)`, the namespace being `v5(DNS, espi.ids.custodian-domain)`.
- Create rows only through `RetailCustomerFactory.customer(...)` / `account(...)` (openespi-common `service/`); main code never calls the entity's argument constructor. Check for a duplicate by the derived id before saving, and never put the `partyId` or the secret in a log line, message, `toString()`, ESPI XML, link, the handoff or the back-channel.
- `espi.ids.custodian-domain` and `espi.ids.name-secret` (`ESPI_IDS_CUSTODIAN_DOMAIN`, `ESPI_IDS_NAME_SECRET`) are required, never in a base `application.yml`. The committed dev values are in the `local`, `dev-mysql`, `dev-postgresql` and `test*` profile files (DC `datacustodian.dev.invalid`, TP `thirdparty.dev.invalid`); the dev secret refuses to start outside those profiles.
- The AS carries the id as a validated lowercase UUID `String` (handoff principal, back-channel `retail_customer_id`); it never takes the DC's types.
- Every example id in code, tests, contracts and docs is at least 48 bits: UUID v5 values, or `{placeholder}`s in prose. Follow-up: #373 (separate Third Party users and the DC admin login from `RetailCustomerEntity`).

### Core ESPI Resources

**Usage Domain Resources** (from usage.xsd):
- **UsagePoint**: Represents a metering point (e.g., electric meter)
- **MeterReading**: Collection of interval blocks for a usage point
- **IntervalBlock**: Time-series data with individual reading intervals
- **ReadingType**: Metadata describing measurement characteristics
- **ElectricPowerQualitySummary**: Power quality metrics
- **UsageSummary**: Aggregated usage statistics
- **LocalTimeParameters**: Timezone configuration
- **RetailCustomer**: Retail customer information

**Customer Domain Resources** (from customer.xsd):
- **CustomerAccount**: Customer billing account
- **CustomerAgreement**: Agreement between customer and supplier
- **ServiceSupplier**: Utility or energy service provider
- **Meter**: Physical meter device information
- **ServiceLocation**: Physical location of service delivery
- **Statement**: Billing statement information

## Development Workflow

### Branch Strategy
- **Main branch**: `main` (production-ready code)
- **Feature branches**: `feature/description` for new features
- **Bug fixes**: `fix/description` for bug fixes
- **Always create feature branch before making changes** - never commit directly to main

### Testing Requirements
- All tests must pass before committing: `mvn test`
- Run tests for affected module and its dependents: `mvn test -pl <module> -am`
- TestContainers-based tests (Docker required) run inside the normal `mvn test`; there are no failsafe `*IT` classes and no separate integration-test profile (removed in #193)
- openespi-common's MySQL and PostgreSQL tests extend `AbstractMySqlIntegrationTest` / `AbstractPostgreSqlIntegrationTest` and take their containers from `SharedContainers`: one container per database per run, one cached Spring context per database (#376). No test class holds a container field of its own (annotated or not); never add `@ActiveProfiles`, `@DynamicPropertySource`, `@TestPropertySource`, `@Import`, `@DirtiesContext`, `@ContextConfiguration`, `@SpringBootTest`, a test slice or `@AutoConfigure...` annotation, or a `@MockitoBean` (field or class) to a subclass or its `@Nested` classes; `ContainerLifecycleGuardTest` fails on it. The database outlives each test class, so a test that commits rows uses unique values
- openespi-authserver runs its full suite in CI (#129); its Docker-backed tests are tagged `@Tag("testcontainers-it")` (via `AbstractAuthserverIntegrationTest`) so they can be run alone with `-Dgroups=testcontainers-it`
- **IMPORTANT**: Use AssertJ chained assertions - combine all assertions for a single object into one assertion chain
  - Good: `assertThat(retrieved).isPresent().hasValueSatisfying(device -> assertThat(device).extracting(...).containsExactly(...))`
  - Bad: Multiple separate `assertThat()` statements for the same object
  - This improves readability and provides better failure messages

### Code Review Requirements
The same procedure is used in the CMDCertification repository; keep the two in step. It is a written rule, not a CI gate (the `protect-main` ruleset requires only `ci-ok` and `pr-title`).

- **REQUIRED**: every pull request that changes anything under a module's `src/` directory (`src/main` or `src/test`, in any module) gets a `/code-review` before it is merged. PRs that change only docs, CI workflows, root files or `pom.xml` (including Dependabot build-only PRs) rely on the CI checks.
- **Levels**, lowest to highest: `low`, `medium`, `high`, `xhigh`, `ultra` (billed, multi-agent in the cloud). Never `max`.
- **First review: the whole PR, at its risk level.**
  - `/code-review high <PR>` for security-sensitive code: authentication, authorization, OAuth 2.0 / token handling, the AS↔DC handoff, row-level access, TLS, credential or token logging, or anything a Third Party or the AS can reach that decides what data is released;
  - `/code-review medium <PR>` for everything else;
  - `ultra` (billed) only for a large change, such as a framework upgrade, and only when the owner approves it. Never `max`.
  - **Always name the level**: with none, the skill reuses the last level typed.
  - Run it after the PR is open; CI can run at the same time.
- **Owner approval first:** when a review round reports, summarize every finding with a recommended resolution (fix, answer, or file) and get the owner's approval before changing code, filing issues or answering on the PR.
- **Every finding** is fixed on the PR branch (with a test where it changes behaviour), answered on the PR with the reason it stands, or filed as an issue and added to the #255 roadmap, before merging. The PR description lists each finding and where it went.
- **In security-sensitive code, a nit that adds new behaviour is filed, not fixed in the same PR** (an issue on the #255 roadmap). A nit that only corrects or tightens what the PR already does may be fixed. New behaviour added to settle a nit brings new code to review, and on #361 such fixes (a host-name fallback for one nit, an audit trail for another) produced the findings of the next two rounds.
- **Any `src/` change pushed after a review gets its own review before merging**, including the commits that fix review findings, however small. A re-review:
  - **covers only the commits since the previous review**, not the whole PR again, and says so when it is started;
  - **is given the findings already ruled on**, so it does not raise them again; if it repeats one anyway, point to the earlier ruling;
  - **steps down one level from the previous review** (`ultra` → `xhigh` → `high` → `medium`), **but never below what its own changes need**: `medium` for any production or test change (`low` does not read test files), `high` for security-sensitive code. `low` only for comments, documentation text or a single configuration value in production code. Each round on a PR finding less and nothing blocking is why: repeating the full level costs more than it finds and never ends;
  - **goes one level up instead after a round that found a real correctness or security bug in the PR's own changes**. A bug that was already there before the PR, which the review uncovers, is fixed or filed like any finding but does not raise the level, and neither does a round of nits;
  - **from `high`, going up means `xhigh`; from `xhigh`, it means asking the owner whether to run `ultra`** (billed), and without that approval the next round stays at `xhigh`.
- **Stopping:** the cycle ends when a review leads to no further `src/` change. Rounds are counted from the first review (round 1). If a third round still finds a real bug (in the PR's own changes or not), stop the automated reviews and have the owner review the design.
- **Merging:** not until the last review is done, its fixes are pushed, and CI is green on the final commit.

### Common Development Patterns

#### File Modification Best Practices
**CRITICAL: Always use the Edit tool with visible diffs instead of sed/awk for file modifications**

- **NEVER use sed, awk, or bash text manipulation** for modifying source code or test files
- **ALWAYS use the Edit tool** which shows explicit diffs for review
- **Benefits of Edit tool**:
  - Changes are visible and reviewable before execution
  - Prevents cascading errors from bulk updates
  - Easy to verify correctness with explicit old_string → new_string diff
  - Catches errors immediately rather than discovering them during compilation

- **When multiple files need the same change**:
  - Use multiple Edit tool calls (one per file) in a single message
  - Show exactly what's changing in each file
  - Do NOT use sed/awk loops even if it seems more efficient

- **Exception**: Only use bash text tools (grep, find) for **searching/analysis**, never for modifications

**Example - WRONG approach:**
```bash
# DON'T DO THIS - sed makes changes invisibly
sed -i '' 's/OldClass/NewClass/g' src/**/*.java
```

**Example - CORRECT approach:**
```
# DO THIS - Use Edit tool with explicit diffs
Edit tool call showing:
old_string: "import com.example.OldClass;"
new_string: "import com.example.NewClass;"
```

This practice prevents issues like missing imports, broken references, and compilation errors that are difficult to track down.

#### Adding New ESPI Entity
1. Create entity in `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/domain/usage/` (or `/customer/`)
2. Extend `IdentifiedObject` base class
3. Add JPA annotations (`@Entity`, `@Table`, `@Column`)
4. Create repository interface in `repositories/`
5. Create service interface and implementation in `service/` and `service/impl/`
6. Create DTO in `dto/` package
7. Create MapStruct mapper interface in `mapper/`
8. Add Flyway migration script in `db/migration/`
9. Write unit tests and integration tests

#### JPA Mapping Guidelines
- All entities use `@Id` with `UUID` type, not `Long`
- Use `@JoinColumn` for foreign keys with explicit `name` attribute
- Avoid `@Where` annotation conflicts with `@JoinColumn` on the same field
- Be careful with `@ElementCollection` and `@CollectionTable` for embedded collections
- Phone numbers and addresses are embedded collections using `@ElementCollection`
- **toString() method sequencing**: Entity toString() methods MUST follow the exact database field sequence from Flyway migration scripts. Standard sequence is: id, description, created, updated, published, upLink, selfLink, [type-specific fields in database column order], relatedLinks (if present as last field). Always verify toString() matches the CREATE TABLE statement column order.

#### REST Controller Development
- Controllers in `openespi-datacustodian` implement ESPI REST API
- Use `@RestController` and `@RequestMapping` annotations
- New ESPI resource endpoints should be built on the E1 resource engine (#187) rather than as new per-resource controllers
- FB-to-resource gating has a single source of truth - `ResourceFbPolicy` / `EspiResource` (openespi-common `common/scope/`); `SecurityConfiguration`'s URL gates and `SubscriptionAccess`'s grants read it - do not duplicate FB rules in controllers or security config
- Legacy controllers (`Long` ids, field `@Autowired`, commented-out bodies) remain in DC `web/customer/`, `web/custodian/RetailCustomerController`, `UploadController`, and most of openespi-thirdparty `web/`; port or delete them, do not copy their patterns

## Migration Status

Done (versions under "Key Technologies"):
- Java 25, Jakarta EE (javax → jakarta) and Spring Boot 4.2 (4.0 migration, then #303 / PR #337) in every module
- UUID Version 5 primary keys migrated from Long IDs, RetailCustomer included (#368): see "Resource ids" under ESPI Compliance
- OAuth2 on Spring Security 7: opaque reference tokens + introspection (#122, #160); customer login/consent delegated from the AS to the DC via openespi-handoff; OIDC removed (#134)
- Schema-compliance Phases 1-26 (entities, DTOs, mappers, Flyway for usage and customer domains) merged Dec 2025-Feb 2026

Still in progress (logic migration from the original OpenESPI code):
- ESPI REST API completion (see "REST API Structure" above)
- openespi-thirdparty: the notification receiver (`/espi/1_1/Notification`, unauthenticated as ESPI requires) acts only on URIs the TP stored itself (`notification/NotificationTargets`: an active Authorization's resource, customer resource or Authorization URI, or an ApplicationInformation's registration client URI, compared without the query, confirmed with `String.equals` because MySQL's collation ignores case), records them (every kind: customer `Batch/Subscription` and `Batch/RetailCustomer`, Bulk decided by the stored grant type, Authorization, ApplicationInformation) and answers 200 (GHSA-4jh5-c6xr-c68p). Nothing is fetched on a notification yet: #400 designs that (merge repeated notifications instead of dropping them, a token lock shared with the token store so a parallel refresh with a rotated refresh token cannot revoke or overwrite a grant, a total time limit per fetch, a stated single-instance limit), and each URI is to be read with its own token (owner ruling): a customer Authorization's resource URIs, its access token; a Bulk Authorization's resource URIs and every Authorization URI, the client access token; the registration client URI, the registration access token. The TP fetches the customer's `Batch/Subscription` feed, validates it against the ESPI XSDs (`espi.thirdparty.xml-validation` off/report/enforce, default report), saves every fetch in the TP-only `subscription_feed_fetches` table and shows it on `/subscription/{authorizationId}`; importing the feed into the usage tables is the remainder of #89. Most portal controllers are original legacy code whose views have no templates
- HTTPS with TLS 1.3 only on every AS/DC/TP interface is required before deployment (#298): the TP's `SubscriptionClient` already uses TLS 1.3 only and requires an https `espi.datacustodian.base-url` outside the local/dev profiles; the rest of #298 is open
- `RestTemplate` is deprecated since Spring Framework 7.1 (removal planned for 8.0, not yet scheduled). It is left only in the AS `DataCustodianIntegrationService` / `DataCustodianIntegrationConfig` (which call DC `/api/v1` endpoints that do not exist) and the TP's unused `SecurityConfiguration.restTemplate()` bean; #407 deletes them. New clients use `RestClient` (or `WebClient`), never `RestTemplate` or `TestRestTemplate` (use `RestTestClient` in tests)
- Entity field type/length verification against the XSDs (#101 Phases 2-3)

### Known Issues
The source of truth for status and priorities is the #255 roadmap ("Roadmap: operational, manually testable AS / DC / TP — prioritized open issues"); epic #119 ("Remediation: ESPI REST controller modernization") and its sub-issues track the REST controller work. The root `PHASE_*.md`, `MULTI_PHASE_SCHEMA_COMPLIANCE_PLAN.md`, `ISSUE_101_*.md`, `openespi-common/Phase_A-Flyway_Migration_Inventory.md`, `openespi-common/PROFILE_MIGRATION_SUMMARY.md`, `openespi-datacustodian/controll-update-status.md`, and `openespi-authserver/MIGRATION_ROADMAP.md` are historical and stale.

Known rule violations / defects to be aware of:
- `MeterMapper` ignores meter multipliers (silently dropped on export/import)
- Five orphaned `*_related_links` tables are still created in the vendor V2 scripts

## OAuth2 Security

### Authorization Flow
The system implements OAuth2 authorization code flow:
1. Third-party application requests authorization from openespi-authserver
2. The AS delegates customer login and per-Function-Block consent to the Data Custodian (signed handoff via openespi-handoff, `/authorize/delegate` → DC → `/oauth2/authorize/continue`)
3. Authorization server issues authorization code; on token exchange it calls the DC back-channel to provision the Subscription
4. Third-party exchanges code for an opaque access token (response includes `resourceURI`, `authorizationURI`, and `customerResourceURI` when FB_51 is granted)
5. Third-party accesses data custodian resources with the token; the DC validates it by introspection and enforces FB scopes

### Security Configuration
- **Authorization Server**: `openespi-authserver` - Spring Authorization Server (depends only on openespi-handoff)
- **Resource Server**: `openespi-datacustodian` - Validates opaque tokens via introspection; enforces FB scopes in `SecurityConfiguration` with the rules of `ResourceFbPolicy` (#187; customer resources need FB_51 and their own FB)
- **OAuth2 Client**: `openespi-thirdparty` - Third-party application using WebClient with OAuth2

### Configured secrets (GHSA-4h4v-hh24-64hj)
- **No credential falls back to a value written in this repository.** A secret has no default in code (`@Value("${...:}")`) or in a base `application.yml`; its dev value lives only in the dev profile files (local, dev-mysql, dev-postgresql, test*, and the AS's testcontainers).
- At startup, outside those profiles (no profile, or any non-dev profile in the set), the app refuses a secret that is missing, shorter than 32 characters, or a published value. AS and DC use `openespi-handoff`'s `ConfiguredSecretGuard` (handoff signing key, back-channel secret, and the DC's introspection client secret); the TP uses its own `ConfiguredSecretsCheck` with common's `EspiIdProperties.DEV_PROFILES` (its client secrets). A new secret gets the same treatment, and its committed dev values go in the guard's published list. Messages name the property and its environment variable, never the value.

## Troubleshooting

### Build Failures
- Ensure Java 25 is installed: `java -version`
- Clean build: `mvn clean install`
- Check for profile-specific issues: review active Spring profile

### Test Failures
- Ensure Docker is running for TestContainers tests
- Check database connection settings in application-test.yml
- Review test logs in `target/surefire-reports/`

### Application Startup Issues
- Check Spring profile is correctly set: `SPRING_PROFILES_ACTIVE`
- Verify database is accessible and schema is current
- Review application logs for JPA mapping errors
- Check for duplicate column mappings in entities

### JPA Mapping Errors
- Look for duplicate `@Column` or `@JoinColumn` definitions
- Check for conflicts between `@Where` and relationship mappings
- Verify Flyway migration scripts match entity definitions
- Review entity inheritance structure for mapping conflicts

## Additional Documentation

- **README.md** - Project overview and quick start
- **openespi-handoff/README.md** - AS↔DC signed-handoff contract
- **openespi-common/CONTRIBUTING.md** - Contribution guidelines
- **openespi-authserver/DEPLOYMENT_GUIDE.md** - Production deployment
- **openespi-authserver/CERTIFICATE_AUTHENTICATION.md** - Client certificate auth