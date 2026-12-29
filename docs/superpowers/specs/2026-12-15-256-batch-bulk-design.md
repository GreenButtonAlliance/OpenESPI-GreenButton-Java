# #256: ESPI `Batch/Bulk` on the Data Custodian

**Issue:** #256
**Date:** 2026-12-15
**Status:** approved (PR #426, 2026-12-28); implemented on `feature/256-batch-bulk-api`. Owner decisions: a customer is in a Bulk only when their
Authorization grants FB_35 (2026-12-15); build on the `Batch/Subscription` feed builder (2026-12-15); a
token reads only the Bulk ids in its own URIs (2026-12-15).

## Intent

Since #202 every Third Party client access token carries a Bulk URI:
`resourceURI = {dc}/espi/1_1/resource/Batch/Bulk/{energy Bulk Subscription id}` and, for `FB=66_67` /
`FB=34_35_66_67`, `customerResourceURI = .../Batch/Bulk/{Retail Customer Bulk Subscription id}`. Nothing
serves those URIs yet, and a Bulk token reads nothing (fail closed, `datacustodian-api.md`). #256 lets the
Third Party fetch, with one call and its client access token, the energy usage data of every customer who
agreed to bulk transfer: one Atom feed instead of one `Batch/Subscription` call per customer.

## Goals

1. `GET /espi/1_1/resource/Batch/Bulk/{bulkId}` returns one Atom feed of the energy usage data of the
   calling Third Party's customers who granted FB_35.
2. Only the Third Party's client access token (and the DataCustodian admin) may call it, and only for a Bulk
   id of its own.
3. Each customer's part of the feed is exactly what that customer's own token would get from
   `Batch/Subscription`: their UsagePoints, commodity and summary Function Blocks, and HistoryLength.

## Non-goals

- **Retail Customer Bulk content** (FB_67, `customerResourceURI`): needs the customer resources, #313. Until
  then a Retail Customer Bulk id returns an empty feed (200), not 404, so the Third Party's URI is valid.
  Its membership rule (FB_67) is defined here, under "Membership", so #313 adds only the content.
- **Paging.** ESPI never pages (owner rule). The issue's "add paging or size limits" is dropped: size is
  bounded by the `published-*` / `updated-*` range (with the 24-hour default) and later by REQ.21.6.2.7
  chunking (#293). No `max-results` / `start-index` on this endpoint.
- **Streaming the response:** the feed is built in memory like `Batch/Subscription`; #293 covers large feeds.
- **Bulk notifications** (a BatchList carrying the Bulk URI, `NotificationServiceImpl`): follow-up
  issue #427 (see "Calls made").
- **`BR={bulkId}` in customer scopes:** not used (#202). Membership is by FB_35, not by a Bulk id in the
  customer's scope.
- **#251** (registration access token): not needed by this change; the dependency in the issue is removed.

## Anti-goals

- A Bulk must never hold a customer who did not grant FB_35, a revoked or expired grant, or another Third
  Party's customer.
- A customer's part must never exceed what their own grant releases (no `Grants.all()` for a Third Party).
- A Bulk token must still read nothing else: no root resource, no `Batch/Subscription`, no XPath feed.
- No second copy of the per-customer trimming rules.

## Approaches considered

| Approach | Trade-off | Decision |
|---|---|---|
| **1. Reuse `SubscriptionFeedAssembler` per customer Subscription, merge into one feed** | Reuses the reviewed trimming rules (UsagePoints by commodity FB, summaries by FB, HistoryLength, range); least new security-sensitive code; whole feed in memory | **Chosen by the owner** |
| 2. A new descriptor on the E1 `ResourceEngine` | The engine serves one resource type per collection; a Bulk mixes six, so it needs its own trimming: a second copy of the rules | Rejected |
| 3. Store Bulk membership (UsagePoints on the Bulk Subscription) | Must be kept in step on every grant and revoke, and a new Bulk Subscription exists per token; can go stale and release data after a revoke | Rejected |

## Design

### Request and access

- **URL:** `GET /espi/1_1/resource/Batch/Bulk/{bulkId}`, `application/atom+xml` only, with the same four
  REQ.21.6.2.8 range parameters, validation (UTC `...Z`, 400 when a `-min` is after its `-max`) and 24-hour
  default as `Batch/Subscription`. Nothing is served below a Bulk id.
- **`SecurityConfiguration`:** a `Batch/Bulk` rule before the usage-data rule's `Batch/**`:
  `GET {RESOURCE}/Batch/Bulk/*` → `adminOrClientAccessToken` (the existing rule used for `Authorization`);
  `{RESOURCE}/Batch/Bulk/**` deeper → admin. A customer access token (FB authorities), the registration
  access token (`FB=36_40`) and `ThirdParty_Admin_Access` alone are 403.
- **The token's own Bulk ids only (owner decision, 2026-12-15):** `{bulkId}` must equal the Bulk id of the
  calling token's introspected `resourceURI` or `customerResourceURI` (`EspiBatchUri.bulkId`), read through
  `ScopeResolver` like a customer token's `Batch/Subscription` id. Otherwise 404. So an `FB=66_67` token can
  never read an energy Bulk, and an older token's Bulk id stops working with that token. The ids come from
  the trusted introspection response; what they grant is then checked in the DC's own database:
- **Ownership (in the controller, through one service method):**
  - `{bulkId}` must be a Bulk Subscription: a `subscriptions` row with no RetailCustomer. The kind is not
    stored; it is recognised from the id derivation: `{bulkId}` equals
    `CustodianIdGenerator.subscriptionId(authorization id, BULK)` (energy Bulk) or `(..., CUSTOMER_BULK)`
    (Retail Customer Bulk). A row matching neither is 404. #202's provisioning always sets the Bulk
    Subscription's Authorization and ApplicationInformation; a row missing either is 404.
  - Its Authorization is a client access token Authorization (`grant_type` `client_credentials`) that is
    active (`isActive()`: ACTIVE and not expired) and whose `applicationInformation.clientId` equals the
    token's `client_id` (`AdminCaller.clientId`).
  - Anything else (no such id, a customer Subscription id, another Third Party's Bulk, a revoked or
    expired client Authorization) is **404**, with no hint which (as `AuthorizationController` does for a
    foreign Authorization).
  - The DataCustodian admin is not bound to a token URI: it passes for any Bulk id that passes the
    ownership checks above (a Bulk Subscription of an active client Authorization), and gets the admin
    view of that Third Party's customers (see "Membership").

### Membership

For an energy Bulk, the customer Authorizations that:
- belong to the same `ApplicationInformation` as the Bulk's Authorization;
- have a RetailCustomer (customer grants only; client token Authorizations are excluded);
- are active (`isActive()`; PENDING, REVOKED, EXPIRED and lapsed ACTIVE are out);
- grant **FB_35**, decided by parsing the stored scope with openespi-common's `EspiScope` /
  `FunctionBlock`, never by a substring match (`FB=135` must not match);

and, for each, its energy Subscription (id `subscriptionId(authorization id, ENERGY)`). A grant
with FB_35 but no usage Subscription (no FB_4 and commodity FB) contributes nothing.

A repository query selects the candidates by application and status; the FB_35 and expiry checks are done
in Java on the parsed scope, so the rule lives in one place and is unit-tested.

**Fail closed on a missing expiry (owner, 2026-12-28).** A grant with no stored expiry is left out of every
view. The back-channel does not carry one yet (#415), and a revocation or expiry at the AS does not reach the
DC (#429), so without it the DC cannot tell a grant that has ended from a live one. Until #415, real Bulks are
empty.

**Every grant is standalone (owner, 2026-12-29, #430).** A customer may hold several grants for one Third
Party (for example one per premise). A later grant, broader or narrower, does not replace, narrow or otherwise
affect an earlier one: each is a member on its own, trimmed by its own scope, until it is revoked or expires.
There is no "newest grant wins" rule; a customer narrows access by revoking the earlier grant.

For a Retail Customer Bulk, the same rule with **FB_67** in place of FB_35: the customer Authorizations of
the same `ApplicationInformation` that have a RetailCustomer, are active, and grant FB_67 (parsed, never a
substring match: `FB=167` must not match), and, for each, its customer Subscription (id
`subscriptionId(authorization id, CUSTOMER)`). A grant with FB_67 but no FB_51 has no customer Subscription
and contributes nothing. The two Bulks are independent: a grant with FB_35 only is in the energy Bulk only,
one with FB_67 only is in the Retail Customer Bulk only. Which customer resources each member contributes
(FB_51 and the PII FBs 54-62, through `ResourceFbPolicy`) is #313's; #256 defines the membership, and the
Retail Customer Bulk feed stays empty until #313 fills it.

**The DataCustodian admin (owner decision, 2026-12-28)** gets every active grant of the Bulk's Third Party,
with or without FB_35 / FB_67: for an energy Bulk, every active customer Authorization of that
`ApplicationInformation` with an energy Subscription; for a Retail Customer Bulk, every one with a customer
Subscription (empty until #313). Bulk consent is not checked for the admin, the view stays one Third
Party's, and each customer's own Function Blocks still trim their part (as "Feed assembly"). Each customer's
part also carries that grant's `Authorization` entry, so the admin sees which Third Party holds it and with
what scope; the Third Party's own feed has no Authorization entries.

FB_35 and FB_67 reach the stored scope like any other customer Function Block: the Third Party requests them, the
customer may keep or remove each on the per-FB consent screen (#211 narrowing), and the stored `FB=...`
string holds what was granted. No seed has an FB_35 or FB_67 customer today; tests build their own fixtures.

### Feed assembly

- **`SubscriptionFeedAssembler`** gains an entry point that builds the entries of several Subscriptions,
  each with its own `Reader`, into one list, keeping the shared "once in the feed" sets (ReadingType,
  LocalTimeParameters) across customers. `build(...)` for `Batch/Subscription` keeps its behaviour.
- **Per-customer `Reader`:** `SubscriptionAccess` gains a factory for a Reader from a stored Authorization
  and its Subscription (the existing private `Reader(subscription, grants, now)` constructor already scopes
  rows by the Subscription's UsagePoints; nothing from the token is needed), with `Grants` computed from the **stored scope string**. Today `grants(...)` reads
  the token (`Authentication`); the scope-to-`Grants` logic is extracted so both the token path and the
  stored-scope path use it (commodity FBs → service kinds, summary FBs via `ResourceFbPolicy`,
  HistoryLength). An unparsable stored scope excludes that customer (logged at WARN with the Authorization
  id only), never `Grants.all()`.
- **Links:** each entry's `related` links name only what that customer's Reader may read, as today.
- **Admin feed only:** each customer's part starts with that grant's `Authorization` entry, built as
  `GET Authorization/{id}` builds it (the ESPI Authorization resource: its scope, status and URIs). The Third
  Party is the Bulk's own, the same for every part; the Authorization resource has no link to its
  ApplicationInformation.
- **Feed:** `usageExportService.buildFeedOf(feedHref, "Bulk", "Green Button Bulk Feed", entries)`; the feed
  self link is the request URL with its query, so the feed id is v5 of it, as `Batch/Subscription`.
- **Order:** customers by Authorization id, then each Subscription's entries in today's order. Empty
  membership → an empty feed (200).
- **One entry per id across the whole feed** (builder's call settled here): if two customers' Subscriptions
  share a UsagePoint (and so its MeterReadings, IntervalBlocks and summaries), each resource appears once, the
  first time it is reached; a duplicate `atom:id` would be invalid. The first customer's Reader decides its
  links.
- **Range:** the range (and the 24-hour default) applies to every customer's part of the one request. Feed
  size is bounded by the range and the number of FB_35 customers; a cap or chunking is #293.

### Docs

- `datacustodian-api.md`: `Batch/Bulk` implemented (energy; Retail Customer Bulk empty until #313),
  membership rule, access rule; the "a Bulk token reads nothing" line is updated.
- `contracts/README.md` unchanged (the token URIs do not change).
- The issue body: dependencies corrected (#251 removed), paging replaced by the no-paging rule.

## Security

- Security-sensitive (what a Third Party token can read across customers): first review `/code-review high`.
- The fail-closed rules from #202 stay: `ScopeResolver` still resolves a Bulk URI to `denied()`, and
  `SubscriptionAccess.reader(Authentication)` still refuses a client token. `Batch/Bulk` is the only path a
  client token reads usage data, through the per-customer Readers above.
- No `partyId`, customer name or secret in logs or errors; 404 bodies carry nothing.

## Tests

- **Access:** client token, own energy Bulk → 200; the same Third Party's Bulk id from another (older) token
  → 404; an `FB=66_67` token asking for an energy Bulk id → 404; another Third Party's Bulk id → 404; a customer
  Subscription id → 404; unknown id → 404; revoked or expired client Authorization → 404; customer access
  token → 403; registration access token (`FB=36_40`) → 403; DataCustodian admin → 200; a path below the
  Bulk id → 403 for the client token.
- **Membership:** grants with FB_35 are in; without FB_35 out; `FB=135`-style lookalike out (if the parser
  admits it); REVOKED, EXPIRED, PENDING and lapsed ACTIVE out; another Third Party's customers out; a
  client token Authorization never treated as a customer.
- **Trimming per customer:** customer A (electricity, HistoryLength 1 day) and customer B (gas, summaries)
  in one Bulk: each gets only their own UsagePoints, summaries and history; a shared ReadingType appears
  once; links name only readable resources.
- **Range:** the four parameters and the 24-hour default behave as on `Batch/Subscription`; bad values 400.
- **Retail Customer Bulk id** → 200, empty feed.
- **Admin view:** the DataCustodian admin on a Third Party's energy Bulk gets every active grant of that
  Third Party with an energy Subscription, one without FB_35 included, each preceded by its Authorization
  entry, and no other Third Party's customers; the Third Party's own feed for the same Bulk has only the
  FB_35 grants and no Authorization entries.
- **Unparsable stored scope:** that customer is left out, the rest of the feed is returned, and one WARN
  line names only the Authorization id.
- **Schema:** the feed validates with `EspiXmlSchemaValidator`.
- **Fail-closed regressions:** a client token still gets 403 on `Batch/Subscription/{id}` and the root
  usage resources.
- Repository query on H2, MySQL and PostgreSQL (Testcontainers in WSL).

## Calls made in this design (for the owner to check)

1. (Decided by the owner, 2026-12-15: a token reads only the Bulk ids in its own URIs; see "Request and
   access". Recorded here because the first draft proposed any of the Third Party's active Bulk ids.)
2. (Decided by the owner, 2026-12-28.) Unknown, foreign, customer-Subscription and inactive Bulk ids are
   all **404**, not 403.
3. (Decided by the owner, 2026-12-28; the first draft gave the admin the Third Party's own view.) The
   DataCustodian admin gets every active grant of the Bulk's Third Party, with or without FB_35 / FB_67,
   each with its Authorization entry; see "Membership".
4. (Decided by the owner, 2026-12-28.) A Retail Customer Bulk id returns an **empty 200 feed** until #313.
5. (Decided by the owner, 2026-12-28.) Bulk notifications are a **follow-up issue** (#427), not part of #256: a
   notification is a BatchList entry sent to the Third Party, a separate path from serving the Bulk feed.
6. (Decided by the owner, 2026-12-28.) An unparsable stored customer scope drops that customer from the
   Bulk (WARN log with the Authorization id), rather than failing the whole feed.

## Left to the builder

- Class and method names; whether the membership query lives on `AuthorizationRepository` or
  `SubscriptionRepository`.
- The OpenAPI annotations, mirroring `UsageSubscriptionController`.
