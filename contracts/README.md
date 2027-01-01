# Cross-service wire contracts (AS ↔ DC, DC → TP)

Canonical examples of the HTTP wire formats exchanged between the OpenESPI services:
the **Authorization Server ↔ Data Custodian** token/introspection format (JSON) and the
**Data Custodian → Third Party** notification format (XML). These files are the
**single source of truth** both services bind to in their own tests — a lightweight,
framework-free consumer-driven contract suited to standalone Spring Boot services
(deployed independently on EC2), **not** a Spring Cloud microservice mesh.

## How the contract is enforced (no Spring Cloud, no Pact broker)

For each contract, two tests bind to the same file here:

- **Producer test** asserts the service's *actual* output matches this file.
- **Consumer test** asserts the service correctly *parses* this file.

If either side's wire format drifts from the file, that side's test fails. The fixture
is reviewed in PRs, so a deliberate wire change is a visible diff to this directory plus
a coordinated update on both sides.

What these contracts cover: the **wire format** (field names, types, the ESPI scope
grammar). What they deliberately do NOT cover: TLS, ingress, CORS, timeouts — those are
EC2 deployment concerns, not wire-format concerns.

## Contracts

The token-response / introspection wire format is defined by the **ESPI 4.0 standard** itself
(NAESB REQ.21 — its own example shows `"resourceURI":".../resource/Batch/Subscription/{id}"`,
`"scope":"FB=...;..."`, no `*_id` fields, `customerResourceURI` may be `""`). These fixtures
reproduce that standard shape for the two grant types:

| File | Grant type | `resourceURI` / `customerResourceURI` form |
|------|------------|--------------------------------------------|
| `token-response-subscription.json` | Authorization Code (Subscription) | `Batch/Subscription/{id}` / `Batch/RetailCustomer/{rc}` |
| `token-response-bulk.json` | Client Credentials (Bulk) | `Batch/Bulk/{bulkId}` / `Batch/Bulk/{bulkRcId}` |

- **Producer** (AS token endpoint / introspection, fed by DC `SubscriptionProvisioningServiceImpl`
  via `EspiBatchUri`) must emit these URI forms and only the three `*URI` fields.
- **Consumer** (DC `ResourceValidationFilter` / `EspiScopeOpaqueTokenIntrospector`) parses ids back
  out of the URIs via the same `EspiBatchUri`, and the `FB=...` scope via `EspiScope`.

UUIDs/ids/tokens in the fixtures are illustrative; the contract is the **shape** — field names,
the `Batch/{Subscription|Bulk|RetailCustomer}` URI forms, and the ESPI `FB=...` scope grammar.

### AS → DC back-channel subscription provisioning (JSON)

At token-mint time the Authorization Server calls the Data Custodian to provision the
Authorization + Subscription(s) the customer approved on the DC-hosted Authorization Screen
(`POST {dc}/internal/backchannel/v1/subscriptions`, `201 Created` on success). This is an
**implementation** contract (not part of the ESPI standard). The introspection / token-response
contract above (#160) is the ESPI-standard companion; together they are "#150".

| File | Direction | Bound by |
|------|-----------|----------|
| `backchannel-subscription-request.json` | AS → DC request | AS consumer / DC provider |
| `backchannel-subscription-response.json` | DC → AS `201` response | AS consumer / DC provider |

- Request fields: `correlation_id`, `client_id`, `granted_scope` (ESPI `FB=...` grammar),
  `retail_customer_id`, `selected_usage_point_ids`. `retail_customer_id` is a JSON string holding
  the RetailCustomer's lowercase UUID v5 id (#368); a number is refused with 400.
- Response fields: `authorization_id`, `resource_subscription_id`, `customer_subscription_id`,
  `resource_uri`, `authorization_uri`, `customer_resource_uri`. The three `*_uri` fields are the
  canonical `Batch/...` / `Authorization/...` forms built by `EspiBatchUri`; the AS surfaces these
  (not the internal `*_id` fields) in the ESPI token/introspection body.
- **Provider** (DC `SubscriptionProvisioningController` / `SubscriptionProvisioningServiceImpl`) —
  `BackchannelWireContractTest` asserts DC consumes the request shape and produces the response
  shape (URIs via `EspiBatchUri`, scope via `EspiScope`).
- **Consumer** (AS `DataCustodianBackchannelClient`) — `DataCustodianBackchannelClientTest` asserts
  the client emits the request fixture and parses the response fixture.

> The AS keeps its own copy of these record DTOs (`BackchannelRequest`/`BackchannelResponse`) — the
> Authorization Server does not depend on `openespi-common`. The shared fixtures are what keep the
> two independent DTO copies in sync.

### AS → DC back-channel client authorization (JSON)

When a Third Party obtains a client access token (`client_credentials`), the Authorization Server
calls the Data Custodian to record the Authorization (no RetailCustomer) and its Bulk
Subscription(s) (`POST {dc}/internal/backchannel/v1/client-authorizations`, HTTP Basic,
`201 Created` on success; #202). An implementation contract, not part of the ESPI standard.

| File | Direction | Bound by |
|------|-----------|----------|
| `backchannel-client-authorization-request.json` | AS → DC request | AS consumer / DC provider |
| `backchannel-client-authorization-response.json` | DC → AS `201` response | AS consumer / DC provider |

- Request fields: `grant_key`, `client_id`, `scope` (one of `FB=34_35`, `FB=66_67`,
  `FB=34_35_66_67`), `expires_at` (ISO-8601 instant).
- Response fields: `authorization_id`, `authorization_uri`, `resource_uri` (null when the scope has
  no energy Bulk), `customer_resource_uri` (null when it has no Retail Customer Bulk). A URI the
  scope does not need is written as `null`, not left out.
- **Provider** (DC `ClientAuthorizationProvisioningController`) — `BackchannelWireContractTest`.
- **Consumer** (AS `DataCustodianBackchannelClient`) — `DataCustodianBackchannelClientTest`.

### AS → DC back-channel Third Party registration (JSON)

When a Third Party registers, the Authorization Server calls the Data Custodian to record its
ApplicationInformation and, unless the AS withholds it, its registration access token
(`POST {dc}/internal/backchannel/v1/application-information`, HTTP Basic, `201 Created` on success;
#251). When the AS later issues that client a new registration access token, it calls
`POST {dc}/internal/backchannel/v1/registration-tokens`: the DC stores the new token, revokes the
former one's Authorization and creates the new one. An implementation contract, not part of the ESPI
standard.

| File | Direction | Bound by |
|------|-----------|----------|
| `backchannel-application-information-request.json` | AS → DC request | AS consumer / DC provider |
| `backchannel-registration-token-request.json` | AS → DC request | AS consumer / DC provider |
| `backchannel-application-information-response.json` | DC → AS `201` response of both | AS consumer / DC provider |

- Registration request, required: `client_id`, `client_secret`, `client_id_issued_at` (epoch seconds),
  `client_name`, `redirect_uris`, `grant_types`, `scopes`, `software_id`, `software_version`,
  `third_party_notify_uri`. Optional: `client_uri`, `logo_uri`, `tos_uri`, `policy_uri`, `contacts`,
  `third_party_application_description`, `third_party_application_status`,
  `third_party_application_type`, `third_party_application_use` (these three JSON integers),
  `third_party_phone`, `third_party_user_portal_screen_uri`, `registration`. A URI has at most
  1024 characters, a secret or token 512; the other lengths are those of espi.xsd.
  `third_party_notify_uri`, to which the DC sends requests, must be an absolute `http` or `https` URI
  with a host, no userinfo and no fragment.
- `registration`: `grant_key` (the AS's key of this token, new for every token, at most 64 characters),
  `access_token`, `expires_at` (ISO-8601 instant). The token request has the same three and `client_id`.
- Response fields: `application_information_uri`, and `authorization_uri`, which is left out (not `null`)
  when the registration carried no token.
- Refusals are fixed text: `400` for a malformed request, a `grant_key` already used or an `expires_at`
  not in the future; `409` for a `client_id` already recorded (nothing is changed) or a `grant_key` bound by
  a concurrent request; `404` (`not_found`) for the token of a client the DC does not know.
- **Provider** (DC `ApplicationRegistrationController`) — `BackchannelWireContractTest`.
- **Consumer** (AS `DataCustodianBackchannelClient`) — `DataCustodianBackchannelClientTest`. The AS sends
  both messages (#251): `application-information` from `POST /oauth2/register`, and `registration-tokens`
  when `FB=36_40` issues a new token.

### AS → DC back-channel token refreshed (JSON)

Each refresh of a customer grant tells the Data Custodian the expiry of the new access token
(`POST {dc}/internal/backchannel/v1/authorizations/token-refreshed`, HTTP Basic, `204 No Content`
on success; #415). A `404` means the DC no longer has the grant: the AS answers the refresh with
`invalid_grant`. Any other failure is `server_error`. An implementation contract, not part of the
ESPI standard.

| File | Direction | Bound by |
|------|-----------|----------|
| `backchannel-token-refreshed-request.json` | AS → DC request | AS consumer / DC provider |

- Request fields: `correlation_id` (the grant's, from which the DC derived its Authorization id),
  `expires_at` (ISO-8601 instant: the new access token's expiry, already capped at the term end).
- **Consumer** (AS `DataCustodianBackchannelClient#tokenRefreshed`) — `DataCustodianBackchannelClientTest`.
- **Provider** (DC `TokenRefreshedController`) — `BackchannelWireContractTest`.

The DC stores a customer grant it provisions as PENDING, never live: the AS can still refuse the
token after provisioning. Once the AS has saved the grant's first token, it tells the DC
(`POST {dc}/internal/backchannel/v1/authorizations/token-issued`, HTTP Basic, `204 No Content`
on success; #415), which makes the grant ACTIVE. A `404` means the DC has no PENDING or ACTIVE
grant for it (revoked meanwhile). The AS sends exactly one `token-issued` per code exchange, with no
retry. Any failure (a `4xx`, a `5xx`, a timeout, a connection never made, a success status other
than `204`) is refuse-and-revoke: the AS removes the authorization, queues a `revoked` message
(reason `exchange_refused`) so an activation the call may have made is undone, and answers the
exchange `server_error` ("The Data Custodian could not activate the grant"). A customer grant
therefore never keeps a token the DC did not activate. A customer grant needs a client registered
for `refresh_token`: otherwise `unauthorized_client`, at the authorization request (error redirect)
and at the code exchange. An implementation contract, not part of the ESPI standard.

| File | Direction | Bound by |
|------|-----------|----------|
| `backchannel-token-issued-request.json` | AS → DC request | AS consumer / DC provider |

- Request field: `correlation_id` (the grant's).
- **Consumer** (AS `DataCustodianBackchannelClient#tokenIssued`) — `DataCustodianBackchannelClientTest`.
- **Provider** (DC `TokenRefreshedController`) — `BackchannelWireContractTest`.

When the AS ends a customer grant (#429), it tells the DC
(`POST {dc}/internal/backchannel/v1/authorizations/revoked`, HTTP Basic, `204 No Content`), which
makes the ACTIVE or PENDING grant REVOKED. It is idempotent: a grant already REVOKED or EXPIRED
answers `204`. A `404` (one fixed body) means the DC has no such customer grant (unknown
correlation id, or a client Authorization); a malformed request is a fixed `400`. Only the DC's own
fixed 404 body counts as "grant ended"; a proxy's 404 is retried. An implementation contract, not
part of the ESPI standard.

| File | Direction | Bound by |
|------|-----------|----------|
| `backchannel-revoked-request.json` | AS → DC request | AS consumer / DC provider |

- Request field: `correlation_id` (the grant's).
- **Consumer** (AS `DataCustodianBackchannelClient#revoked`, sent by `GrantRevocationSender`) —
  `DataCustodianBackchannelClientTest`.
- **Provider** (DC `TokenRefreshedController`) — `BackchannelWireContractTest`.

The AS queues the message in the same transaction that ends the grant (outbox table
`dc_grant_revocation`, one row per correlation id, with the reason: `refresh_token_revoked`,
`admin_token_revoked`, `client_tokens_revoked`, `client_deleted`, `exchange_refused` or
`refresh_refused`), and sends it after commit. A retry job leases each
due row (claim, push `next_attempt_at` out by `backoff-max`, commit), calls the DC with no
transaction held, then deletes the row on `204` or the DC's fixed 404, or reschedules it with a
doubling backoff. Two AS nodes never send the same row at once; delivery is at-least-once, which the
idempotent endpoint allows. A row still unsent after `give-up-after` gets `failed_at`, is logged
at ERROR once and kept, and is retried at `backoff-max`. What ends a grant at the AS:
- a save that invalidates a still-valid stored refresh token: the Third Party's revocation at
  `/oauth2/revoke`, or a replayed authorization code (`refresh_token_revoked`);
- an administrator's revocation of one token, which removes the authorization (`admin_token_revoked`);
- an administrator's revoke-all of a client's tokens, or the deletion of the client, which delete its
  authorizations in bulk (`client_tokens_revoked`, `client_deleted`);
- a code exchange the DC could not activate (`exchange_refused`);
- a refresh the DC refused with its own 404: the AS authorization is removed and the Third Party gets
  `invalid_grant` (`refresh_refused`).

Out of scope for #429: term expiry, the portal revoke, client status suspended/revoked/locked
(#345), client tokens, and Bulk notifications (#427). A customer grant without a refresh token created before this change is not
reported to the DC.

### DC → TP notification (BatchList, XML)

When new/updated data is available, the Data Custodian POSTs an ESPI `BatchList` document to
the Third Party's registered `thirdPartyNotifyUri` (`POST {tpBase}/espi/1_1/Notification`,
`Content-Type: application/atom+xml`, `200 OK` on success). The body lists the canonical
`Batch/...` resource URIs the TP should fetch back.

| File | Endpoint | Content-Type |
|------|----------|--------------|
| `notification-batchlist.xml` | `POST {tpBase}/espi/1_1/Notification` | `application/atom+xml` |

- **Producer** (DC `NotificationServiceImpl`) builds the resource URI via `EspiBatchUri`
  (`Batch/Subscription/{id}?published-min=…&published-max=…`) and serializes the `BatchListDto`
  through `BatchListXmlCodec` — the single canonical BatchList wire codec. `NotificationSender` POSTs it, once: only a
  2xx answer counts as delivered, a redirect is not followed, and an internal address is refused unless the utility
  listed its network (#456).
- **Consumer** (TP `NotificationController`) parses the document through the same
  `BatchListXmlCodec` and parses ids out of each resource URI via `EspiBatchUri`.

The wire type is the JAXB-annotated `BatchListDto` (root `<BatchList xmlns="http://naesb.org/espi">`,
repeating `<resources>` elements), never the JPA entity — per the project's JAXB/JPA separation rule.
