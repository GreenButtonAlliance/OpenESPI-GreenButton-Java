# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

OpenESPI-GreenButton-Java is a monorepo implementation of the NAESB REQ.21 Energy Services Provider Interface (ESPI) specification for Green Button energy data standards, targeting REQ.21 version 4.1 (whose official schemas are content-identical to 4.0 — see "ESPI Compliance" below). The project runs on Java 25, Jakarta EE 11 and Spring Boot 4.2 (versions under "Key Technologies").

## Path-scoped rules (`.claude/rules/`)

Area-specific rules live in `.claude/rules/` and load only when a matching file is read or written (Read, Write, Edit; not Grep or Glob). **Before planning or reviewing work in one of these areas, read its rules file**, even if no matching file has been opened yet:

| Rules file | Loads for | Covers |
|---|---|---|
| `jaxb-dto-entity.md` | `**/domain/**`, `**/dto/**`, `**/mapper/**` Java files | JAXB only on DTOs, never on entities; JPA mapping and entity `toString()` order; adding an ESPI entity |
| `flyway.md` | `**/db/**`, `**/domain/**` Java files | Version sequence, vendor scripts, the AS's own scripts, editing migrations in place until the initial release |
| `common-tests.md` | `openespi-common/src/test/**` | `SharedContainers` and the annotations `ContainerLifecycleGuardTest` forbids |
| `datacustodian-api.md` | `openespi-datacustodian/src/**`, common `common/scope/` | DC REST API: resources served, row-level access, Atom links, no pagination, FB gates, controller rules |
| `thirdparty.md` | `openespi-thirdparty/src/**` | Notification receiver, Subscription fetch, token per URI, legacy TP code |

## Build and Test Commands

```bash
# Build all modules (handoff, common, datacustodian, thirdparty, authserver)
mvn clean install
# -Pspring-boot-only builds common, datacustodian and thirdparty only, and lacks openespi-handoff, which the DC needs

# Test all modules, or one module with its dependencies
mvn test
mvn test -pl openespi-datacustodian -am

# Testcontainers tests (Docker required) run inside the normal surefire `mvn test`:
# there are no failsafe *IT classes and no separate integration-test profile (removed in #193).
# openespi-common's load test is tagged "performance" and out of the default run (#376): -Dgroups=performance

# What CI runs per module (matrix in .github/workflows/ci.yml): install upstream, then verify.
# openespi-authserver runs its full suite (#129); -Dgroups=testcontainers-it runs only its Docker-backed tests.
mvn install -DskipTests -pl <module> -am && mvn verify -pl <module>

# Single test: always name the module with -pl (from the root without it, -Dtest fails in every module that lacks the class)
mvn test -pl openespi-common -Dtest=UsagePointRepositoryTest
# One method: most test classes group their methods in @Nested classes, addressed as Outer$Nested
# (quote it in bash; in PowerShell put --% before -Dtest)
mvn test -pl openespi-common -Dtest='UsagePointRepositoryTest$CrudOperationsTest#shouldSaveAndRetrieveUsagePointSuccessfully'
```

### Run Applications
```bash
# spring-boot:run defaults: DC and AS dev-mysql, TP local (pom spring-boot.run.profiles; only while
# SPRING_PROFILES_ACTIVE is unset). A packaged DC, TP or AS jar has no default profile (#368,
# GHSA-4h4v-hh24-64hj): set SPRING_PROFILES_ACTIVE, or it refuses to start.
cd openespi-datacustodian && mvn spring-boot:run
cd openespi-datacustodian && mvn spring-boot:run -Dspring-boot.run.profiles=dev-postgresql
cd openespi-authserver && mvn spring-boot:run
cd openespi-thirdparty && mvn spring-boot:run
```

## Architecture

### Module Dependencies
- **openespi-handoff** → Pure-infrastructure signed-handoff codec (HMAC + Jackson + JPA `handoff_nonces`) for the AS↔DC customer-flow redirect contract. Carries NO ESPI domain types.
- **openespi-common** → Foundation ESPI library (no dependencies on other modules)
- **openespi-datacustodian** → Depends on openespi-common and openespi-handoff (handoff is used by `web/authorize/` and contributes Flyway `V4__Create_Handoff_Nonces.sql`)
- **openespi-authserver** → Depends on openespi-handoff only (NO dependency on openespi-common)
- **openespi-thirdparty** → Depends on openespi-common

The Authorization Server (openespi-authserver) does not depend on openespi-common: it has its own entity definitions, repositories, and services for OAuth2 authorization. Its only shared module is openespi-handoff, which must stay free of ESPI domain types to preserve this invariant.

### Code Layout (openespi-common, `src/main/java/org/greenbuttonalliance/espi/common/`)
- `domain/common/` (shared base entities: `IdentifiedObject`, `LinkType`), `domain/usage/` (usage.xsd entities, RetailCustomer included), `domain/customer/` (customer.xsd entities). Every ESPI entity extends `IdentifiedObject`: UUID `id`, `selfLink`, `upLink`.
- `dto/` and `mapper/`: JAXB DTOs and MapStruct mappers (rules in `jaxb-dto-entity.md`). DTOs are for XML only; JSON is used only by the AS for OAuth2.
- `service/` interfaces, `service/impl/` implementations (customer services in `service/customer/`); `repositories/`; `ids/` (`CustodianIdGenerator`); `common/scope/` (`FunctionBlock`, `ResourceFbPolicy`, `EspiResource`); `xml/` (`EspiXmlSchemaValidator`).

The DC's REST controllers are in `openespi-datacustodian/.../web/` (`api/`, `custodian/`, `customer/`, `authorize/`) and `internal/backchannel/` (details in `datacustodian-api.md`).

## Database Management

- **MySQL 8.0+** (primary development database); **PostgreSQL 15+** (production recommended); **H2** in memory: the `local` profiles and the `test` test profiles only (Testcontainers run MySQL and PostgreSQL, never H2)
- **Flyway** runs on startup. When adding or modifying an entity in any module, update its Flyway migration to match. Until the initial release, migrations are corrected in place, never repaired by a later migration (details, and the version sequence, in `flyway.md`).

### Spring Profiles
Application profiles (`src/main/resources`):
- DC, TP and AS: `local` (H2; the TP's `mvn spring-boot:run` default), `dev-mysql` (the DC's and the AS's `mvn spring-boot:run` default), `dev-postgresql`. A packaged jar has no default profile (#368).
- AS only: `prod` (TLS 1.3, every secret from the environment) and `espi40`; its Docker image adds `docker` from `openespi-authserver/docker/config/application-docker.yml`.
- openespi-common's jar still ships `docker`, `prod`, `aws-sandbox` and `local` files that leak into the DC and TP (#273); #374 reduces every app to `local`, `dev-mysql`, `dev-postgresql` and `prod`.

Test profiles (`src/test/resources`): `test` (H2; common, DC, TP), `test-mysql` and `test-postgresql` (common's Testcontainers bases), `testcontainers` (AS).

## Key Technologies

The one list of versions (as resolved on `main`, 2026-12-28). Spring Boot's parent pom manages everything except MapStruct and Lombok; Dependabot raises them, so check `pom.xml` before relying on a patch version.

- **Java** 25; **Jakarta EE** 11 (Servlet 6.1, Persistence 3.2)
- **Spring Boot** 4.2.1: **Spring Framework** 7.1, **Spring Security** 7.2 (OAuth2 resource server and client; Spring Authorization Server ships inside it, used by openespi-authserver only), **Spring Data** 2026.1
- **Hibernate ORM** 7.4, **Flyway** 12.11, **HikariCP** 7.1, **Jackson** 3.1 (the AS's OAuth2 JSON only)
- **Tests:** JUnit Jupiter 6.1, Mockito 5.24, Testcontainers 2.0 (MySQL and PostgreSQL)
- **Build:** Maven 3.9+, MapStruct 1.6.3, Lombok 1.18.48
- **UUID primary keys:** every entity uses UUID version 5, never `Long` ids
- **Spring Framework 7.1 deprecations to avoid in new code:** `RestTemplate` / `TestRestTemplate` (use `RestClient` or `WebClient` / `RestTestClient`; none left since #407); `server.forward-headers-strategy` (use `server.request.header.forwarded.strategy`, #298)

## ESPI Compliance (REQ.21 v4.1)

This codebase implements NAESB REQ.21 ESPI for Green Button data exchange, targeting version 4.1. REQ.21 v4.1 changes no wire behavior or schema relative to 4.0; its only substantive change is the deprecation of SFTP bulk (FB_34, FB_66), already reflected in `FunctionBlock.DEPRECATED_IDS`.

### XML Schema Files
- **`schema/ESPI_4.0/`** (`openespi-common/src/main/resources/`): `espi.xsd` (usage data), `customer.xsd` (customer data). These are content-identical to the official REQ.21 v4.1 schemas (`version="4.0.20231213"`) and are the validation target for certification.
- **`schema/ESPI_4.1/customer_4.1.xsd`**: a deliberate GBA refactoring of the customer schema that simplifies the structure and removes unnecessary intermediate classes. It is NOT the official NAESB file. `ESPI_4.1/atom.xsd` is the Atom schema.

### Atom Feed Format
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

## Development Workflow

### Branch Strategy
- **Main branch**: `main` (production-ready code)
- **Feature branches**: `feature/description` for new features; **bug fixes**: `fix/description`
- **Always create feature branch before making changes** - never commit directly to main

### Testing Requirements
- All tests must pass before committing: `mvn test`
- Run tests for affected module and its dependents: `mvn test -pl <module> -am`
- openespi-common's MySQL and PostgreSQL tests share containers through `SharedContainers`; the annotations they may not carry are in `common-tests.md`
- openespi-authserver's Docker-backed tests are tagged `@Tag("testcontainers-it")` (via `AbstractAuthserverIntegrationTest`)
- Use AssertJ chained assertions: combine all assertions for a single object into one assertion chain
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
  - `ultra` (billed) only for a large change, such as a framework upgrade, and only when the owner approves it.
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

### File Modification
Modify files with the Edit tool, not sed, awk or other bash text manipulation; bash text tools (grep, find) are for searching and analysis only. When several files need the same change, make one Edit call per file (in a single message), not a sed/awk loop. The diffs are reviewable before they run, and errors (missing imports, broken references) surface at once instead of at compile time.

## Migration Status

Done (versions under "Key Technologies"):
- Java 25, Jakarta EE (javax → jakarta) and Spring Boot 4.2 (4.0 migration, then #303 / PR #337) in every module
- UUID Version 5 primary keys migrated from Long IDs, RetailCustomer included (#368): see "Resource ids" under ESPI Compliance
- OAuth2 on Spring Security 7: opaque reference tokens + introspection (#122, #160); customer login/consent delegated from the AS to the DC via openespi-handoff; OIDC removed (#134)
- Schema-compliance Phases 1-26 (entities, DTOs, mappers, Flyway for usage and customer domains) merged Dec 2025-Feb 2026

Still in progress (logic migration from the original OpenESPI code):
- ESPI REST API completion (`datacustodian-api.md`); write endpoints were removed in #166 and are deferred
- openespi-thirdparty: notification receiver and Subscription fetch work; nothing is fetched on a notification yet (#400), and the feed import into the usage tables is the remainder of #89 (`thirdparty.md`)
- HTTPS with TLS 1.3 only on every AS/DC/TP interface is required before deployment (#298): the TP's `SubscriptionClient` already uses TLS 1.3 only and requires an https `espi.datacustodian.base-url` outside the local/dev profiles; the rest of #298 is open
- Entity field type/length verification against the XSDs (#101 Phases 2-3)

### Known Issues
The source of truth for status and priorities is the #255 roadmap ("Roadmap: operational, manually testable AS / DC / TP — prioritized open issues"); epic #119 ("Remediation: ESPI REST controller modernization") and its sub-issues track the REST controller work. The root `PHASE_*.md`, `MULTI_PHASE_SCHEMA_COMPLIANCE_PLAN.md`, `ISSUE_101_*.md`, `openespi-common/Phase_A-Flyway_Migration_Inventory.md`, `openespi-common/PROFILE_MIGRATION_SUMMARY.md`, `openespi-datacustodian/controll-update-status.md`, and `openespi-authserver/MIGRATION_ROADMAP.md` are historical and stale.

Known rule violations / defects to be aware of:
- `MeterMapper` ignores meter multipliers (silently dropped on export/import)
- Five orphaned `*_related_links` tables are still created in the vendor V2 scripts

## OAuth2 Security

### Authorization Flow
1. Third-party application requests authorization from openespi-authserver
2. The AS delegates customer login and per-Function-Block consent to the Data Custodian (signed handoff via openespi-handoff, `/authorize/delegate` → DC → `/oauth2/authorize/continue`)
3. Authorization server issues authorization code; on token exchange it calls the DC back-channel to provision the Subscription
4. Third-party exchanges code for an opaque access token (response includes `resourceURI`, `authorizationURI`, and `customerResourceURI` when FB_51 is granted)
5. Third-party accesses data custodian resources with the token; the DC validates it by introspection and enforces FB scopes

### Security Configuration
- **Authorization Server**: `openespi-authserver` - Spring Authorization Server (depends only on openespi-handoff)
- **Resource Server**: `openespi-datacustodian` - Validates opaque tokens via introspection; enforces FB scopes in `SecurityConfiguration` with the rules of `ResourceFbPolicy` (#187; customer resources need FB_51 and their own FB)
- **OAuth2 Client**: `openespi-thirdparty` - Third-party application using WebClient with OAuth2

### Third Party registration (#251)
- `POST /oauth2/register` (RFC 7591, initial access token `client.create`) records the client at the DC in the same AS transaction, and returns `client_secret`, `registration_client_uri` (the AS URL), `resourceURI` (the DC's ApplicationInformation URL) and, unless `espi.authserver.registration.return-registration-access-token` is `false`, a `registration_access_token`. A registration must name `client_name`, `redirect_uris`, `grant_types` (exactly `authorization_code`, `refresh_token`, `client_credentials`), `scope`, `software_id`, `software_version` and `thirdPartyNotifyUri`.
- The registration access token has scope `FB=36_40`, lasts 6 hours, and opens two URLs, one format each: `GET /oauth2/register/{client_id}` at the AS (JSON, no `client_secret`; `ClientConfigurationController`) and the ApplicationInformation at the DC (Atom XML, the real secrets). At the AS, another client's id or a token of another kind gets one fixed 403; at the DC, another id is 404 and a token of another kind 403. `PUT` and `DELETE` are 405 until #451.
- `client_credentials` with `FB=36_40` issues a new token and replaces the old one at the AS and at the DC (`RegistrationTokenRenewal`). The AS never returns a client secret after registration: it keeps only a hash.

### Configured secrets (GHSA-4h4v-hh24-64hj)
- **No credential falls back to a value written in this repository.** A secret has no default in code (`@Value("${...:}")`) or in a base `application.yml`; its dev value lives only in the dev profile files (local, dev-mysql, dev-postgresql, test*, and the AS's testcontainers).
- At startup, outside those profiles (no profile, or any non-dev profile in the set), the app refuses a secret that is missing, shorter than 32 characters, or a published value. AS and DC use `openespi-handoff`'s `ConfiguredSecretGuard` (handoff signing key, back-channel secret, and the DC's introspection client secret); the TP uses its own `ConfiguredSecretsCheck` with common's `EspiIdProperties.DEV_PROFILES` (its client secrets and its field encryption key). A new secret gets the same treatment, and its committed dev values go in the guard's published list. Messages name the property and its environment variable, never the value.
- **Field encryption key (#251, #453):** `espi.field.encryption.key` (`ESPI_FIELD_ENCRYPTION_KEY`, 32 random bytes in canonical Base64; `FieldEncryptionKey` in common) encrypts a Third Party's client secret and registration access token, and an Authorization's tokens and code. The DC (`ApplicationInformationSettings`) and the TP (`ConfiguredSecretsCheck`) each have their own key and refuse to start without it, with a malformed one, or outside the dev profiles with a published dev key. Neither starts with a key that reads none of its stored secrets (`StoredSecretsCheck` in common; add a newly encrypted column there). `FieldEncryptionConverter` never stores or reads a value without a key: do not add a fallback. A query that needs no secret selects none (`AuthorizationUris`), because one undecryptable value fails the whole query. The DC also requires `espi.datacustodian.id` (`ESPI_DATACUSTODIAN_ID`): not a secret, the `dataCustodianId` it publishes.

## Additional Documentation

- **README.md** - Project overview and quick start
- **openespi-handoff/README.md** - AS↔DC signed-handoff contract
- **openespi-common/CONTRIBUTING.md** - Contribution guidelines
- **openespi-authserver/DEPLOYMENT_GUIDE.md** - Production deployment
- **openespi-authserver/CERTIFICATE_AUTHENTICATION.md** - Client certificate auth
