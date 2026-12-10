---
paths:
  - "openespi-common/src/test/**"
---

# openespi-common tests

- openespi-common's MySQL and PostgreSQL tests extend `AbstractMySqlIntegrationTest` / `AbstractPostgreSqlIntegrationTest` and take their containers from `SharedContainers`: one container per database per run, one cached Spring context per database (#376).
- No test class holds a container field of its own (annotated or not).
- Never add `@ActiveProfiles`, `@DynamicPropertySource`, `@TestPropertySource`, `@Import`, `@DirtiesContext`, `@ContextConfiguration`, `@SpringBootTest`, a test slice or `@AutoConfigure...` annotation, or a `@MockitoBean` (field or class) to a subclass or its `@Nested` classes; `ContainerLifecycleGuardTest` fails on it.
- The database outlives each test class, so a test that commits rows uses unique values.
- `PerformanceConstraintTest` is tagged `@Tag("performance")` and excluded from the default run (#376); run it with `mvn test -pl openespi-common -Dgroups=performance`.
