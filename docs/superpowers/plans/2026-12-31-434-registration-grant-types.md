# #434 Registration Grant Types Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The AS registers no client that holds customer grants without `refresh_token`, no public client, and none that must send PKCE.

**Architecture:** Both rules live in `ClientMetadataValidator`, which self-registration and the admin API already share. The admin controller and DTO lose their public-client and `require_proof_key` code.

**Tech Stack:** Java 25, Spring Boot 4.2, Spring Security 7.2 (Authorization Server), JUnit 6, AssertJ.

**Spec:** `docs/superpowers/specs/2026-12-31-434-registration-grant-types-design.md`

## Global Constraints

- Module `openespi-authserver` only. Edit files with the Edit tool, not sed or awk.
- PKCE stays accepted and enforced when sent (#274): do not touch `web/delegate/`.
- Self-registration keeps refusing `client_credentials` (#251).
- One AssertJ chain per asserted object. Commit subjects end in `(#434)`.
- Docker-backed tests run in WSL.

## Review Focus

1. Self-registration without `grant_types`: 400, not a client that can never start a customer grant (Task 1).
2. `none` next to `client_secret_basic`: 400, not a client that may authenticate without its secret (Task 2).
3. `require_proof_key: false`, harmless in old scripts: 400 naming the field, not ignored (Task 2).
4. An admin `client_credentials`-only client: still created without `refresh_token` (Task 1).
5. A client with a secret that sends a `code_challenge`: still works. Pinned already by `AuthCodeFlowOrchestrationIntegrationTest`; run it (Task 3).

Paths below are relative to `openespi-authserver/`; `…` is `java/org/greenbuttonalliance/espi/authserver`.

---

### Task 1: `authorization_code` requires `refresh_token`

**Files:**
- Modify: `src/main/…/service/ClientMetadataValidator.java`, `src/main/…/config/AuthorizationServerConfig.java` (Javadoc of `espiRegistrationValidator`), `src/main/…/grant/RefreshTokenRequiredPolicy.java` (Javadoc)
- Modify: `DEPLOYMENT_GUIDE.md`, `docs/INTEGRATION_GUIDE.md`, `docs/OAUTH2_CLIENT_MANAGEMENT_API.md`, `docs/openapi.yaml`
- Test: `src/test/…/service/ClientMetadataValidatorTest.java`, `src/test/…/controller/OAuth2ClientManagementControllerTest.java`, `src/test/…/integration/OAuth2DynamicClientRegistrationIntegrationTest.java`

**Interfaces:** no signature changes. `validate(ClientMetadata, Policy)` throws `InvalidClientMetadataException` with `INVALID_CLIENT_METADATA`.

- [ ] **Step 1: Write the failing tests**

In `ClientMetadataValidatorTest`:

```java
@ParameterizedTest(name = "{0}")
@EnumSource(Policy.class)
@DisplayName("#434: an authorization_code client without refresh_token is refused, by both policies")
void authorizationCodeNeedsRefreshToken(Policy policy) {
	ClientMetadata metadata = new ClientMetadata(List.of("authorization_code"), List.of("client_secret_basic"),
			List.of(REDIRECT_URI), List.of(), List.of(CUSTOMER_SCOPE), List.of("code"));
	refused(() -> anyScheme.validate(metadata, policy), ClientMetadataValidator.INVALID_CLIENT_METADATA,
			"refresh_token");
}
```

In `OAuth2ClientManagementControllerTest`, add this row to `createAppliesTheSharedRules`:

```java
"{\"client_name\":\"TP\",\"redirect_uris\":[\"https://tp.example/cb\"],\"grant_types\":[\"authorization_code\"],\"scopes\":[\"FB=4_5_15\"]}|refresh_token",
```

and this test, which passes already and pins rule 4:

```java
@Test
@DisplayName("#434: an update cannot change grant_types, so it cannot take refresh_token from a client with grants")
void updateCannotChangeGrantTypes() throws Exception {
	assertThat(update("{\"grant_types\":[\"authorization_code\"]}")).returns(400, Result::status)
			.extracting(Result::body, STRING).contains("grant_types");
	verify(clients, never()).save(any());
}
```

In `OAuth2DynamicClientRegistrationIntegrationTest.nonEspiMetadataIsRejected`, add the cases `"authorization_code without refresh_token"` (replace the two grants with `"authorization_code"`) and `"grant_types left out"` (remove the whole `grant_types` line).

- [ ] **Step 2: Run them; the new validator and create cases fail**

Run: `mvn test -pl openespi-authserver -am -Dtest='ClientMetadataValidatorTest,OAuth2ClientManagementControllerTest' -Dsurefire.failIfNoSpecifiedTests=false`

- [ ] **Step 3: Implement**

In `validate`, after the unsupported-grant loop, refuse `authorization_code` without `refresh_token` with exactly: `grant_types with authorization_code must include refresh_token: a customer grant lasts its term only through its refresh token`. In `validateSelfRegistration`, require exactly the two grants, with the message `grant_types must be authorization_code and refresh_token`.

- [ ] **Step 4: Correct the existing tests that used `authorization_code` alone**

In `absentListsAreRefusedByTheirRule`, `postLogoutRedirectUriFollowsTheSameRule` and `selfRegistrationIsNarrower`, add `"refresh_token"` so each still fails for the reason it names. Assertions stay as they are.

- [ ] **Step 5: Update Javadoc and docs**

- Class Javadoc of the validator, and `espiRegistrationValidator`: both grants are required.
- `RefreshTokenRequiredPolicy`: registration enforces the rule since #434; this class is the backstop.
- `DEPLOYMENT_GUIDE.md` policy table: `authorization_code` and `refresh_token`, both required and stated explicitly.
- The other three docs: one sentence with the rule where grant types are described.

- [ ] **Step 6: Run the Step 2 command again; all pass. Commit**

`feat(authserver): registration requires refresh_token with authorization_code (#434)`

### Task 2: no public clients, no `require_proof_key`

**Files:**
- Modify: `src/main/…/service/ClientMetadataValidator.java`, `src/main/…/controller/OAuth2ClientManagementController.java`, `src/main/…/dto/ClientManagementDTOs.java`
- Modify: `README.md`, `docs/README.md`, `docs/API_DOCUMENTATION.md`, `docs/INTEGRATION_GUIDE.md`, `docs/OAUTH2_CLIENT_MANAGEMENT_API.md`, `docs/openapi.yaml`
- Delete: `src/test/…/controller/OAuth2ClientManagementControllerProofKeyTest.java`
- Test: the two unit test classes of Task 1, `ClientManagementOpenApiTest`, `src/test/…/integration/AdminEndpointAuthorizationIntegrationTest.java`

**Interfaces:** `AUTHENTICATION_METHODS` becomes `{client_secret_basic, client_secret_post}`. Removed: `requiresProofKey`, `isPublicOnly`, `CreateClientRequest.requireProofKey` with its accessors.

- [ ] **Step 1: Write the failing tests**

- `ClientMetadataValidatorTest`: add `"none"` to `unknownAuthenticationMethodIsRefused`; delete `publicClientCannotUseClientCredentials`.
- `OAuth2ClientManagementControllerTest`: add `"none"` to `unsupportedAuthenticationMethodIsRefused` (which pairs it with `client_secret_basic`). Delete `publicClientGetsNoSecret` and `publicClientCannotUseClientCredentials`. In `recordedAuthenticationMethodPrefersTheSecretMethod` keep only the row with two secret methods. Add:

```java
@Test
@DisplayName("#434: a public client (authentication method none) is refused: ESPI has none")
void publicClientIsRefused() throws Exception {
	assertThat(create("""
			{"client_name":"Public TP","authentication_methods":["none"],
			 "redirect_uris":["https://tp.example/cb"]}
			""")).returns(400, Result::status)
			.extracting(Result::body, STRING).contains("invalid_request").contains("none");
	verify(clients, never()).save(any());
}

@ParameterizedTest(name = "{0}")
@ValueSource(strings = {"true", "false"})
@DisplayName("#434: create refuses require_proof_key: ESPI does not require PKCE")
void createRefusesRequireProofKey(String value) throws Exception {
	assertThat(create("""
			{"client_name":"TP","redirect_uris":["https://tp.example/cb"],"require_proof_key":%s}
			""".formatted(value))).returns(400, Result::status)
			.extracting(Result::body, STRING).contains("require_proof_key");
	verify(clients, never()).save(any());
}
```

- `confidentialClientGetsASecret`: also assert the saved client's `isRequireProofKey()` is `false`, in the same chain.

- [ ] **Step 2: Run them; the new cases fail** (Task 1's command, plus `ClientManagementOpenApiTest`)

- [ ] **Step 3: Implement**

Validator: drop `NONE` from `AUTHENTICATION_METHODS` and delete the `publicOnly` check; the unsupported-method message covers it. Controller: delete the two helpers, always generate a secret, set `.requireProofKey(false)` explicitly (Spring Security 7 defaults to `true`), and make `recordedAuthenticationMethod` the first method in name order. DTO: delete the field and correct the comments on `authentication_methods` and `client_secret`.

- [ ] **Step 4: Update docs and the integration test**

- `openapi.yaml`: remove `none` from both `authentication_methods` enums, the `require_proof_key` property and the public-client wording.
- Other docs: remove `require_proof_key` from the examples, and `none` and public clients from the text. `README.md`'s PKCE section keeps "accepted, not required", without the public-client exception. State once, there, that ESPI has no public clients and that #447 tracks them.
- `AdminEndpointAuthorizationIntegrationTest`: remove the `require_proof_key` line from the POST body.

- [ ] **Step 5: Run the Step 2 command; all pass. Commit**

`feat(authserver): the admin client API refuses public clients and never requires PKCE (#434)`

### Task 3: Verify and open the PR

- [ ] **Step 1:** Run the module's full suite in WSL, Docker-backed tests included: `mvn verify -pl openespi-authserver -am`. Expected: no failures, and no Docker test skipped.
- [ ] **Step 2:** `grep -rniE "public client|require_proof_key|\"none\"" openespi-authserver --include=*.java --include=*.md --include=*.yaml`, `target/` excluded. Expected: only the refusal rule, its tests and the #447 pointer, plus test data that builds clients directly.
- [ ] **Step 3:** Open the PR, `feat(authserver): registration requires refresh_token and refuses public clients (#434)`, closing #434 and carrying the spec's "do not re-raise" rulings. Then run `/code-review high <PR>`, since this is OAuth client registration.
