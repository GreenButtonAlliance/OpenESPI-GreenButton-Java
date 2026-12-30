# #415 Grant Term and Access-Token Expiry Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every customer grant carries the term the customer chose (`authorizedPeriod`) and its latest access-token expiry (`expires_at`), kept current by the AS on every refresh, so the Authorization export validates and `Batch/Bulk` releases exactly the live grants.

**Architecture:** The DC consent screen adds a term choice (pre-selecting the Third Party's `PreferredAuthEndDate`, warning below `MinAuthEndDate`); the term rides the signed handoff to the AS, which alone converts it to a fixed UTC end, caps every token at it, and sends `authorized_period` + `expires_at` on the existing back-channel call and on a new per-refresh call. The DC stores both and applies one "live grant" rule.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Spring Security 7.2 / Spring Authorization Server, Jackson 3, JPA (no Flyway change: `authorized_period_start` / `_duration` exist in `V1__Create_Base_Tables.sql`), JUnit 6, AssertJ, MockMvc.

**Spec:** `docs/superpowers/specs/2026-12-29-415-grant-term-and-token-expiry-design.md` (approved 2026-12-29). Read it with this plan.

## Global Constraints

- Branch `feature/415-grant-term-and-token-expiry`; every commit subject ends with `(#415)`; Edit tool only (no sed/awk on repo files); commit trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- The AS does not depend on openespi-common; openespi-handoff carries no ESPI domain type.
- Terms offered: `P1M`, `P3M`, `P1Y`, `P2Y`; default `P1Y`; "no end" only when `espi.authorization.no-end-term-enabled=true` (default false).
- **"No end" ≠ "no term".** No end = `authorizedPeriod` duration `0` (espi.xsd: infinite). No term = `authorizedPeriod` null → fails closed everywhere. Never conflate `0` and `null`.
- Only the AS converts a term to an end, in UTC; the DC never converts a term.
- `PreferredAuthEndDate` / `MinAuthEndDate` are scope ValueTerms, `timeType` = Int64UTC epoch **seconds** (REQ.21.6.1.2.1, REQ.21.4.2.1.3.3).
- `expiresIn` on `AuthorizationEntity` stays epoch **milliseconds**; ESPI `expires_at` export stays epoch seconds (#412). Back-channel `expires_at` is an ISO-8601 instant (as `ClientAuthorizationBackchannelRequest`).
- Back-channel failures are fixed bodies with no hint which check failed; no customer data, term or expiry in any log line above DEBUG.
- Assertions: one AssertJ chain per object (CLAUDE.md).
- Docker-backed tests run in WSL (`docker-tests-run-in-wsl` memory); the unit and H2 tests below run on Windows.

## Review Focus

1. **Two refreshes race** (or a delayed replay arrives after a newer refresh): the stored `expiresIn` must never move backwards. Test in Task 2 and Task 9.
2. **A grant revoked in the DC portal**: the next refresh must fail with `invalid_grant` (DC answers 404), not `server_error`, and issue no token. Test in Task 7.
3. **The customer's approved scope drops the Third Party's date terms** when the DC rebuilds it from the checkboxes: the terms must survive unchanged, or the AS's narrowing check refuses the consent. Test in Task 4.
4. **A malformed or overflowing date term** (`PreferredAuthEndDate=abc`, `=-1`, `=99999999999999999999`): the scope is refused like any malformed term, never silently ignored. Test in Task 1.
5. **A term that ends before the first access token would**: the first token's `exp` is cut to the term's end and still issued; a refresh after it is `invalid_grant`. Test in Task 6 and Task 7.

---

### Task 1: `EspiScope` parses `PreferredAuthEndDate` and `MinAuthEndDate`

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/scope/EspiScope.java`
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/scope/EspiScopeTest.java`

**Interfaces:**
- Produces: `Optional<Instant> EspiScope.preferredAuthEndDate()`, `Optional<Instant> EspiScope.minAuthEndDate()`; constants `EspiScope.PREFERRED_AUTH_END_DATE = "PreferredAuthEndDate"`, `EspiScope.MIN_AUTH_END_DATE = "MinAuthEndDate"`. The record's components do not change (values stay in `additionalParameters` under their canonical key).

- [ ] **Step 1: Write the failing tests** in a new `@Nested class AuthEndDates`:

```java
@Test void parses_both_dates_as_epoch_seconds() {
    EspiScope scope = EspiScope.parse("FB=1_3_4_5;PreferredAuthEndDate=1830297600;minauthenddate=1798761600");
    assertThat(scope).returns(Optional.of(Instant.ofEpochSecond(1830297600L)), EspiScope::preferredAuthEndDate)
            .returns(Optional.of(Instant.ofEpochSecond(1798761600L)), EspiScope::minAuthEndDate);
}
@Test void absent_dates_are_empty() { /* "FB=1_3_4_5" → both Optional.empty() */ }
@ParameterizedTest @ValueSource(strings = {"abc", "-1", "99999999999999999999", ""})
void malformed_date_refuses_the_scope(String value) {
    assertThatIllegalArgumentException().isThrownBy(() -> EspiScope.parse("FB=1_3_4_5;PreferredAuthEndDate=" + value));
}
```

- [ ] **Step 2: Run** `mvn test -pl openespi-common -Dtest='EspiScopeTest$AuthEndDates'` — Expected: FAIL (methods missing).
- [ ] **Step 3: Implement.** In `parse`, case-insensitive keys `preferredauthenddate` / `minauthenddate` are validated as a non-negative `long` (`Long.parseLong`, refuse < 0, message names the key, never the whole scope) and stored in `additionalParameters` under the canonical key; the two accessors read them back. Update the class javadoc.
- [ ] **Step 4: Run** the whole `EspiScopeTest` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(common): EspiScope parses PreferredAuthEndDate and MinAuthEndDate (#415)`.

---

### Task 2: The live-grant rule on `AuthorizationEntity`

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/domain/usage/AuthorizationEntity.java`
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/domain/usage/AuthorizationEntityLiveGrantTest.java` (create)

**Interfaces:**
- Produces:
  - `boolean insideTerm(Instant now)`: `authorizedPeriod != null && start != null && duration != null && now >= start && (duration == 0 || now < start + duration)` (seconds). Null period → false.
  - `boolean isLive(Instant now)`: `STATUS_ACTIVE.equals(status) && insideTerm(now) && expiresIn != null && now.toEpochMilli() < expiresIn`.
  - `boolean extendExpiry(Instant expiresAt)`: sets `expiresIn` to `expiresAt.toEpochMilli()` only if it is later than the stored value (or none); returns whether it changed.
  - Existing `isActive()` / `isExpired()` unchanged (client access token Authorizations still use them).

- [ ] **Step 1: Write the failing tests:** inside term + token live → `isLive` true; term ended → false; before start → false; duration `0` (no end) 10 years later with live token → true; `authorizedPeriod` null → `insideTerm` false and `isLive` false; `expiresIn` null → false; token expired → false; REVOKED → false; `extendExpiry` later → true and stored; earlier → false and unchanged (Review Focus 1); first value on null → true.
- [ ] **Step 2: Run** `mvn test -pl openespi-common -Dtest=AuthorizationEntityLiveGrantTest` — Expected: FAIL.
- [ ] **Step 3: Implement** the three methods with javadoc citing espi.xsd's "duration 0 = infinite" and the no-term rule.
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(common): live-grant rule: inside the term and a live access token (#415)`.

---

### Task 3: The handoff carries the term

**Files:**
- Create: `openespi-handoff/src/main/java/org/greenbuttonalliance/espi/handoff/HandoffTerm.java`
- Modify: `openespi-handoff/src/main/java/org/greenbuttonalliance/espi/handoff/SignedHandoff.java` (`CURRENT_VERSION = 2`; `Return` adds `@JsonProperty("term") String term` last; `Return.of(...)` gains `String term`)
- Modify: `openespi-handoff/src/main/java/org/greenbuttonalliance/espi/handoff/SignedHandoffCodec.java` (`decodeReturn` validates the term)
- Modify: `openespi-handoff/README.md` (contract: `v` 2, `term` grammar)
- Test: `openespi-handoff/src/test/java/org/greenbuttonalliance/espi/handoff/SignedHandoffCodecTest.java`, `HandoffTermTest.java` (create)

**Interfaces:**
- Produces: `public sealed interface HandoffTerm` with records `Lasting(Period period)`, `Until(Instant end)`, `NoEnd()`; `static HandoffTerm parse(String wire)` (throws `InvalidHandoffException`); `String wire()`. Wire grammar: ISO-8601 period (`P1M`, `P3M`, `P1Y`, `P2Y`, any positive `Period`) | `until:<epoch seconds>` | `no-end`.
- Codec rule: on `consent=allow` the term is required and must parse (a `Lasting` must be positive; an `Until` must not be before the payload's `issuedAt`); on `deny` it must be absent. Every refusal is an `InvalidHandoffException` with a fixed message.
- Every existing caller of `Return.of` (DC `AuthorizeScreenController`, tests) passes a term; deny passes `null`.

- [ ] **Step 1: Write the failing tests:** `HandoffTerm` round-trips the three forms; refuses `P0D`, `P-1M`, `until:abc`, `until:-5`, `forever`. Codec: allow + `P1Y` decodes; allow without term → `InvalidHandoffException`; deny with a term → refused; allow with `until:` before `iat` → refused; a v1 token → refused (version).
- [ ] **Step 2: Run** `mvn test -pl openespi-handoff` — Expected: FAIL.
- [ ] **Step 3: Implement** as above.
- [ ] **Step 4: Run** `mvn install -pl openespi-handoff` — Expected: PASS and installed (the DC and AS build against it).
- [ ] **Step 5: Commit** `feat(handoff): the return handoff carries the customer's term, contract v2 (#415)`.

---

### Task 4: The DC consent screen asks for the term

**Files:**
- Create: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/authorize/AuthorizationTermProperties.java` (`@ConfigurationProperties("espi.authorization")`: `List<Period> terms` default `[P1M, P3M, P1Y, P2Y]`, `Period defaultTerm` default `P1Y`, `boolean noEndTermEnabled` default false)
- Modify: `AuthorizeScreenService.java`, `AuthorizeScreenViewModel.java`, `AuthorizeScreenController.java` (same package), `src/main/resources/templates/authorize-screen.html`, the DC message bundle holding the screen's strings
- Test: `AuthorizeScreenServiceTest.java`, `AuthorizeScreenControllerTest.java`

**Interfaces:**
- Consumes: `EspiScope.preferredAuthEndDate()` / `minAuthEndDate()` (Task 1); `HandoffTerm` (Task 3).
- Produces: `record TermOption(String value, String label, boolean selected, String warning)` nested in `AuthorizeScreenViewModel` (new component `List<TermOption> termOptions`); `List<TermOption> AuthorizeScreenService.termOptions(EspiScope scope, Instant now, Locale locale, String tpName)`; `Optional<HandoffTerm> AuthorizeScreenService.offeredTerm(String value, EspiScope scope, Instant now)` (empty when the value is not one the screen offers). Controller `submit` takes `@RequestParam(value = "term", required = false) String term`.
- Rules (spec "Terms"): options = configured periods (+ `no-end` when enabled) + `until:{preferred}` when the scope has a preferred date in the future; pre-selected = the preferred option, else the default; a past preferred or minimum date, or minimum after preferred, is ignored; each option ending before a usable minimum carries the warning text `"{tpName} says its service needs access until at least {date}."` (date formatted for `locale`, UTC). An option's end for that comparison is `now + period`; `no-end` never warns.
- On allow, an absent or not-offered term → the existing 400 error page (no handoff issued).

- [ ] **Step 1: Write the failing tests:** service: default selected when no dates; preferred selected and listed; `P1M` warned when min is 2 months out, `P1Y` not; past preferred ignored; min after preferred ignored; `no-end` listed only when enabled; `offeredTerm("P5Y", …)` empty. Controller: submit without term on allow → 400; with `P1Y` → redirect whose decoded `Return.term()` is `P1Y`; **approved scope keeps `PreferredAuthEndDate` / `MinAuthEndDate` exactly** (Review Focus 3: `computeApprovedScope` must carry non-FB terms through; fix it there if it does not).
- [ ] **Step 2: Run** `mvn test -pl openespi-datacustodian -Dtest='AuthorizeScreenServiceTest,AuthorizeScreenControllerTest'` — Expected: FAIL.
- [ ] **Step 3: Implement**; template renders one required radio group "How long may {tpName} access your data?" with each warning beneath its option.
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(datacustodian): consent screen asks for the grant's term (#415)`.

---

### Task 5: The AS accepts the date terms and keeps the term

**Files:**
- Modify: `openespi-authserver/src/main/java/org/greenbuttonalliance/espi/authserver/grant/EspiGrantScopePolicy.java` (`otherParameters` ignores keys `preferredauthenddate`, `minauthenddate`)
- Create: `openespi-authserver/src/main/java/org/greenbuttonalliance/espi/authserver/grant/GrantTerm.java`
- Modify: `grant/GrantContext.java` (component `String term` after `selectedUsagePointIds`), `grant/GrantContextEnrichingAuthorizationService.java`, `web/delegate/AuthorizeContinueController.java`
- Test: `EspiGrantScopePolicyTest.java`, `GrantTermTest.java` (create), `GrantContextEnrichingAuthorizationServiceTest.java`, `AuthorizeContinueControllerTest.java`, test helper `GrantContexts.java`

**Interfaces:**
- Consumes: `HandoffTerm` (Task 3).
- Produces: `record GrantTerm(Instant start, long durationSeconds)` with `static GrantTerm of(HandoffTerm term, Instant consentTime)` (`Lasting`: `consentTime.atZone(UTC).plus(period)` − start, in whole seconds; `Until`: end − start; `NoEnd`: 0), `Optional<Instant> end()` (empty when 0), `Instant cap(Instant expiry)` (earlier of expiry and end). Attributes `ATTR_TERM_START = "espi.term_start"` and `ATTR_TERM_DURATION = "espi.term_duration"` (epoch seconds, seconds as `Long`), plus `static Optional<GrantTerm> GrantTerm.from(OAuth2Authorization)` (empty when either attribute is missing — "no term").
- `AuthorizeContinueController` refuses an allow payload without a term (fixed 400, like its other refusals) and puts `payload.term()` into `GrantContext`; the consent time is `payload.issuedAt()`.

- [ ] **Step 1: Write the failing tests:** narrowing accepts `registered + ";PreferredAuthEndDate=1830297600;MinAuthEndDate=1798761600"`, still refuses any other added/changed term; `GrantTerm.of(Lasting(P1M), 2027-01-31T10:00Z)` ends 2027-02-28T10:00Z; `NoEnd` → `end()` empty, `cap(x) == x`; `Until` before consent impossible (Task 3 refused it); enrichment stamps both attributes; `GrantTerm.from` on an authorization without them → empty.
- [ ] **Step 2: Run** `mvn test -pl openespi-authserver -Dtest='EspiGrantScopePolicyTest,GrantTermTest,GrantContextEnrichingAuthorizationServiceTest,AuthorizeContinueControllerTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(authserver): keep the customer's term on the grant; date terms may be added to a scope (#415)`.

---

### Task 6: Code exchange sends the term and the expiry; tokens never outlive the term

**Files:**
- Modify: `openespi-authserver/src/main/java/org/greenbuttonalliance/espi/authserver/backchannel/BackchannelRequest.java` (adds `@JsonProperty("authorized_period") AuthorizedPeriod authorizedPeriod`, `@JsonProperty("expires_at") Instant expiresAt`; nested `record AuthorizedPeriod(@JsonProperty("start") long start, @JsonProperty("duration") long duration)`)
- Modify: `service/GrantBackchannelTokenCustomizer.java` (authorization_code branch)
- Create: `openespi-authserver/src/main/java/org/greenbuttonalliance/espi/authserver/config/TermCappedRefreshTokenGenerator.java`; Modify `config/AuthorizationServerConfig.java` (an `OAuth2TokenGenerator<?>` bean: `DelegatingOAuth2TokenGenerator(accessTokenGenerator with the existing customizer, new TermCappedRefreshTokenGenerator(new OAuth2RefreshTokenGenerator()))`, keeping today's behaviour for every other token)
- Modify: `contracts/backchannel-subscription-request.json`
- Test: `GrantBackchannelTokenCustomizerTest.java`, `TermCappedRefreshTokenGeneratorTest.java` (create), `DataCustodianBackchannelClientTest.java`

**Interfaces:**
- Consumes: `GrantTerm.from(OAuth2Authorization)`, `GrantTerm.cap(Instant)` (Task 5).
- Produces: the wire fields the DC reads in Task 8. Before calling the DC, the customizer sets `claims.expiresAt(term.cap(exp))`; a code exchange on an authorization with no term → `server_error`, no back-channel call.

- [ ] **Step 1: Write the failing tests:** the request carries `authorized_period {start, duration}` and the capped `expires_at`; a term ending in 10 minutes → `exp` = term end and the token is still issued (Review Focus 5); no-end → `exp` unchanged; missing term → `OAuth2AuthenticationException` `server_error` and no DC call; refresh token generator cuts `expiresAt` to the term end and leaves no-end / non-customer tokens untouched; `DataCustodianBackchannelClientTest` reads the updated contract JSON.
- [ ] **Step 2: Run** `mvn test -pl openespi-authserver -Dtest='GrantBackchannelTokenCustomizerTest,TermCappedRefreshTokenGeneratorTest,DataCustodianBackchannelClientTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run**, then the AS's full non-Docker suite `mvn test -pl openespi-authserver -DexcludedGroups=testcontainers-it` — Expected: PASS.
- [ ] **Step 5: Commit** `feat(authserver): back-channel carries authorized_period and expires_at; tokens capped at the term (#415)`.

---

### Task 7: Every refresh tells the DC

**Files:**
- Create: `openespi-authserver/src/main/java/org/greenbuttonalliance/espi/authserver/backchannel/TokenRefreshedBackchannelRequest.java` (`@JsonProperty("correlation_id") String correlationId`, `@JsonProperty("expires_at") Instant expiresAt`)
- Modify: `backchannel/DataCustodianBackchannelClient.java` (`void tokenRefreshed(TokenRefreshedBackchannelRequest)` → `POST /internal/backchannel/v1/authorizations/token-refreshed`, expects 204; a 404 raises `DataCustodianBackchannelException` with `isGrantEnded()` true)
- Modify: `service/GrantBackchannelTokenCustomizer.java` (refresh branch)
- Create: `contracts/backchannel-token-refreshed-request.json`
- Test: `GrantBackchannelTokenCustomizerTest.java`, `DataCustodianBackchannelClientTest.java`

**Interfaces:**
- Consumes: Task 5 `GrantTerm`; Task 6 cap.
- Produces: the call Task 9 serves. Refresh order: no term → `invalid_grant`; now ≥ term end → `invalid_grant`; else cap `exp`, call `tokenRefreshed(correlationId, cappedExp)`; DC 404 → `invalid_grant` (Review Focus 2); any other failure → `server_error`; success → copy the URI claims as today (#202, never re-provision).

- [ ] **Step 1: Write the failing tests:** each order step above, asserting the OAuth2 error code and that no token is produced on failure; the request body matches the new contract JSON.
- [ ] **Step 2: Run** `mvn test -pl openespi-authserver -Dtest='GrantBackchannelTokenCustomizerTest,DataCustodianBackchannelClientTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(authserver): each refresh records the new access-token expiry at the DC (#415)`.

---

### Task 8: The DC stores the term and expiry at provisioning

**Files:**
- Modify: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/internal/backchannel/dto/SubscriptionProvisionRequest.java` (`@NotNull @Valid AuthorizedPeriod authorizedPeriod`, `@NotNull Instant expiresAt`; nested `record AuthorizedPeriod(@NotNull @PositiveOrZero Long start, @NotNull @PositiveOrZero Long duration)`)
- Modify: `SubscriptionProvisioningController.java` (maps them into the command)
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/SubscriptionProvisioningService.java` (`SubscriptionProvisionCommand` adds `DateTimeInterval authorizedPeriod, Instant expiresAt`) and `service/impl/SubscriptionProvisioningServiceImpl.java`
- Test: `openespi-datacustodian/.../web/internal/backchannel/SubscriptionProvisioningControllerTest.java`, `BackchannelWireContractTest.java`, `openespi-common/.../service/impl/SubscriptionProvisioningServiceImplTest.java`; update every other `new SubscriptionProvisionCommand(` caller (e.g. DC `BatchBulkIntegrationTest`)

**Interfaces:**
- Consumes: `AuthorizationEntity.extendExpiry` (Task 2).
- Produces: new grants with `authorizedPeriod` and `expiresIn`. Replay (same correlation id): `authorizedPeriod` must equal the stored one, else the existing fixed refusal ("correlation_id is already bound to another grant"); `expires_at` applied with `extendExpiry`.

- [ ] **Step 1: Write the failing tests:** missing / negative `authorized_period` or missing `expires_at` → 400 fixed body; stored values round-trip (`expiresIn` = millis); replay with a later expiry moves it, an earlier one does not; replay with another period → refused; `BackchannelWireContractTest` reads the updated `contracts/backchannel-subscription-request.json`.
- [ ] **Step 2: Run** `mvn test -pl openespi-common -Dtest=SubscriptionProvisioningServiceImplTest` and `mvn test -pl openespi-datacustodian -Dtest='SubscriptionProvisioningControllerTest,BackchannelWireContractTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat: back-channel provisioning stores the grant's term and access-token expiry (#415)`.

---

### Task 9: The DC's token-refreshed endpoint

**Files:**
- Create: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/internal/backchannel/TokenRefreshedController.java`, `dto/TokenRefreshedRequest.java`
- Modify: `SubscriptionProvisioningService.java` / `SubscriptionProvisioningServiceImpl.java` (`boolean recordTokenRefresh(String correlationId, Instant expiresAt, Instant now)`)
- Modify: `config/BackchannelSecurityConfiguration.java` only if its matcher does not already cover `/internal/backchannel/v1/**`
- Test: `TokenRefreshedControllerTest.java` (create), `SubscriptionProvisioningServiceImplTest.java`, `BackchannelWireContractTest.java`

**Interfaces:**
- Consumes: Task 2 (`isLive` pieces: status ACTIVE and `insideTerm`), `extendExpiry`.
- Produces: `POST /internal/backchannel/v1/authorizations/token-refreshed` → 204 on success; 404 with one fixed body for unknown correlation id, a client (no RetailCustomer) Authorization, not ACTIVE, or outside its term (no hint which); 400 fixed body for a malformed request. A later expiry wins (Review Focus 1).

- [ ] **Step 1: Write the failing tests** for each outcome above (all 404 bodies identical); without back-channel credentials → 401; the service returns false and changes nothing for each refusal.
- [ ] **Step 2: Run** `mvn test -pl openespi-datacustodian -Dtest='TokenRefreshedControllerTest,BackchannelWireContractTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** — Expected: PASS.
- [ ] **Step 5: Commit** `feat(datacustodian): back-channel records each refresh's access-token expiry (#415)`.

---

### Task 10: The DC reads with the live-grant rule; the export validates

**Files:**
- Modify: `openespi-datacustodian/.../web/api/BulkAccess.java` (members: `grant.isLive(now)` replaces the `expiresIn == null || !isActive()` check; javadoc)
- Modify: `openespi-datacustodian/.../web/api/SubscriptionAccess.java` (`reader(Authentication)`: a customer token whose subscription's Authorization is not `insideTerm(now)` → `AccessDeniedException`)
- Modify: `web/customer/CustomerAuthorizationController.java`, `web/custodian/OAuthTokenController.java` (status label EXPIRED when a customer grant is ACTIVE but not `isLive`)
- Modify: `.claude/rules/datacustodian-api.md` (live-grant rule, refresh endpoint, back-channel fields), `.claude/rules/thirdparty.md` only if it documents the token response
- Test: `BatchBulkIntegrationTest.java`, `BatchSubscriptionIntegrationTest.java`, `AuthorizationControllerTest.java`

**Interfaces:**
- Consumes: Tasks 2, 8, 9.

- [ ] **Step 1: Write the failing tests:** Bulk: provisioned grant (Task 8 command with a 1-year term and live expiry) is a member; expiry passed → not; `recordTokenRefresh` with a later expiry → member again; term ended → not; no-end term with live token → member; no `authorizedPeriod` → not. Batch/Subscription: a customer token whose grant's term ended → 403 even with an active introspection. Export: `GET Authorization/{id}` of a back-channel-provisioned customer grant validates against espi.xsd (#415's done-when) and carries `authorizedPeriod` and `expires_at` in seconds. Replace the now-obsolete `NoStoredExpiry` test's premise (a provisioned grant now has an expiry) with the "no `authorizedPeriod`" case.
- [ ] **Step 2: Run** `mvn test -pl openespi-datacustodian -Dtest='BatchBulkIntegrationTest,BatchSubscriptionIntegrationTest,AuthorizationControllerTest'` — Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** the full DC suite `mvn test -pl openespi-datacustodian -am`, then the Docker-backed suites in WSL (common, authserver `-Dgroups=testcontainers-it`) — Expected: PASS.
- [ ] **Step 5: Commit** `feat(datacustodian): Bulk and customer reads apply the live-grant rule; customer Authorization validates (#415)`.

---

## After the tasks

Push, open the PR "feat: customer grant term and access-token expiry (#415)" (Closes #415; notes: handoff contract v2, existing dev grants end on their next refresh), then `/code-review high` per CLAUDE.md.
