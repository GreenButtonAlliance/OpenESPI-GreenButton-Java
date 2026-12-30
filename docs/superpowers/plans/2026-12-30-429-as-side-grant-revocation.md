# #429 AS-side revocation reaches the DC Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A customer grant ends at the DC whenever the AS can no longer issue a token for it, delivered through a transactional outbox in the AS.

**Architecture:** The DC gains `POST /internal/backchannel/v1/authorizations/revoked` (one atomic status update). The AS writes a `dc_grant_revocation` row in the same transaction as every change that ends a customer grant, sends it after commit on a task executor, and retries it from a scheduled sender (claim with `FOR UPDATE SKIP LOCKED`). The token response handler refuses and revokes on any `token-issued` failure, and a customer grant requires a client registered for `refresh_token`.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Spring Authorization Server (Spring Security 7.2.1), `JdbcTemplate`, Flyway (AS vendor sets `h2`, `mysql`, `postgresql`), Jackson 3, JUnit 6, Mockito, Testcontainers (AS `@Tag("testcontainers-it")`).

**Spec:** `docs/superpowers/specs/2026-12-30-429-as-side-grant-revocation-design.md` (approved by the owner, 2026-12-30).

## Global Constraints

- Branch `feature/429-as-side-grant-revocation`; every commit subject ends with `(#429)`; trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Modify files with the Edit tool; AssertJ: one assertion chain per object (CLAUDE.md).
- The AS never depends on openespi-common; DC/common changes never reference AS types.
- Never log a correlation id above DEBUG; never store or log the DC's response body (`last_error` holds `HTTP <status>`, `transport` or `unexpected <status>` only).
- The DC's fixed bodies, byte-for-byte as today: 404 `{"error":"not_found","error_description":"The request cannot be processed"}`; the existing fixed 400.
- Reason codes (exact strings): `refresh_token_revoked`, `admin_token_revoked`, `client_tokens_revoked`, `client_deleted`, `exchange_refused`, `refresh_refused`.
- A customer grant = an `OAuth2Authorization` whose attributes `GrantContextEnrichingAuthorizationService.ATTR_GRANTED_SCOPE` and `ATTR_CORRELATION_ID` are both present and non-blank. Nothing else gets a row.
- Flyway: new script `V15_0_0__create_dc_grant_revocation.sql` in each of `openespi-authserver/src/main/resources/db/vendor/{h2,mysql,postgresql}`; timestamps `TIMESTAMP(6)` (H2, PostgreSQL) / `DATETIME(6)` (MySQL).
- Properties `espi.authserver.grant-revocation.*`, defaults: `enabled=true`, `interval=5s`, `initial-delay=10s`, `batch-size=20`, `backoff-initial=5s`, `backoff-max=5m`, `give-up-after=1d`.
- Windows runs the non-Docker AS suite (`-DexcludedGroups=testcontainers-it`); WSL runs `testcontainers-it` and the common/DC Docker tests (scratchpad scripts). Never both on one module at once. Exclude `*AboutControllerTest` (#277).

## Review Focus

1. **A normal refresh must never write a row.** `reuseRefreshTokens(true)` keeps the refresh token; a rotating client replaces it. Only a transition of the same refresh token from valid to invalidated counts. Test in Task 5.
2. **An authorization-code replay** makes Spring AS invalidate the tokens issued from the code, refresh token included: that ends the grant (row `refresh_token_revoked`). Test in Task 5.
3. **Revoking the same refresh token twice, or two AS events for one grant,** writes one row (primary key) and never fails the user's request. Test in Task 3 and Task 5.
4. **The DC is down when the row is written:** the user's request still succeeds, the after-commit send fails quietly, the scheduler delivers later. Test in Task 4.
5. **One row whose send throws** (any `RuntimeException`, not only the back-channel exception) does not stop the rest of the batch or the schedule. Test in Task 4.

---

### Task 1: DC `revoked` endpoint (common + DC)

**Files:**
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/repositories/usage/AuthorizationRepository.java`
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/SubscriptionProvisioningService.java`, `.../service/impl/SubscriptionProvisioningServiceImpl.java`
- Create: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/internal/backchannel/dto/GrantRevokedRequest.java`
- Modify: `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/internal/backchannel/TokenRefreshedController.java`
- Create: `contracts/backchannel-revoked-request.json` = `{"correlation_id": "corr-7f3a1c20"}`
- Test: `AuthorizationRepositoryTest`, `SubscriptionProvisioningServiceImplTest`, `TokenRefreshedControllerTest`, `BackchannelWireContractTest`, `BatchBulkIntegrationTest`

**Interfaces:**
- Produces: `int AuthorizationRepository.revokeCustomerGrant(String correlationId)`; `boolean SubscriptionProvisioningService.revokeCustomerGrant(String correlationId)`; DC `POST /internal/backchannel/v1/authorizations/revoked` → 204 / fixed 404 / fixed 400 / 401.

- [ ] **Step 1: Write the failing tests**
  - Repository (`ExtendCustomerGrantExpiryTest` style, both Testcontainers vendors via the existing bases): `revokeCustomerGrant` returns 1 and sets `REVOKED` from `ACTIVE` and from `PENDING`; returns 0 for an already `REVOKED` grant, an unknown id, and a client Authorization (no RetailCustomer); `expiresIn` and `authorizedPeriod` unchanged after the update.
  - Service: `revokeCustomerGrant(null)` / blank → `false`; update 1 → `true`; update 0 and the grant is a customer grant with status `REVOKED` or `EXPIRED` → `true`; update 0 otherwise (unknown, client Authorization) → `false`.
  - Controller: 204 on `true`; fixed 404 body on `false`; 401 without Basic credentials; fixed 400 for `{}`, a blank id and a 65-character id.
  - Wire contract: `consumesGrantRevokedRequest` binds `contracts/backchannel-revoked-request.json`.
  - Bulk: `revoked_grant_leaves_the_bulk` — an ACTIVE member revoked through the service is no longer in the Bulk, and its customer token reads 403.
- [ ] **Step 2: Run them; expect compile failures / FAIL** — `mvn test -pl openespi-common -am -Dtest='SubscriptionProvisioningServiceImplTest'` (Windows) and the repository test in WSL.
- [ ] **Step 3: Implement.** Repository: `@Modifying(flushAutomatically = true, clearAutomatically = true) @Query("UPDATE AuthorizationEntity a SET a.status = 'REVOKED' WHERE a.correlationId = :correlationId AND a.status IN ('ACTIVE','PENDING') AND a.retailCustomer IS NOT NULL")`. Service per the tests, `@Transactional`, INFO log with the authorization id only. Record `GrantRevokedRequest(@JsonProperty("correlation_id") @NotBlank @Size(max = 64) String correlationId)` with a `toString()` that hides the id, like `TokenIssuedRequest`. Controller `@PostMapping("/revoked")` reusing `notFound()`; update its class Javadoc.
- [ ] **Step 4: Run the tests; expect PASS** — common in WSL (repository) and Windows (service); `mvn test -pl openespi-datacustodian -Dtest='TokenRefreshedControllerTest,BackchannelWireContractTest,BatchBulkIntegrationTest'`.
- [ ] **Step 5: Commit** `feat: DC back-channel revoked ends a customer grant (#429)`.

### Task 2: AS back-channel client: `revoked` and the DC's own 404

**Files:**
- Create: `openespi-authserver/src/main/java/org/greenbuttonalliance/espi/authserver/backchannel/GrantRevokedBackchannelRequest.java`
- Modify: `.../backchannel/DataCustodianBackchannelClient.java`, `.../backchannel/DataCustodianBackchannelException.java`
- Test: `DataCustodianBackchannelClientTest`

**Interfaces:**
- Produces: `void DataCustodianBackchannelClient.revoked(GrantRevokedBackchannelRequest request)`; record `GrantRevokedBackchannelRequest(@JsonProperty("correlation_id") String correlationId)` (toString hides it); `Integer DataCustodianBackchannelException.status()` (the HTTP status received, `null` for a transport failure) and `String DataCustodianBackchannelException.failureCode()` returning `HTTP <status>`, `unexpected <status>` (a 2xx other than 204) or `transport`.
- `isGrantEnded()` is `true` only for a 404 **whose body parses as JSON with `"error": "not_found"`**, for every path that reads 404 as grant-ended (`token-refreshed`, `token-issued`, `revoked`).

- [ ] **Step 1: Write the failing tests** — `revokedWireContract` (STRICT against the fixture, 204 accepted); `revokedFailures`: DC fixed 404 → `isGrantEnded()` true, `status()` 404; a 404 with a plain-text body and a 404 with `{"error":"other"}` → `isGrantEnded()` false; 500 → `failureCode()` `HTTP 500`; 200 → `unexpected 200`; `IOException` → `transport`, `status()` null. Update `tokenRefreshedNotFoundIsGrantEnded` and `tokenIssuedFailures` to send the fixed body, and add the plain-404 case to `token-refreshed`.
- [ ] **Step 2: Run** `mvn test -pl openespi-authserver -Dtest=DataCustodianBackchannelClientTest`; expect FAIL.
- [ ] **Step 3: Implement** with the existing `postExpectingNoContent`; parse the 404 body with a Jackson 3 `JsonMapper` in the `onStatus` handler (a parse failure means not grant-ended). Leave `isNotApplied()` in place (Task 6 removes it).
- [ ] **Step 4: Run; expect PASS.**
- [ ] **Step 5: Commit** `feat(authserver): back-channel revoked; only the DC's own 404 ends a grant (#429)`.

### Task 3: AS outbox table and DAO

**Files:**
- Create: `openespi-authserver/src/main/resources/db/vendor/{h2,mysql,postgresql}/V15_0_0__create_dc_grant_revocation.sql`
- Create: `openespi-authserver/src/main/java/org/greenbuttonalliance/espi/authserver/revocation/GrantRevocationReason.java`, `.../revocation/GrantRevocationOutbox.java`, `.../revocation/PendingRevocation.java`
- Test: `.../revocation/GrantRevocationOutboxTest.java` (H2, same setup as `RegisteredClientAdminDaoTest`); `.../integration/GrantRevocationOutboxVendorTest.java` (`testcontainers-it`, MySQL and PostgreSQL, like `AuthorizationPurgeVendorPortabilityTest`)

**Interfaces:**
- Table `dc_grant_revocation`: `correlation_id VARCHAR(64) PRIMARY KEY`, `reason VARCHAR(32) NOT NULL`, `created_at`, `attempts INT NOT NULL DEFAULT 0`, `next_attempt_at NOT NULL`, `last_error VARCHAR(64)`, `failed_at` (nullable); index on `next_attempt_at`.
- `enum GrantRevocationReason { REFRESH_TOKEN_REVOKED, ADMIN_TOKEN_REVOKED, CLIENT_TOKENS_REVOKED, CLIENT_DELETED, EXCHANGE_REFUSED, REFRESH_REFUSED }` with `String code()` = the Global Constraints strings.
- `record PendingRevocation(String correlationId, GrantRevocationReason reason, Instant createdAt, int attempts, Instant failedAt)`.
- `@Repository GrantRevocationOutbox(JdbcTemplate)`:
  - `boolean enqueue(String correlationId, GrantRevocationReason reason, Instant now)` — inserts with `next_attempt_at = now`; a duplicate key is swallowed and returns `false`; must run in the caller's transaction (`Propagation.MANDATORY`).
  - `List<PendingRevocation> claimDue(Instant now, int limit)` — `SELECT ... WHERE next_attempt_at <= ? ORDER BY next_attempt_at FOR UPDATE SKIP LOCKED` with the vendor's row limit; `Propagation.MANDATORY`.
  - `Optional<PendingRevocation> claim(String correlationId)` — the same lock on one row; `MANDATORY`.
  - `void delete(String correlationId)`; `void reschedule(String correlationId, int attempts, Instant nextAttemptAt, String lastError, Instant failedAt)`.

- [ ] **Step 1: Write the failing tests** — enqueue then claim returns it; a second enqueue of the same id returns `false` and leaves one row with the first reason; a row with a future `next_attempt_at` is not claimed; `reschedule` and `delete` take effect; calling `enqueue` outside a transaction throws `IllegalTransactionStateException`. Vendor test: two transactions on two connections — the second `claimDue` skips the row the first holds; the MySQL `DATETIME(6)` round-trips `2040-01-01T00:00:00.123456Z`.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement** the scripts and the DAO.
- [ ] **Step 4: Run; expect PASS** (Windows H2 test; WSL `wsl-as-it.sh`).
- [ ] **Step 5: Commit** `feat(authserver): dc_grant_revocation outbox table (#429)`.

### Task 4: AS sender: after-commit send and scheduled retry

**Files:**
- Create: `.../revocation/GrantRevocationProperties.java` (record, `@ConfigurationProperties("espi.authserver.grant-revocation")`, defaults per Global Constraints), `.../revocation/GrantRevocationSender.java`, `.../revocation/GrantRevocations.java`, `.../config/GrantRevocationConfig.java` (like `AuthorizationPurgeConfig`: `@EnableScheduling`, `@ConditionalOnProperty(... enabled, matchIfMissing = true)`, `FixedDelayTask`, `Clock` bean if present else UTC; the job catches and logs every `RuntimeException`)
- Modify: `openespi-authserver/src/main/resources/application.yml` (document the properties with their defaults)
- Test: `GrantRevocationSenderTest`, `GrantRevocationsTest`, `GrantRevocationPropertiesTest`

**Interfaces:**
- `GrantRevocations` (the one entry point for writers): `void revoke(String correlationId, GrantRevocationReason reason)` — `MANDATORY` transaction; calls `outbox.enqueue(...)`, and when it returned `true` registers a `TransactionSynchronization.afterCommit` that submits `sender.sendNow(correlationId)` to the injected `TaskExecutor` (Boot's `applicationTaskExecutor`).
- `GrantRevocationSender`: `void sendNow(String correlationId)` (own transaction; `outbox.claim`, send, apply the outcome; never throws); `int sendDue()` (own transaction; `claimDue(now, batchSize)`, send each, apply the outcome; returns the number delivered).
- Outcome rules: success or `isGrantEnded()` → `delete`; any other `RuntimeException` → `attempts + 1`, `next_attempt_at = now + min(backoffMax, backoffInitial × 2^(attempts−1))`, `last_error = failureCode()` (or `transport` for a non-back-channel exception); when `now − created_at ≥ giveUpAfter` and `failed_at` is null → set `failed_at = now` and log ERROR once (reason and authorization-neutral text, correlation id at DEBUG). A row with `failed_at` keeps being retried at `backoffMax`.

- [ ] **Step 1: Write the failing tests** (mocked client and a fixed `Clock`): 204 deletes; the DC's 404 deletes; 500 reschedules with attempts 1 and `next_attempt_at = now + 5s`, then 10s, 20s ... capped at 5 min; `last_error` is `HTTP 500` / `transport` / `unexpected 200`; at `created_at + 1d` `failed_at` is set and ERROR logged once; a row whose send throws `IllegalStateException` is rescheduled and the next row is still sent (Review Focus 5); `GrantRevocations.revoke` registers the after-commit send only for a new row and submits nothing when the transaction rolls back; `sendNow` with the DC down leaves the row and throws nothing (Review Focus 4); properties defaults and binding.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run; expect PASS.**
- [ ] **Step 5: Commit** `feat(authserver): grant revocations are sent after commit and retried (#429)`.

### Task 5: AS write points

**Files:**
- Modify: `.../grant/GrantContextEnrichingAuthorizationService.java` (needs `GrantRevocations` and a `TransactionTemplate`; update its bean wiring in `AuthorizationServerConfig`)
- Modify: `.../repository/RegisteredClientAdminDao.java` (`deleteAuthorizations`, `deleteByClientId`)
- Modify: `.../controller/OAuthAdminController.java` only if the reason cannot be passed otherwise (see Step 3)
- Test: `GrantContextEnrichingAuthorizationServiceTest`, `RegisteredClientAdminDaoTest`, `ClientAdminServiceTest`, `OAuthAdminControllerTest`; an integration test `GrantRevocationFlowIntegrationTest` (H2, `@SpringBootTest` like the existing AS integration tests) driving `/oauth2/revoke` and the admin endpoints

**Interfaces:**
- Consumes: `GrantRevocations.revoke(String, GrantRevocationReason)`.
- Produces: `void GrantContextEnrichingAuthorizationService.remove(OAuth2Authorization authorization, GrantRevocationReason reason)` (the reason-carrying remove used by Tasks 5 and 6); the interface `remove(OAuth2Authorization)` delegates to it with `ADMIN_TOKEN_REVOKED`.
- Rules: `save` reads the stored authorization (`delegate.findById`) in the same transaction; when the stored refresh token exists and is not invalidated, and the saved one is the **same token value** and is invalidated, it calls `revoke(..., REFRESH_TOKEN_REVOKED)` with the save. `remove(auth, reason)` for a customer grant calls `revoke(..., reason)` with the delete. The DAO, before its `DELETE FROM oauth2_authorization`, selects `attributes` of the client's authorizations, reads `espi.correlation_id` and `espi.granted_scope` with Jackson (`JsonMapper.readTree`; a row that does not parse is logged at WARN by id and skipped), and calls `revoke` with `CLIENT_TOKENS_REVOKED` (`deleteAuthorizations`) or `CLIENT_DELETED` (`deleteByClientId`).

- [ ] **Step 1: Write the failing tests** — a row per §2 event: `/oauth2/revoke` of the refresh token (`refresh_token_revoked`); of the access token only (no row); admin single-token revoke (`admin_token_revoked`); revoke-all (#349) and client delete (one row per customer grant, none for client-credentials authorizations); a normal refresh, with `reuseRefreshTokens(true)` and with a rotating client, writes no row (Review Focus 1); an authorization-code replay writes `refresh_token_revoked` (Review Focus 2); revoking the refresh token twice leaves one row and both requests succeed (Review Focus 3); a failing delegate `save` / `remove` leaves no row.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement.** `OAuthAdminController` keeps calling `authorizationService.remove(authorization)` (it gets `ADMIN_TOKEN_REVOKED` from the default).
- [ ] **Step 4: Run; expect PASS** (Windows non-Docker AS suite).
- [ ] **Step 5: Commit** `feat(authserver): ending a customer grant at the AS queues its revocation at the DC (#429)`.

### Task 6: Refuse and revoke; refresh refused by the DC

**Files:**
- Modify: `.../service/EspiTokenResponseSuccessHandler.java`, `.../service/GrantBackchannelTokenCustomizer.java`, `.../backchannel/DataCustodianBackchannelException.java`, `.../backchannel/DataCustodianBackchannelClient.java`, `.../config/AuthorizationServerConfig.java` (handler wiring if its constructor changes)
- Test: `EspiTokenResponseSuccessHandlerTest`, `GrantBackchannelTokenCustomizerTest`, `DataCustodianBackchannelClientTest`, `AuthCodeFlowOrchestrationIntegrationTest`

**Interfaces:**
- Consumes: `GrantContextEnrichingAuthorizationService.remove(OAuth2Authorization, GrantRevocationReason)`.
- Handler rule: one `token-issued` call; `204` → the token is returned; any failure → `remove(authorization, EXCHANGE_REFUSED)`, then `OAuth2AuthenticationException(server_error, "The Data Custodian could not activate the grant")`; if `remove` throws, log ERROR and still throw the same `server_error`.
- Customizer refresh rule: on `token-refreshed` with `isGrantEnded()`, remove the authorization with `REFRESH_REFUSED` (by `findById` of the authorization in the context) and answer `invalid_grant` as today.
- Removed: the second call, `isNotApplied()`, `connectionNeverMade`, the refresh-token / no-refresh-token split and their tests.

- [ ] **Step 1: Write the failing tests** — 204 returns the token and writes no row; 404, 500, timeout, `unexpected 200` each remove with `exchange_refused` and answer `server_error` with a description free of the DC's text, with exactly one `token-issued` call; removal failure still refuses; refresh with the DC's 404 → `invalid_grant` and the authorization is gone (a second refresh with the same token is `invalid_grant` without a DC call); refresh with a 500 → `server_error` and the authorization stays.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement**, deleting the round-5 code paths.
- [ ] **Step 4: Run; expect PASS** (Windows AS suite; WSL `testcontainers-it`).
- [ ] **Step 5: Commit** `fix(authserver): refuse and revoke when token-issued fails; a refresh the DC refused ends the AS authorization (#429)`.

### Task 7: Every customer grant has a refresh token

**Files:**
- Create: `.../grant/RefreshTokenRequiredPolicy.java`
- Modify: `.../config/AuthorizationServerConfig.java` (append to the `authorizationCodeRequestAuthenticationValidator` chain, after `EspiGrantScopePolicy.authorizationCodeValidator()`), `.../service/GrantBackchannelTokenCustomizer.java`
- Test: `RefreshTokenRequiredPolicyTest`, `GrantBackchannelTokenCustomizerTest`, an authorization-request integration test in the style of the existing `/oauth2/authorize` tests

**Interfaces:**
- `static Consumer<OAuth2AuthorizationCodeRequestAuthenticationContext> RefreshTokenRequiredPolicy.authorizationCodeValidator()` — throws `OAuth2AuthorizationCodeRequestAuthenticationException` with `OAuth2ErrorCodes.UNAUTHORIZED_CLIENT` when the registered client lacks `AuthorizationGrantType.REFRESH_TOKEN`; it runs after the redirect URI was validated, so Spring returns the error to the client's redirect URI.
- Customizer: at the code exchange of a customer grant, before provisioning, the same check throws `OAuth2AuthenticationException(unauthorized_client)`; nothing is provisioned.

- [ ] **Step 1: Write the failing tests** — the authorization request of a client without `refresh_token` redirects to its redirect URI with `error=unauthorized_client` and the customer is never delegated to the DC; with `refresh_token` it is delegated as today; the code exchange of such a client is `unauthorized_client` and the back-channel client is never called; `client_credentials` tokens are unaffected. Update test fixtures whose customer-grant clients lack `refresh_token`.
- [ ] **Step 2: Run; expect FAIL.**
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run; expect PASS** (Windows AS suite; WSL `testcontainers-it`).
- [ ] **Step 5: Commit** `feat(authserver): a customer grant requires a client registered for refresh_token (#429)`.

### Task 8: Docs

**Files:**
- Modify: `contracts/README.md` (the `revoked` endpoint and fixture; replace the round-6 known-gap text and the `token-issued` retry text with refuse-and-revoke), `.claude/rules/datacustodian-api.md` (same), `docs/superpowers/specs/2026-12-29-415-grant-term-and-token-expiry-design.md` (one line in §4 pointing to #429's design), `openespi-authserver/DEPLOYMENT_GUIDE.md` (the table, the properties, AS and DC deployed together)

- [ ] **Step 1:** Edit the four files.
- [ ] **Step 2:** `grep -rn "isNotApplied\|asks once more\|Known gap, deferred to #429" contracts .claude docs openespi-authserver/src` returns nothing.
- [ ] **Step 3: Commit** `docs: grant revocation reaches the DC (#429)`.
