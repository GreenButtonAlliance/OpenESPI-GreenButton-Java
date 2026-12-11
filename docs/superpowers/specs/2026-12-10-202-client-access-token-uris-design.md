# #202 gap 3: ESPI URIs for the client access token, with Retail Customer Bulk

**Issue:** #202 (gaps 1 and 2 were done in PR #206; this design covers gap 3 only)
**Date:** 2026-12-10
**Status:** design, awaiting owner approval. Owner decisions: the three scope strings and one `FB=` term per
request (2026-12-10); Bulk Subscriptions as rows with a nullable `retail_customer_id` (2026-12-10); GBC only,
proposed to the openADE-Task-Force (2026-12-10).

## Intent

A Third Party's client access token (`client_credentials`) is the only token the Data Custodian's ESPI
Authorization and Bulk APIs accept. Today the Authorization Server issues it with no ESPI URIs: no DC
Authorization or Subscription exists for it, so the Third Party cannot find its Bulk data or its own
Authorization resource. The owner's rulings:

- Every client access token gets a **new** DC Authorization and Bulk Subscription(s) (2026-12-05, #202).
- The token response carries `authorizationURI`, `resourceURI` (energy usage Bulk) and, when the scope
  includes Retail Customer Bulk, `customerResourceURI` (Retail Customer Bulk) (2026-11-12, #202).
- **Retail Customer Bulk** is added to the client access token (2026-12-10), through one scope string per
  request, so that a Third Party always gets **one** client access token. Many utilities support only one
  such token per Third Party, and the ESPI `scope` parameter carries only one `FB=` term per request.

## The three client access token scopes (owner decision, 2026-12-10)

`FB=34_35` pairs the deprecated SFTP energy Bulk FB (34) with REST energy Bulk (35). Retail Customer Bulk
has the same pair: FB_66 (SFTP, deprecated) and FB_67 (REST). FB_34 and FB_66 can never appear in a customer
scope (`EspiGrantScopePolicy.CUSTOMER_DATA_FUNCTION_BLOCKS`), so each string is an unambiguous marker.

| `client_credentials` scope | DC Bulk Subscriptions | Token response / introspection |
|---|---|---|
| `FB=34_35` (unchanged) | energy (`SubscriptionKind.BULK`) | `authorizationURI`, `resourceURI` |
| `FB=66_67` | Retail Customer (`SubscriptionKind.CUSTOMER_BULK`, new) | `authorizationURI`, `customerResourceURI` |
| `FB=34_35_66_67` | both | all three |

- `resourceURI` = `{dc}/espi/1_1/resource/Batch/Bulk/{energy Bulk Subscription id}`;
  `customerResourceURI` = `{dc}/espi/1_1/resource/Batch/Bulk/{Retail Customer Bulk Subscription id}`;
  `authorizationURI` = `{dc}/espi/1_1/resource/Authorization/{Authorization id}`.
- `FB=66_67` alone carries no `resourceURI`. This follows the existing rule for a customer grant with FB_51
  and no usage FBs, which also has none (`SubscriptionProvisioningServiceImpl`).
- **Exactly one `FB=` term per request** (owner rule). A `client_credentials` request with two
  (`FB=34_35 FB=66_67`) is refused with `invalid_scope`.
- **Exact strings only.** Spring Authorization Server compares requested scopes to the client's registered
  scopes as exact strings, so `FB=35_34` cannot match a registration of `FB=34_35`; only the three spellings
  above are recognised. Any other `FB=` term under `client_credentials` is refused with `invalid_scope`.
- A Third Party may request only the strings in its registration (Spring Authorization Server's own check).
- `ThirdParty_Admin_Access` and the other non-`FB=` administrative scopes keep working as today and get no
  ESPI URIs.

## Goals

1. The AS provisions a DC Authorization and Bulk Subscription(s) for every client access token, through the
   back-channel, and writes the URIs as token claims (token response and introspection), like the
   authorization_code path does.
2. `EspiGrantScopePolicy` accepts the three scopes and enforces one `FB=` term per `client_credentials`
   request.
3. The DC stores a customer-less Authorization for the token, with ids from `CustodianIdGenerator`.
4. `ScopeResolver` stops treating a Bulk `resourceURI` as unfiltered admin access (see Security).
5. Seeds and docs list the three scopes; the Retail Customer Bulk extension is proposed to the
   openADE-Task-Force.

## Non-goals

- **The `Batch/Bulk/{id}` endpoint and what a Bulk token may read:** #256. Until then a Bulk token reads no
  usage or customer data (fail closed).
- **Registration access tokens** (`FB=36_40`), which the 2026-12-05 ruling also covers: #251, which reuses
  this back-channel call.
- **`BR={bulkId}`** in the scope: not used. The Bulk id is the Bulk Subscription's id, new per token.
- **The TP requesting the new scopes:** the TP keeps requesting `FB=34_35`. It already stores and shows
  `authorizationURI`, `resourceURI` (null-safe) and `customerResourceURI` from a client access token
  (`EspiAuthorizationOAuth2AuthorizedClientService`). Making the TP's requested scope configurable is a
  follow-up issue.
- **Cleanup of DC Authorizations for expired client tokens:** with the #199 / #388 family.

## Anti-goals

- A Bulk token must never read every customer's data (today's `ScopeResolver` rule would allow it).
- No second client access token for one Third Party request.
- No random (v4) resource id: the DC derives every id with `CustodianIdGenerator`.
- No token issued without its URIs: if the DC cannot provision, the token request fails.

## Approaches considered

| Approach | Trade-off | Decision |
|---|---|---|
| **A. Three fixed strings `FB=34_35`, `FB=66_67`, `FB=34_35_66_67`** | Backward compatible (`FB=34_35` unchanged); one scope, one token; each string unambiguous because of the deprecated FB; three strings to recognise | **Chosen by the owner** |
| B. Two scopes per request (`FB=34_35 FB=66_67`) | Clear, but means two `FB=` terms in one request, which ESPI does not allow, and invites two tokens | Rejected (owner) |
| C. `FB=35`, `FB=67`, `FB=35_67` without the deprecated markers | Clean strings, but 35 and 67 are valid in customer scopes, so only the grant type tells a client token from a customer token | Rejected: ambiguous |

## Design

### Authorization Server

- **`EspiGrantScopePolicy`:** `CLIENT_ACCESS_TOKEN_SCOPES` = the three strings, in `ADMINISTRATIVE_SCOPES`.
  A check on the `client_credentials` request (where the policy is applied today) refuses more than one
  `FB=` term with `invalid_scope`. Helpers report whether a client access token scope includes energy Bulk
  (FB_35) and Retail Customer Bulk (FB_67).
- **`GrantBackchannelTokenCustomizer`:** a `CLIENT_CREDENTIALS` branch. When the granted scopes contain a
  client access token scope, it calls the new back-channel endpoint and writes the returned URIs as the
  existing claims. The URI each scope requires must be present (`resourceURI` for FB_35,
  `customerResourceURI` for FB_67, `authorizationURI` always), or the token request fails with
  `server_error`, as the FB_51 check does today.
- **Grant key.** In Spring Authorization Server 7.2 the `client_credentials` token context has no
  `OAuth2Authorization`, and the authorization's record id is assigned only after the token is generated
  (`OAuth2ClientCredentialsAuthenticationProvider`). The customizer therefore creates the token issuance's
  key itself: a new UUID per token issuance, sent to the DC as `grant_key`. It is an input to the DC's v5
  id (`authorizationId(grantKey)`), the same role the correlation id plays for authorization_code, and is
  never a resource id itself. It is not put in the token response or in any log line at INFO or above.
- **`DataCustodianBackchannelClient`:** `provisionClient(grantKey, clientId, scope, expiresAt)` posting to the new
  path, with the same authentication, timeouts and error mapping as `provision`.

### Data Custodian

- **Back-channel:** `POST /internal/backchannel/v1/client-authorizations`, authenticated like
  `/internal/backchannel/v1/subscriptions`. Request `{grant_key, client_id, scope, expires_at}`; response
  `{authorization_uri, resource_uri, customer_resource_uri}`. Refusals:
  - `scope` not one of the three strings (400);
  - unknown `client_id`: no `ApplicationInformation` (400, without echoing the value: #384);
  - `grant_key` missing, padded or over 64 characters (400, as for `correlation_id`).
- **`ClientAuthorizationProvisioningService`** (openespi-common `service/`):
  - Authorization id `authorizationId(grantKey)`; `retail_customer_id` null (the column is already
    nullable); `correlation_id` = the grant key, so its unique index makes a replay idempotent. A replay
    from the same client returns the stored URIs; from another client it is refused, as in
    `SubscriptionProvisioningServiceImpl.existingResult`.
  - Bulk Subscriptions `subscriptionId(authorization id, BULK)` and `subscriptionId(authorization id,
    CUSTOMER_BULK)` as the scope requires, with no UsagePoints and no RetailCustomer (see below).
  - The new `AuthorizationEntity` is persisted, not merged (`Persistable`), so a derived id that already
    exists fails instead of overwriting.
- **Authorization fields:** the back-channel request also carries the access token's `expires_at`, and the
  DC sets the Authorization's `expires_at` and `authorizedPeriod` from it (`status` active, `grant_type`
  `client_credentials`, `scope` the requested string). A client token's Authorizations are listed by
  `AuthorizationController` with the Third Party's customer Authorizations, as REQ.21.6.1.2.2 persists every
  client_credentials token "in the Authorization resource structure"; an expired one shows as expired by its
  `expires_at`. Deleting expired ones is with #199 / #388.
- **`EspiScopeOpaqueTokenIntrospector`:** today it recognises only the exact string `FB=34_35`. All three
  strings become one shared set in openespi-common (`common/scope/`), read by both the introspector and
  `ScopeResolver.espiScopes`. Each maps to `ESPI_CLIENT_ACCESS_TOKEN` with **no `FB_` authorities**, and
  none is ever parsed as a customer scope. The AS keeps its own copy in `EspiGrantScopePolicy` (the AS does
  not depend on openespi-common), held in step by a test on each side.
- **Bulk Subscriptions are `subscriptions` rows with no RetailCustomer (owner decision, 2026-12-10).**
  Today `subscriptions.retail_customer_id` is `CHAR(36) NOT NULL` (V1) with a foreign key added in each
  vendor V2 script, and `SubscriptionEntity.retailCustomer` is `@NotNull` with a single constructor that takes
  a customer. The change:
  - V1 is edited in place to make the column nullable (`flyway.md`: migrations are corrected in place until
    the initial release; existing local databases are dropped and recreated). The V2 foreign keys stay: a
    null value satisfies them.
  - `SubscriptionEntity`: drop `@NotNull` on `retailCustomer`; add a constructor for a Bulk Subscription
    (application and Authorization, no customer).
  - **Null-safety audit** of every reader of a Subscription's customer, each with a test using a Bulk
    Subscription. Known readers: `SubscriptionServiceImpl` (line 114, already null-safe),
    `SubscriptionAccess` (line 329, already refuses a null customer), and every repository query that joins
    or filters on `subscription.retailCustomer`, the `Batch/Subscription` feed (`UsageSubscriptionController`,
    `SubscriptionFeedAssembler`) and the BatchList notification path. A Bulk Subscription must never resolve
    to a customer's data through any of them.
  - Option (b), a derived Bulk id stored only in the Authorization's URIs, was rejected: it falls short of the
    2026-12-05 ruling (a real Bulk Subscription), and #256 / #251 would have to add the row later.
- **`SubscriptionKind.CUSTOMER_BULK`** (key `customer_bulk`). `BULK` keeps meaning energy usage Bulk; no
  `BULK` id has been created yet, so no stored id changes.
- **`ScopeResolver`:** a Bulk `resourceURI` (or `customerResourceURI`) resolves to `ResourceScope.denied()`
  instead of `unfiltered()`, with its Javadoc updated. #256 defines what a Bulk token reads.

### Security

- The change is security-sensitive (token issuance, the AS↔DC back-channel, what a Third Party token can
  reach): `/code-review high`.
- **Today's trap:** `ScopeResolver.resolve` returns `unfiltered()` for any `Batch/Bulk/...` `resourceURI`.
  Nothing calls `resolve` yet, but once client tokens carry Bulk URIs, wiring it into a controller would
  give a Third Party every customer's data. This PR makes it fail closed.
- `SubscriptionAccess` and `ScopeResolver.canReadSubscription` must give a client access token no rows and
  no `Batch/Subscription`; tests prove it with a Bulk `resourceURI`.
- The DC's `AuthorizationController` already limits a client token to its own Authorizations
  (`AdminCaller.canSee` by `client_id`); the new Authorizations carry the Third Party's `client_id`.
- **Availability:** a client access token now requires the DC to be up, as a customer token already does.
  The DC never asks the AS for a token, so there is no startup cycle.

### Seeds and docs

- Local/dev/test seeds: the TP's registered client gets the three scopes (AS `AuthorizationServerConfig`,
  dev seed migrations); the DC sample `ApplicationInformation` lists them in its scope.
- `datacustodian-api.md`: the client-authorizations back-channel and the Bulk fail-closed rule.
- **openADE-Task-Force proposal (GBC only):** the `FB=66_67` and `FB=34_35_66_67` client access token
  scopes and their token-response URIs, as a Green Button Connect extension of REQ.21.6.1.2. NAESB
  REQ.21-only DCs remain compatible through `FB=34_35`. The text is drafted here and handed to the
  openADE-Task-Force session to file; #202 links it.

## Tests

- **AS unit:** `EspiGrantScopePolicy` accepts the three strings, refuses `FB=35_34`, `FB=34_35_67`,
  `FB=66`, and two `FB=` terms; customizer branches for each scope, a DC error, and a missing required URI.
- **AS `testcontainers-it`:** a `client_credentials` request for each of the three scopes returns the
  expected URIs in the token response and in introspection; two `FB=` terms → `invalid_scope`; a scope not
  registered → `invalid_scope`; DC back-channel down → `server_error`, no token.
- **DC null-safety:** each Subscription-customer reader in the audit, given a Bulk Subscription, releases no
  customer or usage data; the `subscriptions` insert with a null customer succeeds on H2, MySQL and PostgreSQL.
- **DC:** the back-channel controller's refusals; the provisioning service (ids from `CustodianIdGenerator`,
  null customer, one or two Bulk Subscriptions, idempotent replay, foreign-client replay refused) on H2,
  MySQL and PostgreSQL; `ScopeResolver` denies a Bulk token; `SubscriptionAccess` gives it no rows.

## Calls made in this design (for the owner to check)

1. The grant key is a new UUID made by the AS customizer, because Spring Authorization Server assigns its
   own record id only after the token is generated.
2. The grant key is stored in the existing `correlation_id` column rather than a new column.
3. `SubscriptionKind.BULK` stays energy Bulk; `CUSTOMER_BULK` is added.
4. The DC checks the scope is one of the three strings and that the client has an `ApplicationInformation`;
   it does not also check the string against `ApplicationInformation.scope` (the AS already checks the
   registration).
5. The TP keeps requesting `FB=34_35`; a configurable TP scope is a follow-up issue.
6. The AS sends the token's `expires_at`; the DC sets the Authorization's expiry from it, and lists client
   token Authorizations with the customer ones.
7. The three strings are one shared set in openespi-common for the DC (introspector and `ScopeResolver`);
   none yields `FB_` authorities.

## Left to the builder

- Class and method names; where the one-`FB=`-term check hooks into the `client_credentials` flow.
- JSON field naming on the new back-channel (follow the existing `snake_case`).
- The seed migration files to edit (in place, before the initial release: `flyway.md`).
