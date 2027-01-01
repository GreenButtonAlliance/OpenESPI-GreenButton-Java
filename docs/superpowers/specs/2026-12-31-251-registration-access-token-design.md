# #251 Third Party registration, registration access token and ApplicationInformation — design

Status: approved by the owner, 2026-12-31. Issue: #251 (step 1). Step 2 gets its own issue, filed on approval.

## 1. Intent

A Third Party registers once at the Authorization Server (AS) and can then use the Data Custodian (DC): it gets its
three kinds of token, and it can read its registration with a **registration access token**. Today none of this works for
a self-registered Third Party:

- no `registration_access_token` is issued, at registration or through `FB=36_40`;
- registration creates no ApplicationInformation at the DC (only the local sample data does), and the DC refuses to
  provision any token for a `client_id` it does not know;
- the DC opens ApplicationInformation to `ThirdParty_Admin_Access`, which REQ.21 does not allow.

**Goals:** registration complies with RFC 7591; management of a registration complies with RFC 7592; the DC's
ApplicationInformation complies with REQ.21 and validates against `espi.xsd`.

**Non-goals:** open registration (#356); the Third Party application's side (#252, #400); TLS 1.3 (#298); `PUT` /
`DELETE` on the DC's ApplicationInformation (still deferred, #166); software statements (RFC 7591 lets a server ignore
them); showing `client_uri`, `logo_uri`, `tos_uri` and `policy_uri` on the DC's consent screen (an RFC 7591 SHOULD:
follow-up issue).

**It has failed if** a client can sign in at the AS that the DC does not know, a Third Party can see another's record, or
a client secret or registration access token is stored in plaintext at the DC or written to a log.

## 2. What the standards say (checked 2026-12-31)

- **RFC 7592 is not referenced** in REQ.21 v4.0, v4.1 or `espi.xsd`. REQ.21 does describe `registration_client_uri` as
  the "ClientConfigurationURL", "used by a registered client to manage registration information": the same idea.
- **REQ.21 v4.1 Appendix B-1, step 6** lists the required registration data: client name, redirect URL,
  `client_secret_basic`, scope, grant types (only `authorization_code`, `client_credentials`, `refresh_token`), response
  type `code`, notify URL, software ID, software version.
- **`espi.xsd`** requires `client_secret` and `registration_access_token` in ApplicationInformation, and at least two
  `grant_types`. `redirect_uri`, `contacts`, `scope` and `grant_types` repeat.
- **RFC 7591:** unknown metadata MUST be ignored; the response MUST return all registered metadata, including what the
  server assigned; extra response members are allowed; a server MAY refuse a request that lacks what it needs.
- **REQ.21 v4.1 marks FB_36 ("Third Party Dynamic Registration") deprecated** but still defines the registration token's
  scope `FB_36_40`. `FunctionBlock.DEPRECATED_IDS` already holds 36, so the issue's item "add `FB_36`" needs no change.

## 3. Owner decisions

| # | Decision (2026-12-31 unless dated) |
|---|---|
| D1 | ApplicationInformation holds the **real** client secret and registration access token, encrypted at the DC. The DC refuses to start without an encryption key outside the dev profiles. |
| D2 | A registration access token has an Authorization at the DC and **no Subscription**. Its `resourceURI` is the ApplicationInformation URL. This narrows the 2026-12-05 ruling on #251. |
| D3 | Whether registration returns the token is a setting, **on by default** (setting: 2026-11-30). |
| D4 | The token lives **6 hours**, however it was obtained. |
| D5 | A new token **replaces** the old one: revoked at the AS, its Authorization `REVOKED` at the DC. The "grants are standalone" ruling covers customer grants only. |
| D6 | Only the Third Party, with its own registration access token, sees the real secrets. The DC admin sees masked values. |
| D7 | Registration is **one AS transaction** around the client, the token and the DC call. |
| D8 | A registration without a required field is refused with 400 `invalid_client_metadata` naming the field. |
| D9 | **Two URLs, one format each:** the AS answers JSON (RFC 7591 and 7592), the DC answers Atom XML (REQ.21). |
| D10 | `registration_client_uri` is the AS URL in the AS's JSON and the ApplicationInformation URL in the DC's XML. The registration response and the `FB=36_40` token response also carry `resourceURI`, the ApplicationInformation URL. |
| D11 | Two steps: #251 registers, reads and renews; a new issue adds `PUT` and `DELETE` at the AS. |
| D12 | `dataCustodianId` comes from a **new required setting**, `espi.datacustodian.id`. |

## 4. Approaches considered

| Choice | Options | Chosen |
|---|---|---|
| Registration when the DC call fails | **1.** One AS transaction. **2.** Commit, call the DC, delete the client on failure. **3.** Queue the DC call | **1.** The Third Party can simply retry. 2 spends the single-use token on every DC hiccup, and a crash leaves a client the DC does not know. 3 answers before the URL exists and queues a readable secret |
| Who serves the registration | **A.** The DC, both formats on one URL. **B.** The AS alone. **C.** Both, one format each | **C** (owner's model). No DC-to-AS call, and ESPI resources stay Atom only |
| Secrets in the XML | Real values, or a placeholder | **Real** (D1) |
| `dataCustodianId` | A new required setting, or reuse `espi.ids.custodian-domain` | **New setting** (D12). Reuse ties a published label to the value every ESPI id is derived from, and a domain can exceed the schema's 64 characters |
| How the AS issues the token | Extend the RFC 7591 flow, or bring back OIDC registration | **Extend** (2026-11-14, spike `spike/251-registration-access-token`) |

Cost accepted with approach 1: the AS holds a database connection during the DC call. Registration is rare, and the
back-channel client already has a 5 s connect and a 10 s read timeout.

## 5. Interfaces

| | Authorization Server | Data Custodian |
|---|---|---|
| URLs | `POST /oauth2/register`; `/oauth2/register/{client_id}` | `/espi/1_1/resource/ApplicationInformation`; `/{applicationInformationId}` |
| Format | JSON | Atom XML |
| Step 1 | `POST`, `GET` | `GET` (the feed holds only the caller's entry) |
| Step 2 | `PUT`, `DELETE` | no change |
| Opened by | the initial access token (`client.create`) for `POST`; the registration access token otherwise | the registration access token, or `DataCustodian_Admin_Access` |

### 5.1 `POST /oauth2/register`

**Required** (400 `invalid_client_metadata` naming the field; `invalid_redirect_uri` for a bad redirect URI):
`client_name`, `redirect_uris`, `grant_types`, `scope`, `software_id`, `software_version`, `thirdPartyNotifyUri`.
`token_endpoint_auth_method` and `response_types` may be left out: RFC 7591's defaults are the only values allowed.

**Optional:** `client_uri`, `logo_uri`, `tos_uri`, `policy_uri`, `contacts`, `thirdPartyApplicationDescription`,
`thirdPartyApplicationStatus`, `thirdPartyApplicationType`, `thirdPartyApplicationUse`, `thirdPartyPhone`,
`thirdPartyUserPortalScreenURI`. The extension names are `espi.xsd`'s element names.

Rules:
- `grant_types` must be exactly `authorization_code`, `refresh_token` and `client_credentials`, in any order. This
  replaces #434's "refuse `client_credentials`".
- `scope` must hold at least one allowed customer scope (`ClientMetadataValidator.THIRD_PARTY_SCOPES`). The AS adds
  `FB=34_35` and `FB=36_40`. A request that already names those two is accepted, because RFC 7592 makes a client send
  back what it was given. Any other scope is refused.
- Lengths and code lists follow `espi.xsd` (for example `client_name` 256 but 200 at the AS, so 200; `software_version`
  32). URLs follow the redirect URI rule: absolute, `http` or `https`, with a host, `https` only where
  `espi.security.require-https-redirect-uris` is set. The DC sends requests to `thirdPartyNotifyUri`, so this check
  matters; in token mode the DC operator has also vetted the Third Party.
- `thirdPartyApplicationStatus`, `thirdPartyApplicationType` and `thirdPartyApplicationUse` are JSON integers, in requests
  and responses. Only the codes `espi.xsd` lists are accepted, although its types would also allow any other UInt16.
- Unknown members are ignored: no error, not stored, not echoed.

**Response 201:** every registered value, the assigned grants and scopes, `client_id`, `client_secret`,
`client_id_issued_at`, `client_secret_expires_at` (0), `registration_client_uri`
(`{issuer}/oauth2/register/{client_id}`), `resourceURI`, and `registration_access_token` unless withheld.

**DC failure:** 503 with `{"error":"server_error"}` and a fixed description. RFC 7591 defines no code for this. The DC's
status and body go to DEBUG only.

### 5.2 `GET /oauth2/register/{client_id}` (RFC 7592 §2.1)

- 200 with the client information response. It repeats the presented token as `registration_access_token` and **omits
  `client_secret`**: the AS keeps only a hash, and RFC 7591 makes the member optional. The Third Party can read the
  secret in its ApplicationInformation.
- 401 with a Bearer challenge for a missing, expired or revoked token, or a client that no longer exists or is not
  active. 403 for another client's id, whether or not it exists, and for a token of any other kind.
- `PUT` and `DELETE` answer 405 until step 2.

### 5.3 `FB=36_40` at the token endpoint

The usual token response plus `resourceURI` (the ApplicationInformation URL) and `authorizationURI`. A client the DC has
no ApplicationInformation for gets `server_error` and no token.

### 5.4 The DC's ApplicationInformation

| Caller | Feed | Entry |
|---|---|---|
| Registration access token | its own entry, real secrets | its own: 200, real secrets. Any other id: 404 |
| `DataCustodian_Admin_Access` | all entries, masked secrets | any entry, masked secrets |
| `FB=34_35` and the other client access tokens, `ThirdParty_Admin_Access`, customer tokens | 403 | 403 |

The registration access token gets 403 on every other ESPI resource. `ThirdParty_Admin_Access` keeps its one other use,
the Third Party's actuator.

## 6. Authorization Server

### 6.1 Registration

A provider of our own wraps Spring's `OAuth2ClientRegistrationAuthenticationProvider`. In one transaction it:

1. calls Spring's provider, which saves the client and spends the initial token; its result still has the readable secret;
2. stores the extra metadata (6.3);
3. unless the setting withholds it, creates the registration access token: an opaque client_credentials
   `OAuth2Authorization` for the new client with scope `FB=36_40`, the same as the token endpoint would issue;
4. calls the DC (7.1), which returns the ApplicationInformation URL;
5. builds the response.

Any failure rolls all of it back.

**The spent-token mark.** Spring 7.2 also records the initial token as claimed in an in-memory
`OAuth2TokenSingleUseRegistry`, which a rollback does not undo, so a retry would get 401 for five minutes. We give
Spring's provider a registry we hold, and release the claim after the rollback. Release it **only when Spring's provider
returned normally**: if it refused the request because another request holds the claim, releasing would let the token be
used twice. A failed commit counts as a failure.

Accepted: if the DC saved its record but the answer was lost, the DC keeps a record for a client that does not exist.
Nobody can get a token for it. If the AS committed but its response was lost, the Third Party never sees its secret; the
operator deletes the client and issues a new initial token.

### 6.2 Renewal through `FB=36_40`

The DC needs the token's value, which does not exist yet when `GrantBackchannelTokenCustomizer` runs. So the work is in
`EspiTokenResponseSuccessHandler`, after Spring saved the token, in one transaction that **first locks the client's row**
(`RegisteredClientAdminDao.lockByClientId`), so that two renewals of one client run one after the other:

1. check that this request's own new authorization still exists; if not, answer `server_error` (see below);
2. call the DC (7.2), which stores the new token and revokes the old Authorization;
3. remove the client's other `FB=36_40` authorizations at the AS;
4. add `resourceURI` and `authorizationURI` to the response.

**Overlapping renewals.** Spring saves each new authorization before the handler runs, so two requests can both have one
stored before either takes the lock. The first to take the lock wins: its step 3 removes the other's new authorization,
and the other request then fails at step 1. The Third Party has one working token, the one the DC stores, and the request
that failed can simply be repeated. Without step 1 each request would remove the other's token.

**DC failure.** The new authorization, which Spring committed earlier, is removed in a transaction of its own and the
client gets `server_error`; the old token keeps working. If that removal also fails, it is logged by id, as #429 does.

**Lost answer (accepted).** If the DC committed but the AS saw a failure (a timeout, or its own commit failed), the AS
discards the new token while the DC already stores it and has revoked the old Authorization. The old token still opens
both URLs, because the DC decides access from introspection and the `client_id`, not from the Authorization's status.
Until the next successful renewal, the XML shows a token that does not work. No compensation is built for this.

**Cost accepted.** A renewal waits for the client's row while an earlier renewal of the same client calls the DC, and
holds a database connection meanwhile.

### 6.3 Storage and settings

- The extra metadata goes in the existing `espi_application_info` table, which already has most of the columns. The
  vendor scripts are edited in place (nothing is released) and must agree on the columns used here. Its
  `registration_access_token` column stays unused: the AS keeps tokens only in `oauth2_authorization`.
- `espi.authserver.registration.return-registration-access-token`, default `true`.
- `EspiGrantScopePolicy` already allows `FB=36_40` for client_credentials only; no change.

## 7. Data Custodian

Both endpoints are on the existing back-channel (HTTP Basic). Their DTOs mask the secret and token in `toString()`, and
errors follow #384: fixed texts, no request value echoed. New contract fixtures in `contracts/` are bound by a test on
each side.

### 7.1 `POST /internal/backchannel/v1/application-information`

- Request: the client's registered metadata, `client_secret`, and, unless withheld, a `registration` object with
  `grant_key` (random per token, as #202 does), `access_token` and `expires_at`.
- The DC creates the ApplicationInformation with id `applicationInformationId(clientId)` and fills what belongs to it:
  `dataCustodianId` (7.6), status `2` (Production: token mode registers only vetted Third Parties), AS endpoints, resource
  endpoint, Bulk URI, and `registration_client_uri` (its own URL, D10).
- With a `registration` object it also creates the Authorization: id `authorizationId(grant_key)`, client_credentials,
  scope `FB=36_40`, ACTIVE, no RetailCustomer, no Subscription, `resourceURI` = the ApplicationInformation URL,
  `authorizationURI` = its own.
- 201 with `application_information_uri` and, when there is one, `authorization_uri`. A `client_id` already recorded is
  409 and changes nothing.

### 7.2 `POST /internal/backchannel/v1/registration-tokens`

- Request: `client_id`, `grant_key`, `access_token`, `expires_at`. In one transaction, with the ApplicationInformation
  row locked: store the new token, set the client's other ACTIVE `FB=36_40` Authorizations to `REVOKED`, create the new
  one. Response as 7.1. An unknown client gets the fixed 404.

### 7.3 Access

- `EspiScopeOpaqueTokenIntrospector` maps the exact scope `FB=36_40` on a token whose `sub` is its `client_id` to one
  authority, `ESPI_REGISTRATION_ACCESS_TOKEN`, and to no `FB_` authority. On any other token it grants nothing.
- The URL rule and both `@PreAuthorize` rules on ApplicationInformation accept that authority or
  `DataCustodian_Admin_Access`. `AdminCaller` keeps the row check. The stored Authorization's status is not consulted (6.2).
- `Authorization/**` stays with the client access token. The registration token's Authorization is listed there like any
  other of the Third Party's.

### 7.4 Encryption and masking

- At startup, outside the dev profiles, the DC refuses a missing or published `espi.field.encryption.key`, or one that is
  not 32 bytes of Base64 (`ConfiguredSecretGuard` plus the format check). The dev value is committed in the dev profile
  files only and added to the published list.
- With a key set, `FieldEncryptionConverter` fails instead of storing plaintext when encryption fails.
- The Third Party application uses the same converter and has no key setting: follow-up issue, not changed here.
- For the DC admin, both elements hold the fixed text `[PROTECTED]`, also when no token exists yet (withheld), so the XML
  stays valid.

### 7.5 Schema-valid XML

Today the export leaves out `scope` and `grant_types`, and stores one `redirect_uri` and one `contacts` value. Redirect
URIs and contacts become collection tables like the scopes one, in the V1 migration in place, and all four are exported
as repeated elements. Everything that reads the single `redirectUri` is updated, sample data included.

### 7.6 `espi.datacustodian.id`

The identifier the utility publishes as `dataCustodianId` (environment variable `ESPI_DATACUSTODIAN_ID`). Outside the dev
profiles the DC refuses to start without it. In every profile it must be 2 to 64 characters with no surrounding
whitespace. It is not a secret. The dev profile files hold `data_custodian`, the value the sample data uses today, and the
sample data reads the setting. It has no default in the base `application.yml` and no part in deriving any ESPI id.

### 7.7 Local setup

`application-dev-postgresql.yml` names the AS as `http://localhost:8080`, but the AS runs on 9999. The
ApplicationInformation's AS endpoints come from that setting, so it is corrected here. The local walkthrough registers a
new client; the seeded `third_party` client has no `FB=36_40` scope and is not changed.

## 8. Step 2 (new issue): `PUT` and `DELETE /oauth2/register/{client_id}`

- **`PUT`** (RFC 7592 §2.2) replaces the metadata, checked by the same rules as registration. `client_id` must match; a
  `client_secret`, if sent, must match the stored hash; the four server-owned members are refused. One AS transaction
  under the client's row lock, with a DC call that updates the ApplicationInformation.
- **`DELETE`** (§2.3) answers 204 and removes the client through `RegisteredClientAdminDao.deleteByClientId`, which
  already queues the revocation of every customer grant (#429). The DC marks the ApplicationInformation `4` (Revoked) and
  revokes its client and registration Authorizations; it does not delete the row, because its Authorizations cascade
  from it.
- **The admin client API's** update, status change and delete keep the DC in step through the same calls.

## 9. Known differences from the standards

| Difference | Why |
|---|---|
| The token expires after 6 hours; RFC 7592 says SHOULD NOT | Its reason is a client locked out for good. Here `FB=36_40` always gives a new one, and the token opens the client secret |
| With the token withheld, the response lacks a member RFC 7592 requires | A DC's policy choice (D3). The default complies |
| RFC 7592 says the server MUST support TLS 1.2; we allow TLS 1.3 only | Owner ruling, 2026-11-20 (#298) |
| `registration_client_uri` in the XML is not the value the AS returned, as REQ.21 describes it | The two standards put it in different places (D10) |

## 10. Tests

**AS**
- Registration returns every registered value, both URLs and a token that introspects as active; unknown members ignored.
- Each missing required field is a 400 naming it. Grant types other than the three are refused.
- With the token withheld: no token in the response, and `FB=36_40` then gets one.
- DC failure (refusal, timeout, rollback at commit): 503, no client, no token stored, and **the same initial token then
  registers successfully**. Two concurrent registrations with one initial token create one client.
- `GET`: own client 200 without the secret; another id 403; an expired or replaced token 401; other token kinds 403.
- Renewal: the old token stops working; a DC failure leaves the old one working; of two
  concurrent renewals one succeeds and one gets `server_error`, leaving one active token, the one the DC stores. After a
  lost DC answer the old token still works and the next renewal repairs the XML.
- No log line holds a secret or a token.

**DC**
- Each row of the table in 5.4, plus the registration token refused on every other resource.
- The exported entry validates with `EspiXmlSchemaValidator`, with several redirect URIs and contacts, and with a masked
  or withheld token.
- The database columns hold ciphertext on H2, MySQL and PostgreSQL. Startup fails without a valid key outside the dev
  profiles.
- Startup fails without `espi.datacustodian.id` outside the dev profiles, and with an invalid one in any profile.
- After registration, an `FB=34_35` token can be provisioned for the new client.

**Both:** the contract fixtures. `docs/LOCAL_TESTING.md` gets the full path: register, read both URLs, renew.

## 11. Follow-ups to file on approval

1. Step 2 (section 8).
2. A client created through the admin API gets no ApplicationInformation, so it cannot use the DC. The API does not ask
   for the notify URL or software fields.
3. The Third Party application stores its tokens in plaintext when no encryption key is set.
4. The consent screen should show the client's links.

Also update #252 and #400: the Third Party finds its ApplicationInformation from `resourceURI`, not from the JSON
`registration_client_uri`; a notification still names the DC URL, which is the XML's `registration_client_uri`.

**Known gaps, ruled by the owner on 2026-12-31 while Part A was built; not part of #251:**

- Closed: #456 (PR #461) stops the DC from sending a notification to an internal address, or one that redirects to
  one. It was a known gap: the DC checked only the form of `thirdPartyNotifyUri`.
- Known gap, owned by #455 (before any deployment): a stored secret that cannot be decrypted is returned as ciphertext.

## 12. Left to the builder

Class names and package layout; how the work is split into pull requests (DC first is safe, since the AS calls it); the
collection table names; the exact texts of the fixed errors. Security-sensitive: `/code-review high`.
