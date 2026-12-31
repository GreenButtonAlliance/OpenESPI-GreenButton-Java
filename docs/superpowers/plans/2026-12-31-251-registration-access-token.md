# Third Party Registration and Registration Access Token (#251) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Third Party registers at the AS, gets a registration access token, and reads its registration as JSON at the AS and as Atom XML at the DC.

**Architecture:** The DC gains two back-channel endpoints that store the ApplicationInformation and the registration token's Authorization. The AS wraps Spring's RFC 7591 provider in one transaction that also calls the DC, and handles `FB=36_40` renewal in the token success handler under the client's row lock. Two pull requests: Part A (DC and common, Tasks 1-5) first, because the AS calls it; Part B (AS, Tasks 6-9) second.

**Tech Stack:** Java 25, Spring Boot 4.2.1, Spring Security 7.2 (Authorization Server inside it), JPA / Flyway, MapStruct, JAXB, JUnit 6, Mockito, Testcontainers.

**Spec:** `docs/superpowers/specs/2026-12-31-251-registration-access-token-design.md` (step 1 only; section 8 is another issue)

## Global Constraints

- Before each task read the rules file for its area: `.claude/rules/jaxb-dto-entity.md`, `flyway.md`, `common-tests.md`, `datacustodian-api.md`.
- Migrations are edited **in place**; add no new version. JAXB annotations only on DTOs. Edit files with the Edit tool.
- No client secret, access token, grant key or request value in a log line above DEBUG, an error body or a `toString()`.
- Setting messages name the property and its environment variable, never the value.
- Scope strings, exactly: `FB=36_40` (registration access token), `FB=34_35` (client access token).
- Token lifetime 6 hours. DC application status `2`. Mask text `[PROTECTED]`.
- Example ids are UUID v5 or `{placeholder}`. One AssertJ chain per object under test.
- Docker tests run in WSL Ubuntu-22.04. Commit subjects are Conventional Commits ending in `(#251)`; commit bodies end with the session's attribution line.
- Both PRs: `/code-review high`. Part A's PR says "Part of #251"; Part B's says "Closes #251".

Paths below are shortened: `COMMON/`, `DC/`, `AS/` = each module's `src/main/java/org/greenbuttonalliance/espi/{common,datacustodian,authserver}/`; tests go in the same package under `src/test/java`.

## Review Focus

1. `FB=36_40` requested together with `ThirdParty_Admin_Access`: refused with `invalid_scope`; otherwise a token would open ApplicationInformation without the DC having recorded it. (Tasks 4 and 8)
2. Registration JSON of the wrong type (`"thirdPartyApplicationType": "1"`, `"contacts": "a@example.com"`): 400 naming the field, never 500 or 503. (Task 6)
3. The same redirect URI or contact sent twice: stored and returned once. (Task 6)
4. A client name with non-ASCII letters (`Énergie Montréal`): the same text in the JSON and in the XML. (Tasks 3 and 7)
5. The DC admin reads a record that has no secrets at all (the sample data): masked, schema-valid, not a 500. (Task 4)

---

# Part A: Data Custodian and common

### Task 1: Repeated values and schema-valid ApplicationInformation XML

**Files:**
- Modify: `COMMON/domain/usage/ApplicationInformationEntity.java`, `COMMON/dto/usage/ApplicationInformationDto.java`, `COMMON/mapper/usage/ApplicationInformationMapper.java`, `COMMON/service/ApplicationInformationService.java` and `impl/ApplicationInformationServiceImpl.java`, `COMMON/uri/EspiBatchUri.java`
- Modify: `openespi-common/src/main/resources/db/migration/V1__Create_Base_Tables.sql:33-140`, `DC/sample/LocalSampleDataSeedRunner.java:313-345`
- Test: `ApplicationInformationRepositoryTest`, `ApplicationInformationExportServiceTest` (both exist)

**Interfaces — Produces:**
- Entity: `Set<String> redirectUris`, `Set<String> contacts` (replace the `String` fields `redirectUri`, `contacts`)
- DTO: `List<String> redirectUri`, `contacts`, `scopes`, `grantTypes`, in the element order of `espi.xsd`
- `ApplicationInformationService.export(ApplicationInformationEntity, boolean maskSecrets, OutputStream)` and `export(String feedHref, List<ApplicationInformationEntity>, boolean maskSecrets, OutputStream)`; these replace the two existing `export` methods
- `ApplicationInformationDto.PROTECTED = "[PROTECTED]"`
- `EspiBatchUri.applicationInformation(String resourceBase, Object id)` → `{base}/ApplicationInformation/{id}`

- [ ] **Step 1: Write the failing tests**
  - `ApplicationInformationRepositoryTest`: `shouldStoreEveryRedirectUriAndContact` saves two of each, flushes, clears, reloads, and asserts `containsExactlyInAnyOrder` on both.
  - `ApplicationInformationExportServiceTest`: `exportedEntryIsSchemaValidWithRepeatedValues`: two redirect URIs, two contacts, the three grant types, and scopes `FB=34_35`, `FB=36_40`. Assert that `EspiXmlSchemaValidator` reports no error, and that each of the four elements occurs once per value, sorted.
  - `maskedExportHidesBothSecrets` (secrets set) and `maskedExportOfRecordWithoutSecretsIsSchemaValid` (both null): both elements equal `[PROTECTED]`, XML valid, **and the entity's own fields are unchanged**.
- [ ] **Step 2: Run them.** `mvn test -pl openespi-common -Dtest='ApplicationInformation*Test'` → compile failure or FAIL.
- [ ] **Step 3: Change V1.** Drop columns `redirect_uris`, `redirect_uri` and `contacts`. Add tables `application_information_redirect_uris (application_information_id CHAR(36) NOT NULL, redirect_uri VARCHAR(1024))` and `application_information_contacts (…, contact VARCHAR(256))`, with the foreign key, cascade and index of `application_information_scopes`. Widen `client_secret` to `VARCHAR(1024)`: it holds ciphertext.
- [ ] **Step 4: Change entity, DTO, mapper and service.** Collections are mapped like `scope` (eager `@ElementCollection`). The mapper exports all four sorted and grant types as their schema values; `toEntity` maps them back. Mask on the **DTO** after mapping: masking the managed entity would write the mask to the database.
- [ ] **Step 5: Update the callers** the compiler reports, sample data included. The DC controller passes `false` until Task 4.
- [ ] **Step 6: Run** `mvn test -pl openespi-common,openespi-datacustodian,openespi-thirdparty -am` → PASS, MySQL and PostgreSQL containers included.
- [ ] **Step 7: Commit** `feat(common): ApplicationInformation holds and exports every redirect URI, contact, scope and grant type (#251)`

### Task 2: Required settings: encryption key and data custodian id

**Files:**
- Create: `DC/config/ApplicationInformationSettings.java`
- Modify: `COMMON/utils/encryption/FieldEncryptionConverter.java`; `openespi-handoff/.../ConfiguredSecretGuard.java`; DC `application.yml` (comment only for the new id), `application-{local,dev-mysql,dev-postgresql}.yml`, test `application-test.yml`; `DC/sample/LocalSampleDataSeedRunner.java`
- Test: `ApplicationInformationSettingsTest`, `FieldEncryptionConverterTest` (new)

**Interfaces — Produces:**
- `@Component ApplicationInformationSettings(@Value("${espi.datacustodian.id:}") String id, @Value("${espi.field.encryption.key:}") String key, Environment)` with `String dataCustodianId()`; it checks both values in the constructor
- `ConfiguredSecretGuard.PUBLISHED_FIELD_ENCRYPTION_KEYS`

- [ ] **Step 1: Write the failing tests**
  - Settings, no active profile: a missing id, a missing key and the published key each throw `IllegalStateException`. The message contains the property and `ESPI_DATACUSTODIAN_ID` or `ESPI_FIELD_ENCRYPTION_KEY`, and not the value.
  - Any profile: ids `"a"`, 65 characters and `" utility "` are refused; 2 and 64 characters are accepted. A key that is not Base64, or not 32 bytes, is refused.
  - Converter: with a key, stored text differs from the input and reads back equal. A key that cannot be used throws `IllegalStateException` instead of returning the plaintext. With no key at all, today's behaviour stays (the Third Party application relies on it).
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.** Use `ConfiguredSecretGuard.require` for the key, then the format check. Commit one random dev key, in the dev and test profile files and in the published list only. The dev id is `data_custodian`; the sample data reads `dataCustodianId()`.
- [ ] **Step 4: Correct** `espi.authorization-server.issuer-uri` in `application-dev-postgresql.yml` to `http://localhost:9999`.
- [ ] **Step 5: Run** `mvn test -pl openespi-handoff,openespi-common,openespi-datacustodian -am` → PASS.
- [ ] **Step 6: Commit** `feat(datacustodian): require a field encryption key and espi.datacustodian.id (#251)`

### Task 3: Back-channel endpoints

**Files:**
- Create: `COMMON/scope/RegistrationAccessTokenScope.java`
- Create: `DC/registration/ApplicationRegistrationService.java` (in the DC, not common, so the Third Party application never needs its settings)
- Create: `DC/web/internal/backchannel/ApplicationRegistrationController.java`; `dto/ApplicationInformationRequest.java`, `dto/RegistrationToken.java`, `dto/RegistrationTokenRequest.java`, `dto/ApplicationInformationResponse.java`
- Create: `contracts/backchannel-application-information-request.json`, `…-response.json`, `contracts/backchannel-registration-token-request.json`; modify `contracts/README.md`
- Modify: `COMMON/repositories/usage/ApplicationInformationRepository.java`, `AuthorizationRepository.java`
- Test: `ApplicationRegistrationServiceTest`, `ApplicationRegistrationControllerTest`, `BackchannelWireContractTest` (exists)

**Interfaces — Produces:**
- `RegistrationAccessTokenScope.VALUE = "FB=36_40"`, `static boolean matches(String scope)` (key case-insensitive, rest exact, like `ClientAccessTokenScope.of`)
- `ApplicationInformationRepository.findWithLockByClientId(String): Optional<…>` (`PESSIMISTIC_WRITE`)
- `AuthorizationRepository.revokeActiveByClientIdAndScope(String clientId, String scope): int`
- `ApplicationRegistrationService.register(ApplicationInformationRequest)` and `.replaceToken(RegistrationTokenRequest)`, both returning `ApplicationInformationResponse(String applicationInformationUri, String authorizationUri)`
- `POST /internal/backchannel/v1/application-information`, `POST /internal/backchannel/v1/registration-tokens`

**Wire format** (snake_case; the fixtures hold exactly these):

| Record | Members |
|---|---|
| request | `client_id`, `client_secret`, `client_id_issued_at` (epoch seconds), `client_name`, `redirect_uris`, `grant_types`, `scopes`, `software_id`, `software_version`, `third_party_notify_uri`; optional `client_uri`, `logo_uri`, `tos_uri`, `policy_uri`, `contacts`, `third_party_application_description`, `third_party_application_status`, `third_party_application_type`, `third_party_application_use` (integers), `third_party_phone`, `third_party_user_portal_screen_uri`, `registration` |
| `registration` | `grant_key`, `access_token`, `expires_at` (ISO instant) |
| token request | `client_id`, `grant_key`, `access_token`, `expires_at` |
| response | `application_information_uri`, `authorization_uri` (absent without `registration`) |

- [ ] **Step 1: Write the failing service tests**
  - `register` stores id `ids.applicationInformationId(clientId)`, `dataCustodianId` from the settings, status `"2"`, `registrationClientUri` = its own ApplicationInformation URL, the AS endpoints `{issuer}/oauth2/authorize`, `/token`, `/register`, the resource endpoint, the Bulk URI `{base}/Batch/Bulk`, and `client_secret_expires_at` 0. The export validates against the schema. Include `Énergie Montréal`.
  - With `registration`: an ACTIVE `CLIENT_CREDENTIALS` Authorization with id `ids.authorizationId(grantKey)`, scope `FB=36_40`, no RetailCustomer, no Subscription, `resourceURI` = the ApplicationInformation URL. Without it: no Authorization, no `authorization_uri`.
  - `replaceToken` stores the new token, leaves exactly one ACTIVE `FB=36_40` Authorization, sets the former one `REVOKED`, and touches neither the client's `FB=34_35` Authorization nor its customer grants.
  - After `register`, `ClientAuthorizationProvisioningService.provision` succeeds for the client with `FB=34_35`.
- [ ] **Step 2: Write the failing controller tests:** 201 for both endpoints; 409 for a known `client_id`, with the stored row unchanged; 404 with `"error":"not_found"` for an unknown client's token; 400 for a missing field and for malformed JSON, with fixed text that holds no request value; 500 fixed for a database failure; 401 without Basic credentials. The `toString()` of all three request records contains neither secret nor token nor grant key.
- [ ] **Step 3: Run them** → FAIL.
- [ ] **Step 4: Implement.** Follow `ClientAuthorizationProvisioningController` for errors and `ClientAuthorizationProvisioningServiceImpl` for the Authorization's fields (`expiresIn` is epoch **milliseconds**) and its grant-key checks. `replaceToken` locks the ApplicationInformation row first.
- [ ] **Step 5: Bind the fixtures** in `BackchannelWireContractTest`.
- [ ] **Step 6: Run** `mvn test -pl openespi-common,openespi-datacustodian -am` → PASS.
- [ ] **Step 7: Commit** `feat(datacustodian): back-channel records a registration and replaces its access token (#251)`

### Task 4: Access to ApplicationInformation

**Files:**
- Modify: `DC/config/EspiScopeOpaqueTokenIntrospector.java`, `DC/config/SecurityConfiguration.java`, `DC/web/api/ApplicationInformationRESTController.java`, `DC/web/api/AdminCaller.java` (javadoc)
- Test: `EspiScopeOpaqueTokenIntrospectorTest`, `ApplicationInformationRESTControllerTest` (both exist)

**Interfaces — Consumes:** `RegistrationAccessTokenScope.matches`, `export(…, maskSecrets, …)`. **Produces:** `EspiScopeOpaqueTokenIntrospector.REGISTRATION_ACCESS_TOKEN = "ESPI_REGISTRATION_ACCESS_TOKEN"`

- [ ] **Step 1: Write the failing tests**
  - Introspector: scope `FB=36_40` with `sub` = `client_id` → exactly that one authority. With another `sub` → none. `FB=36_40` beside any second scope → the registration authority is not granted, and no `FB_36` or `FB_40` either.
  - Controller, each row of the design's table 5.4: the registration token gets a feed with only its own entry and real secrets, its own entry 200, another id 404. The admin gets everything, masked, including a record without secrets. `ESPI_CLIENT_ACCESS_TOKEN`, `SCOPE_ThirdParty_Admin_Access` and `FB_4` + `FB_5` get 403 on both URLs.
  - The registration authority gets 403 on `UsagePoint`, `Authorization`, `Batch/Bulk/{id}`, `Batch/Subscription/{id}` and `Customer`.
  - The registration token's owner still reads its entry when its stored Authorization is `REVOKED` (design 6.2, lost answer).
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.** Replace `adminOrTpAdmin` with a manager for the admin or the new authority, and both `@PreAuthorize` rules likewise. `maskSecrets` = `AdminCaller.isDataCustodianAdmin(authentication)`.
- [ ] **Step 4: Update existing tests** that expected `ThirdParty_Admin_Access` to read ApplicationInformation: they now expect 403.
- [ ] **Step 5: Run** `mvn test -pl openespi-datacustodian -am` → PASS.
- [ ] **Step 6: Commit** `feat(datacustodian): only the registration access token or the admin reads ApplicationInformation (#251)`

### Task 5: Encryption at rest on every database, and documents

**Files:**
- Test: DC `ApplicationInformationEncryptionTest` (H2); one case each in common's MySQL and PostgreSQL container tests
- Modify: `.claude/rules/datacustodian-api.md`, `CLAUDE.md` ("Configured secrets": the encryption key and the new id), `openespi-datacustodian/README.md` if it lists settings

- [ ] **Step 1: Write the tests.** Save an ApplicationInformation and an Authorization, then read `client_secret`, `registration_access_token` and `access_token` with `JdbcTemplate`: none equals or contains the plaintext, and the entity reads back equal.
- [ ] **Step 2: Run them.** If the container tests' profiles have no key, add the dev key to `test-mysql` and `test-postgresql`. Expected: PASS.
- [ ] **Step 3: Update the documents** for the access table, the two endpoints and the two settings.
- [ ] **Step 4: Run** `mvn test` for all modules → PASS.
- [ ] **Step 5: Commit** `test(datacustodian): registration secrets are encrypted on every database (#251)`, then open Part A's PR.

---

# Part B: Authorization Server

### Task 6: Registration metadata: rules and storage

**Files:**
- Create: `AS/registration/EspiRegistrationMetadata.java`, `AS/repository/RegistrationMetadataDao.java`
- Modify: `AS/service/ClientMetadataValidator.java` (`validateSelfRegistration`), `AS/config/AuthorizationServerConfig.java` (converter, validator)
- Modify: `openespi-authserver/src/main/resources/db/vendor/{h2,mysql,postgresql}/V1_0_0__create_oauth2_schema.sql`
- Test: `ClientMetadataValidatorTest` (exists), `EspiRegistrationMetadataTest`, `RegistrationMetadataDaoIntegrationTest` (H2, MySQL, PostgreSQL)

**Interfaces — Produces:**
- `record EspiRegistrationMetadata(String clientName, String softwareId, String softwareVersion, String thirdPartyNotifyUri, String clientUri, String logoUri, String tosUri, String policyUri, List<String> contacts, String applicationDescription, Integer applicationStatus, Integer applicationType, Integer applicationUse, String phone, String userPortalScreenUri)`; `static EspiRegistrationMetadata from(Map<String, Object> claims, boolean requireHttps)` throws `InvalidClientMetadataException`; `Map<String, Object> toClaims()` leaves nulls out
- `RegistrationMetadataDao.insert(String clientId, EspiRegistrationMetadata)`, `find(String clientId): Optional<EspiRegistrationMetadata>`
- `ClientMetadataValidator.SERVER_ASSIGNED_SCOPES = Set.of("FB=34_35", "FB=36_40")`

- [ ] **Step 1: Write the failing tests**
  - Grant types: the three in any order pass; each subset, and an added fourth, → `invalid_client_metadata`.
  - Scope: one Third Party scope passes, also with either or both server-assigned scopes. Only server-assigned scopes, `FB=66_67` or `ThirdParty_Admin_Access` → refused. The converter's client always has both server-assigned scopes.
  - Each of `client_name`, `software_id`, `software_version` and `thirdPartyNotifyUri`, absent or blank → an error whose text names that field.
  - Limits (accepted at the limit, refused one above): name 200, software id 256, software version 32, description 256, phone 32, each contact 256, each URL 500, and at most 10 contacts.
  - Codes: status and type 1-4, use 1-5; `0`, `9`, `"1"` and `1.5` → refused. `"contacts": "a@example.com"` → refused. Each message names the field.
  - A URL that is relative, has no host, or is `ftp:` → refused; `http` is refused when `requireHttps`.
  - Duplicate redirect URIs and contacts are kept once, in order.
  - The DAO round-trips every field on all three databases.
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Change the V1 scripts** so that all three vendors have `client_name`, `software_id VARCHAR(256)`, `software_version`, `third_party_notify_uri`, the four link columns, `third_party_application_description`, `_status`, `_type`, `_use`, `third_party_phone`, `third_party_user_portal_screen_uri`, and a new `contacts TEXT` holding a JSON array. PostgreSQL lacks the status and phone columns today.
- [ ] **Step 4: Implement.** Reuse the validator's URI rule by extracting it into a package-visible method; do not copy it. Remove the "refused here until #251" comment and rule.
- [ ] **Step 5: Run** `mvn test -pl openespi-authserver -am` → PASS.
- [ ] **Step 6: Commit** `feat(authserver): registration checks and stores the ESPI metadata (#251)`

### Task 7: Registration in one transaction with the DC

**Files:**
- Create: `AS/registration/EspiClientRegistrationProvider.java`, `RegistrationAccessTokenIssuer.java`, `RegistrationFailureHandler.java`
- Create: `AS/backchannel/ApplicationInformationBackchannelRequest.java`, `ApplicationInformationBackchannelResponse.java`
- Modify: `AS/backchannel/DataCustodianBackchannelClient.java`, `AS/config/AuthorizationServerConfig.java:253-300`, `application.yml`
- Test: `EspiClientRegistrationProviderTest`, `DataCustodianBackchannelClientTest` (exists), `OAuth2DynamicClientRegistrationIntegrationTest` (exists)

**Interfaces — Produces:**
- `DataCustodianBackchannelClient.registerApplication(ApplicationInformationBackchannelRequest): ApplicationInformationBackchannelResponse`, with Task 3's wire format and fixtures
- `RegistrationAccessTokenIssuer.issue(RegisteredClient): OAuth2Authorization` — saved, `client_credentials`, principal name = client id, authorized scopes `{FB=36_40}`. Generate the token with the existing `OAuth2TokenGenerator` bean, and set the `AuthorizationServerContext` from `AuthorizationServerSettings`, because this filter chain does not set one. Store the claims metadata exactly as Spring's client credentials provider does.
- `EspiClientRegistrationProvider implements AuthenticationProvider`. After the DC answers, it saves the `resourceURI` claim on the registration token's authorization; Task 9 reads it there.
- `ClientInformation.of(RegisteredClient, EspiRegistrationMetadata, String issuer, String resourceUri): Map<String, Object>` (new file in `AS/registration/`): every member of the RFC 7591 response except `client_secret` and `registration_access_token`, which each caller adds
- Setting `espi.authserver.registration.return-registration-access-token` (default `true`)

The provider's order of work, which its signature does not determine:

```java
OAuth2AccessToken initial = initialToken(authentication);      // null if Spring will refuse the request anyway
boolean[] claimed = {false};
try {
    return transaction.execute(status -> {
        var registered = (OAuth2ClientRegistrationAuthenticationToken) spring.authenticate(authentication);
        claimed[0] = true;                                     // only now is the single-use claim ours to release
        return recordAndRespond(registered);                   // metadata row, token unless withheld, DC call, response
    });
} catch (RuntimeException e) {                                 // a failed commit included
    if (claimed[0]) {
        singleUseRegistry.release(initial);                    // after the rollback
    }
    throw e instanceof OAuth2AuthenticationException oauth ? oauth : serverError(e);
}
```

- [ ] **Step 1: Write the failing unit tests**
  - A DC failure → `server_error` and the claim released. Spring's provider refusing → the claim **not** released. A commit failure (a `TransactionException`) → `server_error` and the claim released.
  - The `DataCustodianBackchannelException` text appears in no error and in no log line above DEBUG.
  - The back-channel client sends exactly the request fixture and reads the response fixture; a blank `application_information_uri` is a failure.
- [ ] **Step 2: Write the failing integration tests**, with the DC client as a `@MockitoBean`:
  - 201 with every registered value, `Énergie Montréal` included; the three grant types; the requested scope plus both assigned ones; `client_secret_expires_at` 0; `registration_client_uri` = `{issuer}/oauth2/register/{client_id}`; `resourceURI` = the DC's URI; and a `registration_access_token` that introspects active with `sub` = `client_id`, scope `FB=36_40` and 6 hours to live. An unknown member `x_test` is neither refused nor echoed.
  - Setting `false`: no `registration_access_token` member, and the DC request has no `registration`.
  - DC failure: 503 `{"error":"server_error", …}`, no client row, no `FB=36_40` authorization; then **the same initial token registers with 201**.
  - Two concurrent registrations with one initial token: one 201, one 401, one client row.
  - An invalid redirect URI is still 400 `invalid_redirect_uri`.
- [ ] **Step 3: Run them** → FAIL.
- [ ] **Step 4: Implement** and wire: one shared `OAuth2TokenSingleUseRegistry`, given to Spring's provider with `setTokenSingleUseRegistry`. `RegistrationFailureHandler` sends `server_error` as 503 and `invalid_token` as 401, and leaves everything else as Spring's filter answers it.
- [ ] **Step 5: Correct the javadoc** at `AuthorizationServerConfig.java:264-265` and `:302-317`.
- [ ] **Step 6: Run** `mvn test -pl openespi-authserver -am` → PASS.
- [ ] **Step 7: Commit** `feat(authserver): registration records the Third Party at the DC and returns a registration access token (#251)`

### Task 8: Renewal through `FB=36_40`

**Files:**
- Create: `AS/registration/RegistrationTokenRenewal.java`, `AS/backchannel/RegistrationTokenBackchannelRequest.java`
- Modify: `AS/service/EspiTokenResponseSuccessHandler.java`, `AS/grant/EspiGrantScopePolicy.java:287-303`, `AS/repository/RegisteredClientAdminDao.java`, `AS/backchannel/DataCustodianBackchannelClient.java`, `AS/config/AuthorizationServerConfig.java`
- Test: `RegistrationTokenRenewalTest`, `EspiTokenResponseSuccessHandlerTest`, `EspiGrantScopePolicyTest`, `RegistrationTokenRenewalIntegrationTest` (MySQL and PostgreSQL)

**Interfaces — Produces:**
- `RegistrationTokenRenewal.renew(OAuth2Authorization): Map<String, Object>` → `resourceURI` and `authorizationURI`; throws `OAuth2AuthenticationException(server_error)`. It also saves both as claims on the new token's authorization, in the same transaction
- `DataCustodianBackchannelClient.replaceRegistrationToken(RegistrationTokenBackchannelRequest): ApplicationInformationBackchannelResponse`
- `RegisteredClientAdminDao.authorizationExists(String id): boolean`, `deleteOtherRegistrationTokens(String registeredClientId, String keepAuthorizationId): int` (grant type `client_credentials` and `authorized_scopes` = `FB=36_40` only)

- [ ] **Step 1: Write the failing tests**
  - Policy: `FB=36_40` with `ThirdParty_Admin_Access` → `invalid_scope`; alone → accepted.
  - Success: the response has both URIs; the old token introspects inactive, the new one active; the client's `FB=34_35` token and its customer grants still work.
  - DC failure (refusal, timeout, the 404 for an unknown client): `server_error`, the new authorization is gone, the old token is still active. If removing the new one fails too, `server_error` all the same and one ERROR line with the authorization id only.
  - **Overlap:** save two new authorizations before either renewal runs, then run both on two threads. One succeeds, one gets `server_error`, and the one active `FB=36_40` token equals the last token the DC mock accepted.
  - Withheld at registration (Task 7's setting), then `FB=36_40`: the client gets its first token.
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement `renew`.** In one `TransactionTemplate` call, in this order: `lockByClientId` as the **first** statement (on MySQL an earlier read would fix the snapshot before the lock is held), `authorizationExists` for its own id, the DC call, `deleteOtherRegistrationTokens`. On any failure other than "own authorization already gone", remove the own authorization in a new transaction after the rollback. The grant key is `UUID.randomUUID().toString()`, as in `GrantBackchannelTokenCustomizer`.
- [ ] **Step 4: Call it** from the handler when the authorization's scopes are exactly `{FB=36_40}`, before the response is written.
- [ ] **Step 5: Run** `mvn test -pl openespi-authserver -am` → PASS.
- [ ] **Step 6: Commit** `feat(authserver): FB=36_40 replaces the registration access token at the AS and the DC (#251)`

### Task 9: Reading the registration at the AS, and documents

**Files:**
- Create: `AS/registration/ClientConfigurationController.java`
- Modify: `AS/config/AuthorizationServerConfig.java` (chain `@Order(0)`)
- Modify: `openespi-authserver/docs/INTEGRATION_GUIDE.md`, `docs/API_DOCUMENTATION.md`, `docs/LOCAL_TESTING.md`, `CLAUDE.md` ("OAuth2 Security")
- Test: `ClientConfigurationIntegrationTest`

**Interfaces — Consumes:** `RegistrationMetadataDao.find`, `ClientInformation.of`, and the `resourceURI` claim Tasks 7 and 8 save. **Produces:** `GET /oauth2/register/{client_id}`

- [ ] **Step 1: Write the failing tests**
  - Own client: 200 JSON, `Cache-Control: no-store`, equal to the registration response except that `client_secret` is absent; `registration_access_token` equals the presented token.
  - Another existing id and an unknown id → the same 403. A `client.create`, `FB=34_35` or customer token → 403.
  - No token, an expired token, a token replaced by a renewal, a suspended client → 401 with a Bearer challenge.
  - `PUT` and `DELETE` with a valid token → 405.
- [ ] **Step 2: Run them** → FAIL.
- [ ] **Step 3: Implement.** Widen the chain's `securityMatcher` and CSRF exemption to `/oauth2/register` and `/oauth2/register/*`. Take `resourceURI` from the presented token's claim.
- [ ] **Step 4: Update the documents.** `LOCAL_TESTING.md` gets the whole path with commands: get the initial token, register, read both URLs, renew, read again. The integration guide names the required fields and says that the Third Party finds its ApplicationInformation from `resourceURI`.
- [ ] **Step 5: Run** `mvn test` for all modules → PASS.
- [ ] **Step 6: Walk through `LOCAL_TESTING.md`** with the AS and DC running on the `local` profile. Expected: 201; 200 JSON; 200 XML with the real secrets; after renewal the old token gets 401 at both URLs.
- [ ] **Step 7: Commit** `feat(authserver): RFC 7592 read of a client registration (#251)`, then open Part B's PR.
