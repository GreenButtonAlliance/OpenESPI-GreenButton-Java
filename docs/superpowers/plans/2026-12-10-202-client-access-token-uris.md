# #202 Client Access Token URIs Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every `client_credentials` client access token (`FB=34_35`, `FB=66_67`, `FB=34_35_66_67`) gets a new DC Authorization and Bulk Subscription(s), and its token response and introspection carry `authorizationURI`, `resourceURI` and/or `customerResourceURI`.

**Architecture:** The AS token customizer gains a `client_credentials` branch that calls a new DC back-channel endpoint (`/internal/backchannel/v1/client-authorizations`). The DC creates a customer-less Authorization and Bulk Subscriptions (rows with a null `retail_customer_id`) with ids from `CustodianIdGenerator`. The DC treats all three scopes as the client access token (no `FB_` authorities) and a Bulk token reads nothing until #256.

**Tech Stack:** Java 25, Spring Boot 4.2, Spring Authorization Server (Spring Security 7.2), Spring Data JPA / Hibernate 7.4, Flyway, JUnit Jupiter 6, Mockito, AssertJ, Testcontainers (MySQL, PostgreSQL).

**Spec:** `docs/superpowers/specs/2026-12-10-202-client-access-token-uris-design.md`

## Global Constraints

- The three client access token scopes are exactly `FB=34_35`, `FB=66_67`, `FB=34_35_66_67`; no other spelling is recognised.
- A `client_credentials` request carries at most one `FB=` term; two or more → `invalid_scope`.
- Bulk URI form: `{resourceBase}/Batch/Bulk/{subscription id}` via `EspiBatchUri.batchBulk`; Authorization URI via `EspiBatchUri.authorization`.
- Ids: Authorization `ids.authorizationId(grantKey)`; energy Bulk `ids.subscriptionId(authId, SubscriptionKind.BULK)`; Retail Customer Bulk `ids.subscriptionId(authId, SubscriptionKind.CUSTOMER_BULK)` (key `customer_bulk`). No random resource id.
- The grant key is a UUID made by the AS per token issuance; it is stored in `authorizations.correlation_id`, never in a token response, never logged at INFO or above.
- The AS does not depend on openespi-common: it keeps its own copy of the three strings.
- Error messages and logs never echo an unchecked request value (`client_id`, `grant_key`, `scope`) (#384).
- Flyway: edit `V1__Create_Base_Tables.sql` in place (`.claude/rules/flyway.md`); no new migration.
- AssertJ: one chained assertion per object (CLAUDE.md).
- Use the Edit tool for every source change; never sed/awk.
- Every commit subject carries `(#202)` and ends with the `Co-Authored-By` line.

## Review Focus

1. **A client access token reaching customer data:** a token with a Bulk `resourceURI` must get no rows from `SubscriptionAccess`, no `Batch/Subscription`, and `ScopeResolver.resolve` → denied. Tests in Task 4.
2. **`Batch/Subscription/{bulk id}` requested by the DataCustodian admin:** a customer-less Subscription is not a usage subscription; expect 404, not a 500 or an empty feed with links. Test in Task 4.
3. **Replay of a grant key bound to an authorization_code grant** (a customer Authorization with the same `correlation_id`): refused, never returns the customer Authorization's URIs. Test in Task 3.
4. **Mixed-case or padded scope** (`fb=34_35`, ` FB=34_35`) at the DC introspector: `EspiScope` parses `FB` case-insensitively, so the shared set must match the same way, or such a token gets `FB_34`/`FB_35` authorities. Test in Task 1 and Task 4.
5. **A client_credentials request with no `FB=` scope** (e.g. only `ThirdParty_Admin_Access`): no back-channel call, no ESPI claims, token issued as today. Test in Task 6.

---

### Task 1: Shared client access token scopes, `CUSTOMER_BULK`

**Files:**
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/scope/ClientAccessTokenScope.java`
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/ids/SubscriptionKind.java`
- Test: `openespi-common/src/test/java/org/greenbuttonalliance/espi/common/scope/ClientAccessTokenScopeTest.java`, the existing `CustodianIdGenerator` test

**Interfaces:**
- Produces: `enum ClientAccessTokenScope { ENERGY_BULK("FB=34_35"), RETAIL_CUSTOMER_BULK("FB=66_67"), ENERGY_AND_RETAIL_CUSTOMER_BULK("FB=34_35_66_67") }` with `String value()`, `boolean energyBulk()` (true for 1st and 3rd), `boolean retailCustomerBulk()` (true for 2nd and 3rd), `static Optional<ClientAccessTokenScope> of(String scope)`.
- Produces: `SubscriptionKind.CUSTOMER_BULK` (key `customer_bulk`).

- [ ] **Step 1: Write the failing tests.** `of` returns the constant for each exact string; also for `fb=34_35` and `Fb=66_67` (the `FB` key is case-insensitive, as in `EspiScope`); empty for `FB=35_34`, `FB=34_35_67`, `FB=66`, `FB=34_35;BR=1`, ` FB=34_35` (leading space), `null`, `""`. `energyBulk()`/`retailCustomerBulk()` per constant. `SubscriptionKind.CUSTOMER_BULK.key()` is `customer_bulk`, and `subscriptionId(a, CUSTOMER_BULK)` differs from `subscriptionId(a, BULK)`.
- [ ] **Step 2: Run** `mvn test -pl openespi-common -Dtest='ClientAccessTokenScopeTest,CustodianIdGeneratorTest'` → FAIL (class missing).
- [ ] **Step 3: Implement.** `of`: if the text starts with `FB=` ignoring case, compare the remainder to each constant's remainder exactly; otherwise empty. Add `CUSTOMER_BULK` after `BULK`.
- [ ] **Step 4: Run** the same command → PASS.
- [ ] **Step 5: Commit** `feat(common): the three client access token scopes and the Retail Customer Bulk subscription kind (#202)`.

### Task 2: Bulk Subscriptions without a RetailCustomer

**Files:**
- Modify: `openespi-common/src/main/resources/db/migration/V1__Create_Base_Tables.sql:287` (`retail_customer_id CHAR(36),` without `NOT NULL`)
- Modify: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/domain/usage/SubscriptionEntity.java:89` (drop `@NotNull`), add a Javadoc line: null only for a Bulk Subscription
- Test: `openespi-common/src/test/java/.../repositories/usage/SubscriptionRepositoryTest.java` (H2) and its MySQL / PostgreSQL variants (read `.claude/rules/common-tests.md` first: `SharedContainers`, no own containers)

**Interfaces:**
- Produces: a `SubscriptionEntity` built with `new SubscriptionEntity(UUID id)` may be saved with `retailCustomer == null`; `findByRetailCustomer_Id` never returns it.

- [ ] **Step 1: Write the failing test** `shouldSaveBulkSubscriptionWithoutRetailCustomer` in each vendor's repository test: save an Authorization (null customer) and a Subscription (null customer, no usage points); `findById` returns it with `retailCustomer` null and `usagePoints` empty; `findByRetailCustomer_Id(any)` does not contain it.
- [ ] **Step 2: Run** `mvn test -pl openespi-common -Dtest='SubscriptionRepository*Test'` → FAIL (NOT NULL / validation).
- [ ] **Step 3: Edit V1 and the entity** as listed. The vendor V2 foreign keys stay.
- [ ] **Step 4: Run** the same command (Docker via WSL for MySQL/PostgreSQL) → PASS.
- [ ] **Step 5: Commit** `feat(common): a Bulk Subscription has no RetailCustomer (#202)`.

### Task 3: `ClientAuthorizationProvisioningService`

**Files:**
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/ClientAuthorizationProvisioningService.java`
- Create: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/service/impl/ClientAuthorizationProvisioningServiceImpl.java`
- Test: `openespi-common/src/test/java/.../service/impl/ClientAuthorizationProvisioningServiceImplTest.java` (Mockito, like `SubscriptionProvisioningServiceImplTest`)

**Interfaces:**
- Consumes: Task 1 (`ClientAccessTokenScope`, `CUSTOMER_BULK`), Task 2.
- Produces:
  ```java
  public interface ClientAuthorizationProvisioningService {
      ClientAuthorizationResult provision(ClientAuthorizationCommand command);
      record ClientAuthorizationCommand(String grantKey, String clientId, String scope, Instant expiresAt) {}
      record ClientAuthorizationResult(UUID authorizationId, String authorizationUri,
                                       String resourceUri, String customerResourceUri) {}
  }
  ```
  Throws `IllegalArgumentException` with a fixed message (never the value) for an invalid command.

- [ ] **Step 1: Write the failing tests:**
  - `FB=34_35`: Authorization id `ids.authorizationId(grantKey)`, `retailCustomer` null, `thirdParty` = clientId, `status` ACTIVE, `grantType` `CLIENT_CREDENTIALS`, `scope` `FB=34_35`, `correlationId` = grantKey, `expiresIn` = `expiresAt.getEpochSecond()`, `authorizedPeriod` start = now (fixed `Clock`) and duration = seconds to `expiresAt`; one Subscription `subscriptionId(authId, BULK)` with null customer and no usage points; result `resourceUri` = `batchBulk(base, that id)`, `customerResourceUri` null, `authorizationUri` = `authorization(base, authId)`.
  - `FB=66_67`: one Subscription `CUSTOMER_BULK`; `resourceUri` null; `customerResourceUri` = its Bulk URI.
  - `FB=34_35_66_67`: both Subscriptions and both URIs.
  - Replay, same client, customer-less stored Authorization → the stored URIs, nothing saved.
  - Replay from another client → refused. Replay where the stored Authorization has a RetailCustomer (an authorization_code grant) → refused (Review Focus 3).
  - Refused, message not containing the input: scope not one of the three; unknown client_id (`applicationInformationRepository.findByClientId` empty); grant key null, blank, padded (`normalizePartyId` differs), or over 64 characters; `expiresAt` null or not after now.
- [ ] **Step 2: Run** `mvn test -pl openespi-common -Dtest=ClientAuthorizationProvisioningServiceImplTest` → FAIL.
- [ ] **Step 3: Implement** with constructor injection (`AuthorizationRepository`, `ApplicationInformationRepository`, `CustodianIdGenerator`, `Clock`, the resource base URI exactly as `SubscriptionProvisioningServiceImpl` gets it), `@Transactional`. Validate the grant key the way `SubscriptionProvisioningServiceImpl.validate` validates `correlation_id`. Persist the new `AuthorizationEntity` (it is `Persistable`: saved, not merged). Log at INFO the Authorization id and the scope constant name only.
- [ ] **Step 4: Run** the same command → PASS.
- [ ] **Step 5: Commit** `feat(common): provision a DC Authorization and Bulk Subscriptions for a client access token (#202)`.

### Task 4: DC endpoint, token check and fail-closed reads

**Files:**
- Create: `openespi-datacustodian/src/main/java/.../web/internal/backchannel/ClientAuthorizationProvisioningController.java`
- Create: `openespi-datacustodian/src/main/java/.../web/internal/backchannel/dto/ClientAuthorizationRequest.java`, `.../dto/ClientAuthorizationResponse.java`
- Modify: `openespi-datacustodian/src/main/java/.../config/EspiScopeOpaqueTokenIntrospector.java:64,80` (use `ClientAccessTokenScope.of(scope).isPresent()`; remove `CLIENT_ACCESS_TOKEN_SCOPE` and update its callers)
- Modify: `openespi-datacustodian/src/main/java/.../web/api/scope/ScopeResolver.java:48-50,93-97,169` (Bulk → `ResourceScope.denied()`; `espiScopes` skips any `ClientAccessTokenScope`; Javadoc)
- Modify: `openespi-datacustodian/src/main/java/.../web/api/SubscriptionFeedAssembler.java:160` (a Subscription with no RetailCustomer → `Optional.empty()`)
- Modify: `.claude/rules/datacustodian-api.md` (the client-authorizations back-channel; Bulk tokens read nothing until #256)
- Test: `ClientAuthorizationProvisioningControllerTest`, `BackchannelWireContractTest`, `EspiScopeOpaqueTokenIntrospectorTest`, `ScopeResolverTest`, `SubscriptionAccess` test, `UsageSubscriptionController` test, `OAuthTokenController` test, `AuthorizationController` test (all under `openespi-datacustodian/src/test/...`)

**Interfaces:**
- Consumes: Task 3's service and records, Task 1's `ClientAccessTokenScope`.
- Produces (wire contract for Task 6):
  - `POST /internal/backchannel/v1/client-authorizations`, request JSON `{"grant_key": string ≤64, "client_id": string, "scope": string, "expires_at": ISO-8601 instant}` (all `@NotBlank`/`@NotNull`).
  - 201 response JSON `{"authorization_id": uuid, "authorization_uri": string, "resource_uri": string|null, "customer_resource_uri": string|null}`.
  - 400 `{"error": "invalid_request", "error_description": <the service's fixed message>}`.

- [ ] **Step 1: Write the failing tests:**
  - Controller: 201 and the body above for each scope (service mocked); 400 with the fixed message for an `IllegalArgumentException`; 400 for a missing field; 401 without back-channel credentials.
  - Wire contract: the DC request/response JSON field names equal the AS records' (Task 6) names; follow `BackchannelWireContractTest`.
  - Introspector: each of the three scopes (and `fb=66_67`) on a client_credentials principal → exactly `ESPI_CLIENT_ACCESS_TOKEN`, no `FB_` authority; on a non-client_credentials principal → no authority at all.
  - `ScopeResolver.resolve` with `resourceURI` = a Bulk URI → `ResourceScope.denied()`; with only `customerResourceURI` = a Bulk URI → denied; `canReadSubscription` false for every client access token scope.
  - `SubscriptionAccess`: a client access token with a Bulk `resourceURI` reads no UsagePoint, MeterReading, IntervalBlock, ReadingType or summary row.
  - `Batch/Subscription/{bulk subscription id}` as DataCustodian admin → 404 (Review Focus 2).
  - `OAuthTokenController` index and `AuthorizationController` list/entry with a customer-less client Authorization → 200, the Authorization present, no exception; the Third Party sees its own, not another client's.
  - `NotificationServiceImpl.notify` is not reached for a Bulk Subscription (no code path calls it with one); if a path exists, it must not throw on a null customer.
- [ ] **Step 2: Run** `mvn test -pl openespi-datacustodian -am -Dtest='ClientAuthorizationProvisioningControllerTest,BackchannelWireContractTest,EspiScopeOpaqueTokenIntrospectorTest,ScopeResolverTest,*SubscriptionAccess*Test,*UsageSubscription*Test,*OAuthTokenController*Test,*AuthorizationController*Test' -Dsurefire.failIfNoSpecifiedTests=false` → FAIL.
- [ ] **Step 3: Implement.** The controller's `@ExceptionHandler` logs and returns only the fixed message. Do not change `SubscriptionProvisioningController`'s handler (that is #384).
- [ ] **Step 4: Run** the same command → PASS; then `mvn test -pl openespi-datacustodian` → all pass.
- [ ] **Step 5: Commit** `feat(datacustodian): client-authorizations back-channel; client access tokens and Bulk tokens read no customer data (#202)`.

### Task 5: AS scope policy

**Files:**
- Modify: `openespi-authserver/src/main/java/.../grant/EspiGrantScopePolicy.java:66,74-80,210-216`
- Test: `openespi-authserver/src/test/java/.../grant/EspiGrantScopePolicyTest.java`, `ClientMetadataValidator` test

**Interfaces:**
- Produces: `public static final Set<String> CLIENT_ACCESS_TOKEN_SCOPES = Set.of("FB=34_35", "FB=66_67", "FB=34_35_66_67")` (replaces `CLIENT_ACCESS_TOKEN_SCOPE`; update callers), all in `ADMINISTRATIVE_SCOPES`; `static boolean energyBulk(String scope)`, `static boolean retailCustomerBulk(String scope)`; `static Optional<String> clientAccessTokenScope(Set<String> scopes)` (the one client access token scope among them, if any).

- [ ] **Step 1: Write the failing tests:** `isClientCredentialsScope` true for the three, false for `FB=35_34`, `FB=34_35_67`, `FB=66`; `requireClientCredentialsScopes` throws `invalid_scope` for `{FB=34_35, FB=66_67}` and for `{FB=34_35, FB=36_40}` (two `FB=` terms), passes for `{FB=34_35_66_67, ThirdParty_Admin_Access}`; `isAuthorizationCodeScope` false for all three; `ClientMetadataValidator` accepts registering each of the three for a client_credentials client.
- [ ] **Step 2: Run** `mvn test -pl openespi-authserver -Dtest='EspiGrantScopePolicyTest,ClientMetadataValidatorTest'` → FAIL.
- [ ] **Step 3: Implement.** Count `FB=` terms with the same parse `functionBlocks` uses.
- [ ] **Step 4: Run** the same command → PASS.
- [ ] **Step 5: Commit** `feat(authserver): the three client access token scopes, one FB= term per client_credentials request (#202)`.

### Task 6: AS back-channel client and token customizer

**Files:**
- Create: `openespi-authserver/src/main/java/.../backchannel/ClientAuthorizationBackchannelRequest.java`, `.../ClientAuthorizationBackchannelResponse.java` (records with the Task 4 JSON names)
- Modify: `openespi-authserver/src/main/java/.../backchannel/DataCustodianBackchannelClient.java` (add `CLIENT_AUTHORIZATIONS_PATH = "/internal/backchannel/v1/client-authorizations"`)
- Modify: `openespi-authserver/src/main/java/.../service/GrantBackchannelTokenCustomizer.java`
- Test: `DataCustodianBackchannelClientTest`, `GrantBackchannelTokenCustomizerTest`

**Interfaces:**
- Consumes: Task 4 wire contract, Task 5 policy helpers.
- Produces: `ClientAuthorizationBackchannelResponse provisionClient(ClientAuthorizationBackchannelRequest request)` throwing `DataCustodianBackchannelException` like `provision`.

- [ ] **Step 1: Write the failing tests:**
  - Client: posts to the new path with the same Basic auth; maps 4xx/5xx and I/O errors to `DataCustodianBackchannelException`.
  - Customizer, `CLIENT_CREDENTIALS` access token with `FB=34_35` (context has no `OAuth2Authorization`): calls `provisionClient` once with a UUID grant key, the client id, `FB=34_35` and the claims' `expiresAt`; writes `resourceURI` and `authorizationURI`, no `customerResourceURI`. Same for `FB=66_67` (`customerResourceURI`, `authorizationURI`) and `FB=34_35_66_67` (all three). Two tokens → two different grant keys.
  - Missing required URI in the response (e.g. no `resource_uri` for `FB=34_35`, no `authorization_uri`) → `OAuth2AuthenticationException` `server_error`.
  - Back-channel exception → `server_error`, no claims.
  - `ThirdParty_Admin_Access` only → no call, no claims (Review Focus 5).
  - Existing authorization_code and refresh tests still pass unchanged.
- [ ] **Step 2: Run** `mvn test -pl openespi-authserver -Dtest='DataCustodianBackchannelClientTest,GrantBackchannelTokenCustomizerTest'` → FAIL.
- [ ] **Step 3: Implement.** In `customize`, handle `CLIENT_CREDENTIALS` before the `authorization == null` return; scopes from `context.getAuthorizedScopes()`; expiry from `context.getClaims().build().getExpiresAt()`. Never log the grant key above DEBUG.
- [ ] **Step 4: Run** the same command → PASS.
- [ ] **Step 5: Commit** `feat(authserver): a client access token carries its DC Authorization and Bulk URIs (#202)`.

### Task 7: AS integration test and seeds

**Files:**
- Create: `openespi-authserver/src/test/java/.../integration/ClientAccessTokenUrisIntegrationTest.java` (extends `AbstractAuthserverIntegrationTest`, `@MockitoBean DataCustodianBackchannelClient`, as `AuthCodeFlowOrchestrationIntegrationTest` does)
- Modify: `openespi-authserver/src/main/java/.../config/AuthorizationServerConfig.java:772` (the TP client registers the three scopes)
- Modify: `openespi-datacustodian/src/main/java/.../sample/LocalSampleDataSeedRunner.java:313` (sample `ApplicationInformation` scope lists the three)
- Modify: any AS seed migration that registers the TP client with `FB=34_35` (`git grep -n 'FB=34_35' openespi-authserver/src/main/resources`), in place

- [ ] **Step 1: Write the failing test:** `POST /oauth2/token` `grant_type=client_credentials` for each of the three scopes → 200 with the expected URI fields at top level, and `/oauth2/introspect` of that token returns the same three claims; `scope=FB=34_35 FB=66_67` → 400 `invalid_scope`; a scope not registered for the client → 400 `invalid_scope`; back-channel mock throws → 500-class `server_error`, and no token is stored.
- [ ] **Step 2: Run** `mvn test -pl openespi-authserver -Dtest=ClientAccessTokenUrisIntegrationTest` (Docker via WSL) → FAIL.
- [ ] **Step 3: Update the seeds** as listed (the TP's `application.yml` keeps `FB=34_35`).
- [ ] **Step 4: Run** `mvn test -pl openespi-authserver` → all pass, then `mvn install -DskipTests && mvn test` from the root → all pass.
- [ ] **Step 5: Commit** `test(authserver): client access token URIs end to end; seeds register the three scopes (#202)`.

### Task 8: Hand-offs (no `src/` change)

- [ ] **Step 1:** Write the openADE-Task-Force proposal text (the two new scopes, their token-response URIs, NAESB compatibility through `FB=34_35`) to `C:\Users\donal\AppData\Local\Temp\claude\s\496566025320\scratchpad\openade-202-retail-customer-bulk.md` and give the path to the owner for the openADE-Task-Force session.
- [ ] **Step 2:** Draft (do not file without the owner) a follow-up issue: the TP's client access token scope configurable (`FB=34_35` default).
- [ ] **Step 3:** Open the PR `feat: client access token ESPI URIs with Retail Customer Bulk (#202)`, body listing each design decision, closing #202; then `/code-review high <PR>`.
