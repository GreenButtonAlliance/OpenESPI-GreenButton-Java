# #376 Test suite speed (openespi-common) — design

**Issue:** #376. **Size:** a small change (test code, one CI job). **Status:** approved by the owner 2026-12-04.

## Intent

A full `openespi-common` run takes ~48 minutes (994 tests, WSL, 2026-12-03), and every PR pays for it. Target: ~20 minutes, with no test dropped from CI.

## Goals

- MySQL and PostgreSQL each start **once per test run** in openespi-common, and the integration classes for one database share **one cached Spring context** (Flyway runs once per database, not once per class).
- `PerformanceConstraintTest` leaves the default run, and CI still runs it on every PR.
- A full openespi-common run measured before and after, both recorded on #376.

## Non-goals

- The Data Custodian, Third Party and authorization server modules (owner decision 2026-12-04): together they would save seconds. The DC has no container tests, the TP's two each use a different database, and the AS already shares one MySQL (`AbstractAuthserverIntegrationTest`). #376 gets a comment saying so.
- The issue's optional later steps (aligning H2 test configurations, running from WSL's own filesystem, parallel forks).

## Anti-goals

- Any test that silently stops running, or depends on another test's data or order.
- Timing assertions that fail the default run on a slow machine.

## Approaches

- **A. Static singleton containers in two abstract parents (chosen).** `AbstractMySqlIntegrationTest` and `AbstractPostgreSqlIntegrationTest` each start one container in a static block and hold the only `@DynamicPropertySource` for it; no `@Container`/`@Testcontainers`, so JUnit never stops it and Ryuk removes it at JVM exit. Identical configuration lets Spring's context cache serve every class of one database. Same pattern as the AS's `AbstractAuthserverIntegrationTest`.
- **B. Containers as Spring beans with `@ServiceConnection`.** Less property wiring, but a container lives and dies with its Spring context: the `@DataJpaTest` repository classes and the `@SpringBootTest` application tests use different contexts, so each would start its own container, and a context evicted from the cache takes its container with it. Diverges from the AS.
- **C. Testcontainers reuse (`withReuse`).** Needs a per-machine opt-in that CI does not have; it changes nothing in CI. Dropped.

## Decisions (owner, 2026-12-04)

- Approach A.
- **MySQL `mysql:9.5.0`** everywhere in openespi-common (the base class had 8.0, which is past end of life; the application tests, the TP and the AS schema tests already use 9.5.0). PostgreSQL stays `postgres:18`.
- **`PerformanceConstraintTest`:** remove `@DirtiesContext(AFTER_EACH_TEST_METHOD)` (a `@DataJpaTest`: each method already rolls back), and tag the class `@Tag("performance")`. The default surefire run excludes the tag; `-Dgroups=performance` runs it alone; a CI job runs it on every PR beside the module jobs, counted by `ci-ok`.

## Scope

- The 18 repository integration classes (`repositories/integration/*MySQLIntegrationTest`, `*PostgreSQLIntegrationTest`) and the two application tests (`migration/DataCustodianApplicationMysqlTest`, `DataCustodianApplicationPostgresTest`).
- `BaseTestContainersTest`: becomes the shared parent's base or is replaced by the two parents.
- openespi-common `pom.xml` surefire: exclude the `performance` group by default.
- `.github/workflows/ci.yml`: the performance job.
- CLAUDE.md: the `performance` tag and how to run it.

## Left to the builder

- Whether the two `@SpringBootTest` application tests share the parents' container through the same static holder (they need a different Spring context, but must not start a second container).
- How the CI performance job is named and wired (a matrix entry with its own name and JaCoCo artifact, or a separate job).
- Any test that turns out to leave committed data behind once the container is shared: fix it to clean up or use unique data, and say so in the PR.
