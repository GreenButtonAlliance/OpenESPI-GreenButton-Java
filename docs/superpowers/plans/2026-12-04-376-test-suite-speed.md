# #376 Test suite speed (openespi-common) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Cut a full openespi-common run from ~48 to ~20 minutes: one MySQL and one PostgreSQL container per run with one cached Spring context per database, and `PerformanceConstraintTest` out of the default run but still in CI.

**Architecture:** A `SharedContainers` holder starts each database once per JVM (no JUnit `@Container` lifecycle; Ryuk removes them at exit). Two abstract parents, `AbstractMySqlIntegrationTest` and `AbstractPostgreSqlIntegrationTest`, carry the only `@ActiveProfiles` and `@DynamicPropertySource` for their database, so every subclass has an identical Spring context key and shares one cached context. The two `@SpringBootTest` application tests take their container from the same holder. A guard test keeps it that way.

**Tech Stack:** Java 25, JUnit 5, Spring Boot 4 test, Testcontainers (`MySQLContainer`, `PostgreSQLContainer`), Maven Surefire groups, GitHub Actions.

**Spec:** `docs/superpowers/specs/2026-12-04-376-test-suite-speed-design.md`

## Global Constraints

- openespi-common only; no change to the DC, TP or AS modules.
- MySQL image `mysql:9.5.0`, PostgreSQL image `postgres:18`, both in openespi-common.
- Tag name exactly `performance`. The default surefire run excludes it; `mvn test -pl openespi-common -Dgroups=performance` runs it alone.
- CI runs the performance tests on every PR, in a job that `ci-ok` counts.
- No test is deleted or skipped; the default run's test count drops by exactly the number of `PerformanceConstraintTest` tests.
- Docker-backed tests run in WSL (Windows and WSL Maven never at the same time).
- AssertJ chained assertions; Edit tool for source changes; commit trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`; commit subjects carry `(#376)`.

## Review Focus

1. **Data left behind across classes.** Once the database outlives a class, a test that commits rows (the application tests insert into `retail_customers` with random party ids) is visible to later classes. Expected: no integration test asserts an absolute row count; the existing ones are relative (`initialCount - 2`). Task 1 Step 6 runs every container class in one JVM to prove it.
2. **A subclass that adds its own configuration** (`@ActiveProfiles`, `@DynamicPropertySource`, `@MockitoBean`, `@Import`) silently gets its own Spring context again. The guard test (Task 1) fails on a `@DynamicPropertySource` or `@ActiveProfiles` outside the two parents.
3. **`-Dgroups=performance` running nothing**, because the default exclusion also excludes the requested group. Task 2 Step 6 checks the test count of that run.
4. **The CI performance job colliding with the openespi-common job** (same job name, same `jacoco-openespi-common` artifact name, which `upload-artifact@v7` refuses). Task 2 gives it its own name and skips the coverage upload.
5. **Flyway on a shared database.** The repository contexts and the application context migrate the same schema; the second must find it up to date, not fail validation. Task 1 Step 6 counts Flyway migrations applied per database.

---

### Task 1: One container and one Spring context per database

**Files:**
- Create: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/test/SharedContainers.java`
- Create: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/test/AbstractMySqlIntegrationTest.java`
- Create: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/test/AbstractPostgreSqlIntegrationTest.java`
- Create: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/test/ContainerLifecycleGuardTest.java`
- Modify: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/test/BaseTestContainersTest.java` (remove `@Testcontainers` and the two container fields; keep the `@DataJpaTest` setup and helpers)
- Modify: the 18 `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/repositories/integration/*{MySQL,PostgreSQL}IntegrationTest.java`
- Modify: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/migration/DataCustodianApplicationMysqlTest.java`, `DataCustodianApplicationPostgresTest.java`

**Interfaces:**
- Produces:
  - `final class SharedContainers` with `static MySQLContainer<?> mysql()` and `static PostgreSQLContainer<?> postgres()`: each returns one container per JVM, started on first call (initialization-on-demand holder, so a run with only PostgreSQL tests never starts MySQL). Database `openespi_test`, user `test`, password `test`; images per Global Constraints; no `withReuse`.
  - `abstract class AbstractMySqlIntegrationTest extends BaseTestContainersTest`, annotated `@ActiveProfiles({"test", "test-mysql"})`, with `@DynamicPropertySource static void mysqlProperties(DynamicPropertyRegistry)` setting `spring.datasource.url`, `username`, `password` and `driver-class-name` `com.mysql.cj.jdbc.Driver` from `SharedContainers.mysql()`.
  - `abstract class AbstractPostgreSqlIntegrationTest extends BaseTestContainersTest`, `@ActiveProfiles({"test", "test-postgresql"})`, `postgresProperties` likewise with `org.postgresql.Driver`.

- [ ] **Step 1: Write the failing guard test `ContainerLifecycleGuardTest`**

Scan `org.greenbuttonalliance.espi.common` test classes (Spring's `ClassPathScanningCandidateComponentProvider(false)` with an accept-all `TypeFilter` and `isCandidateComponent` overridden to accept abstract and nested classes; load each with `Class.forName`). Tests:

```java
@Test
void noTestClassManagesItsOwnContainer() {
    assertThat(testClasses())
        .filteredOn(c -> c.isAnnotationPresent(Testcontainers.class)
                || Arrays.stream(c.getDeclaredFields()).anyMatch(f -> f.isAnnotationPresent(Container.class)))
        .isEmpty();
}

@Test
void everyDatabaseIntegrationTestExtendsItsSharedParent() {
    assertThat(testClasses())
        .filteredOn(c -> c.getSimpleName().endsWith("MySQLIntegrationTest"))
        .isNotEmpty()
        .allMatch(AbstractMySqlIntegrationTest.class::isAssignableFrom);
    assertThat(testClasses())
        .filteredOn(c -> c.getSimpleName().endsWith("PostgreSQLIntegrationTest"))
        .isNotEmpty()
        .allMatch(AbstractPostgreSqlIntegrationTest.class::isAssignableFrom);
}

@Test
void onlyTheSharedParentsConfigureTheirContext() {
    assertThat(testClasses())
        .filteredOn(AbstractMySqlIntegrationTest.class::isAssignableFrom
                .or(AbstractPostgreSqlIntegrationTest.class::isAssignableFrom))
        .filteredOn(c -> c != AbstractMySqlIntegrationTest.class && c != AbstractPostgreSqlIntegrationTest.class)
        .filteredOn(c -> c.isAnnotationPresent(ActiveProfiles.class)
                || Arrays.stream(c.getDeclaredMethods()).anyMatch(m -> m.isAnnotationPresent(DynamicPropertySource.class)))
        .isEmpty();
}
```

(Write the two parents as empty abstract classes first, so the test compiles and fails on the assertions.)

- [ ] **Step 2: Run it to see it fail**

Run (WSL): `mvn test -pl openespi-common -Dtest=ContainerLifecycleGuardTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL. `noTestClassManagesItsOwnContainer` lists the 18 integration classes and the 2 application tests; the other two list the 18 classes.

- [ ] **Step 3: Implement `SharedContainers` and the two parents (Interfaces above); strip `BaseTestContainersTest`'s container fields and `@Testcontainers`**

- [ ] **Step 4: Move the 20 classes onto the shared containers**

- The 18 integration classes: `extends AbstractMySqlIntegrationTest` / `AbstractPostgreSqlIntegrationTest`; delete their `@ActiveProfiles`, `@Container` field, `static { start(); }` block, `@DynamicPropertySource` method and the now-unused imports. Every reference to the deleted local `mysql`/`postgres` field becomes `SharedContainers.mysql()`/`postgres()`. `ComplexRelationshipPostgreSQLIntegrationTest`'s extra properties (`ddl-auto validate`, dialect, `show-sql`) are already in `application-test-postgresql.yml`, and its `spring.jpa.hibernate.dialect` value is a stray classpath string; drop them all.
- The two application tests: delete `@Testcontainers` and their `@Container` field; their `@DynamicPropertySource` reads `SharedContainers.mysql()`/`postgres()`; every use of `mysqlContainer`/`postgresContainer` in a test body goes to the holder. Their username/password assertions change to the holder's `test`/`test` (the database name stays `openespi_test`). They keep their own `@SpringBootTest` context: it differs from the `@DataJpaTest` one by design.

- [ ] **Step 5: Run the guard test to see it pass**

Run (WSL): `mvn test -pl openespi-common -Dtest=ContainerLifecycleGuardTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS, 3 tests.

- [ ] **Step 6: Run every container class in one JVM and check sharing**

Run (WSL): `mvn test -pl openespi-common '-Dtest=*MySQLIntegrationTest,*PostgreSQLIntegrationTest,DataCustodianApplication*Test' -Dsurefire.failIfNoSpecifiedTests=false > target-376-containers.log 2>&1`, then:
- `grep -c 'Creating container for image: mysql:9.5.0' target-376-containers.log` → `1`
- `grep -c 'Creating container for image: postgres:18' target-376-containers.log` → `1`
- `grep -cE 'Successfully applied [0-9]+ migrations' target-376-containers.log` → `2` (one per database; every later context finds the schema up to date)
- `grep -c 'Started .* in ' target-376-containers.log`, or Spring's context-cache stats at DEBUG if Boot logs nothing for `@DataJpaTest`: 4 contexts (MySQL and PostgreSQL `@DataJpaTest`, two application contexts), not 20.
- Tests run and failures: the same count as before the change, 0 failures, 0 errors.

Expected: all five hold. A class that fails only when run after another is the Review Focus 1 case: make that test clean up or use unique data, and record it for the PR.

- [ ] **Step 7: Commit**

```bash
git add openespi-common/src/test
git commit -m "test(common): one MySQL and one PostgreSQL container per run, one Spring context per database (#376)"
```

---

### Task 2: `PerformanceConstraintTest` out of the default run, into its own CI job

**Files:**
- Modify: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/repositories/performance/PerformanceConstraintTest.java:52-54`
- Modify: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/test/ContainerLifecycleGuardTest.java` (one more test; or a sibling `PerformanceTagGuardTest` in the same package)
- Modify: `openespi-common/pom.xml` (property and profile)
- Modify: `.github/workflows/ci.yml` (matrix entry, job name, coverage steps)

**Interfaces:**
- Consumes: nothing from Task 1.
- Produces: the `performance` tag; `mvn test -pl openespi-common -Dgroups=performance`; CI job `test (openespi-common performance)`.

- [ ] **Step 1: Write the failing test**

```java
@Test
void thePerformanceTestIsTaggedAndKeepsItsContext() {
    assertThat(PerformanceConstraintTest.class)
        .hasAnnotation(Tag.class)
        .doesNotHaveAnnotation(DirtiesContext.class);
    assertThat(PerformanceConstraintTest.class.getAnnotation(Tag.class).value()).isEqualTo("performance");
}
```

(`PerformanceConstraintTest` is package-private: put this test in `org.greenbuttonalliance.espi.common.repositories.performance` as `PerformanceTagGuardTest`.)

- [ ] **Step 2: Run it to see it fail**

Run (WSL): `mvn test -pl openespi-common -Dtest=PerformanceTagGuardTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: FAIL: no `@Tag` annotation.

- [ ] **Step 3: Tag the class `@Tag("performance")` and delete its `@DirtiesContext(classMode = AFTER_EACH_TEST_METHOD)` and the unused import**

It is a `@DataJpaTest` (through `BaseRepositoryTest`): each method already rolls back.

- [ ] **Step 4: Exclude the tag by default in `openespi-common/pom.xml`**

- `<properties>`: `<excludedGroups>performance</excludedGroups>` (Surefire reads its `excludedGroups` parameter from this property).
- A profile `performance-tests`, activated by `<property><name>groups</name></property>`, setting `<excludedGroups></excludedGroups>`, so `-Dgroups=performance` is not also excluded. Comment both with `#376`.

- [ ] **Step 5: Run the guard test to see it pass**

Run (WSL): `mvn test -pl openespi-common -Dtest=PerformanceTagGuardTest -Dsurefire.failIfNoSpecifiedTests=false`
Expected: PASS.

- [ ] **Step 6: Check both runs select the right tests**

Run (WSL): `mvn test -pl openespi-common -Dgroups=performance > target-376-perf.log 2>&1; grep 'Tests run:' target-376-perf.log | tail -1`
Expected: BUILD SUCCESS; the tests run equal `PerformanceConstraintTest`'s count (its `@Test` methods, nested included), and the log's only test class is `PerformanceConstraintTest` (and its nested classes). Record its wall time for the PR.

- [ ] **Step 7: Add the CI job**

In `.github/workflows/ci.yml`'s `test` matrix, add:

```yaml
          - module: openespi-common
            suite: performance
            test-args: -Dgroups=performance
```

- Job name: `test (${{ matrix.module }}${{ matrix.suite && format(' {0}', matrix.suite) || '' }})`, so the existing names do not change.
- "Stage JaCoCo report for SonarCloud" and "Upload JaCoCo report": `if: always() && !matrix.suite` (the module job uploads `jacoco-openespi-common`; a second upload of that name fails).
- "Upload surefire reports": name `surefire-reports-${{ matrix.module }}${{ matrix.suite && format('-{0}', matrix.suite) || '' }}`.
- `ci-ok` needs `test`, which now includes this entry: no change there.

Verify: `python -c "import yaml,sys; yaml.safe_load(open('.github/workflows/ci.yml'))"` → no error; the PR's checks list shows `test (openespi-common performance)`, passing.

- [ ] **Step 8: Commit**

```bash
git add openespi-common .github/workflows/ci.yml
git commit -m "test(common): PerformanceConstraintTest tagged performance, out of the default run, in its own CI job (#376)"
```

---

### Task 3: Docs, the measured run, and #376

**Files:**
- Modify: `CLAUDE.md` ("Run Tests" and "Testing Requirements")

**Interfaces:**
- Consumes: Tasks 1 and 2 (the `performance` tag and command; the shared containers).

- [ ] **Step 1: CLAUDE.md**

- "Run Tests": after the Testcontainers lines add `mvn test -pl openespi-common -Dgroups=performance` with one line: `PerformanceConstraintTest` is tagged `performance`, out of the default run, run by its own CI job (#376).
- "Testing Requirements": one bullet: openespi-common's MySQL/PostgreSQL tests extend `AbstractMySqlIntegrationTest` / `AbstractPostgreSqlIntegrationTest` and take containers from `SharedContainers` (one per run, one Spring context per database); never add `@Container`, `@Testcontainers`, `@ActiveProfiles` or `@DynamicPropertySource` to a subclass (`ContainerLifecycleGuardTest`).

- [ ] **Step 2: Measure the full run**

Run (WSL, nothing else running Maven): `time mvn clean install -pl openespi-common -am > target-376-full.log 2>&1`
Expected: BUILD SUCCESS, 0 failures; record wall time and tests run. The baseline is #376's measurement (same command, same machine, 2026-12-03: ~48 min, 994 tests); the expected tests run is 994 plus the guard tests minus `PerformanceConstraintTest`'s.

- [ ] **Step 3: Commit**

```bash
git add CLAUDE.md
git commit -m "docs: the performance tag and the shared test containers (#376)"
```

- [ ] **Step 4: Comment on #376** (after the owner approves the wording)

The before/after table (wall time, tests run, container starts, Spring contexts), the performance job's time, and why the DC, TP and AS are out of scope: the DC has no container tests, the TP's two each use a different database, the AS already shares one MySQL through `AbstractAuthserverIntegrationTest` (owner decision 2026-12-04).
