# #415 Customer grant term and access-token expiry — design

Status: approved by the owner (2026-12-29). Issue: #415. Roadmap: #255 (next after #256).

## Intent

A customer Authorization on the Data Custodian (DC) has no stored end. The AS→DC back-channel carries no
expiry, so:

- the `espi:Authorization` export lacks the required `expires_at` and does not validate against espi.xsd;
- `Batch/Bulk` (#256) cannot tell a live grant from an ended one, so it fails closed and every real Bulk is
  empty.

This work gives every customer grant the two dates ESPI defines, kept current by the AS, so the export
validates and the Bulk releases exactly the customers whose grants are live.

## Owner decisions (2026-12-29)

1. **The grant's term is chosen by the customer on the DC consent screen.** It is ESPI's `authorizedPeriod`
   (espi.xsd: "Restricts access to requests or subscriptions within this date time interval").
2. **Access also needs an active token within that term.** Being inside the term is not enough on its own.
3. **Each refresh updates the DC** (approach A below): the AS tells the DC the new access token's expiry on every
   refresh, and the DC stores it as the Authorization's `expires_at`.
4. **Every grant is standalone** (#430): a later grant never changes an earlier one's term or expiry.

## Goals

- The consent screen asks the customer for the grant's term; the chosen term reaches the AS (signed handoff)
  and the DC (back-channel) and is stored as the DC Authorization's `authorizedPeriod` (start = consent time).
- The back-channel carries the access token's expiry at code exchange, and a new back-channel call carries
  the new expiry on every refresh. The DC stores it in `AuthorizationEntity.expiresIn` (epoch milliseconds, as
  today) and exports it as `expires_at` (epoch seconds, #412).
- The AS refuses a refresh after the term has ended, and never issues an access token whose expiry is past the
  term's end (the token's lifetime is cut to the term's end).
- `AuthorizationEntity.isActive()` (or a new method used by every reader) means: status ACTIVE, inside
  `authorizedPeriod`, and `expiresIn` not passed. `BulkAccess.members` uses it; the fail-closed rule of #256
  stays (no `expiresIn` → not a member), and a grant with no `authorizedPeriod` is not a member either.
- A customer Authorization export validates against espi.xsd (#415's "done when").

## Non-goals

- AS-side revocation reaching the DC (#429). The refresh call is built so #429 can add a revocation message on
  the same back-channel, but it is not added here.
- Enforcing the mandatory Function Blocks (#431).
- Client access token Authorizations (#202): they already carry `expires_at` and an `authorizedPeriod`.
- Changing what `Batch/Subscription` releases: the customer's own token is introspected at the AS on each request.
  The DC additionally refuses it after the term's end (below), as defence in depth.

## Anti-goals

- A customer in a Bulk whose grant is past its term, or whose latest access token has expired (the Third
  Party stopped refreshing): the Bulk must not hold them.
- A token response or refresh that succeeds while the DC did not record it. The back-channel stays the gate:
  if the DC refuses or is unreachable, the AS issues no token (as at code exchange today).
- A refresh that re-provisions: it updates the existing DC Authorization only (#202's rule stands).
- The term, the expiry or the correlation id in a log line above DEBUG together with customer data, or any
  customer data in the new call.

## Approaches considered (owner picked A)

| | Approach | Trade-off |
|---|---|---|
| **A (chosen)** | Each refresh calls the DC with the new access-token expiry | Exact `expires_at` (espi.xsd: access-token expiry); Bulk follows "an active token". One back-channel call per refresh; a refresh fails while the DC is down |
| B | Store the refresh token's expiry once, capped by the term | No extra calls, but "an active token" collapses into "inside the term" and `expires_at` exports the wrong date |
| C | The DC asks the AS at each Bulk request | Always current, covers revocation, but a new AS endpoint, N calls per Bulk, Bulk depends on the AS |

## Design

### 1. Consent screen (DC `web/authorize/`)

- A required "How long may {Third Party} access your data?" choice on `authorize-screen.html`, rendered by
  `AuthorizeScreenController` / `AuthorizeScreenService`. The list of terms is configuration
  (`espi.authorization.terms`, list of ISO-8601 durations, default 1 year; "no end" behind its own switch),
  plus "until {PreferredAuthEndDate}" when the request carries one; warnings as under "Terms".
- The chosen term is validated server-side against what the screen offered (never a free value from the
  form).

### 2. Signed handoff (openespi-handoff)

- `SignedHandoff.Return` gains `term` (`"term"`), set only when `consent` is allow: either an ISO-8601 duration,
  an absolute end (the preferred date, epoch seconds), or the explicit "no end" value. Absent and "no end" are
  different values (absent is refused on allow).
- The codec refuses an allow `Return` without a term, or with a negative duration or an end in the past. The handoff contract version `v`
  is bumped and `openespi-handoff/README.md` updated. No ESPI type enters openespi-handoff (it stays a
  duration string).

### 3. AS

- `AuthorizeContinueController` / `GrantContext` carry the term; `GrantContextEnrichingAuthorizationService`
  stores the term's start (the consent time, whole epoch seconds) and its length as authorization attributes
  (`espi.term_start` and `espi.term_duration`, decimal Strings, `GrantTerm`; duration `0` = no end, and an
  authorization without them has no term). **The AS alone converts the term to a fixed end, in UTC** (`P1M`, `P1Y` are calendar durations), and
  sends `authorized_period` as start + whole seconds; the DC never converts a term itself, so both sides
  enforce the same end. *(Builder's call, from the design check.)*
- **An AS authorization with no term** (issued before this change) is refused on refresh (`invalid_grant`): fail
  closed. Before launch every database is disposable, so existing dev grants simply end; the deploy notes say so.
  *(Builder's call, from the design check.)*
- **Code exchange** (`GrantBackchannelTokenCustomizer`, authorization_code): the access token's `exp` is
  capped at the term's end; the existing back-channel request adds `authorized_period` (start, duration) and
  `expires_at` (the access token's expiry, ISO-8601 instant, as the client-authorization request does).
- **Refresh** (refresh_token grant): if now is past the term's end, the refresh is refused (`invalid_grant`).
  Otherwise the access token's `exp` is capped at the term's end, and the AS calls the new back-channel endpoint
  with the grant's correlation id and the new expiry before the token is issued. A failure is `server_error`
  and no token (anti-goal 2). The URI claims are still copied from the previous token (#202).
- **A customer grant's refresh token lives for exactly the term, with no inactivity expiry** (owner ruling A′,
  2026-12-29; RFC 6749 §1.5, OAuth 2.1 §4.3 and §4.3.3: a refresh token obtains new access tokens when the current
  one expires, so the grant lives on while it is valid). Spring AS `TokenSettings` are per client, so this is done
  per authorization: `GrantContextEnrichingAuthorizationService.save` sets the refresh token's `expiresAt` to the
  term's end, extending it past the client's `refreshTokenTimeToLive` as well as capping it, and to `null` (never
  expires) for a no-end term (duration 0). Spring AS 7.2 accepts a null refresh-token expiry:
  `OAuth2Authorization.Token#isExpired` is false for it (the refresh provider's `isActive` check passes), and
  `JdbcOAuth2AuthorizationService` writes and reads a NULL `refresh_token_expires_at`; the AS purge job never
  deletes a row holding a token with no expiry. Value, issue time and metadata are kept. It runs on every save, so
  it holds for `reuseRefreshTokens(true)` (the kept token is already at the term's end) and for rotation (each new
  token is reset to the term). Not by a custom `OAuth2TokenGenerator` bean (owner ruling): replacing the generator
  would drop Spring's DPoP binding.

### 4. Back-channel (DC `web/internal/backchannel/`)

- `POST /internal/backchannel/v1/subscriptions` (`SubscriptionProvisionRequest`) adds required
  `authorized_period` and `expires_at`. `SubscriptionProvisioningServiceImpl` stores them
  (`authorizedPeriod`, `expiresIn` in epoch ms). **A replay with the same correlation id** (the DC committed but
  the AS never got the reply, and the Third Party retries the code exchange) must carry the same
  `authorized_period` (else refused, as today's mismatch rule); its `expires_at` is a new token's and is applied
  with "later expiry wins", as on the refresh call. *(Builder's call, from the design check.)*
- **A provisioned customer grant is PENDING until the AS has saved its first token** (owner ruling, 2026-12-29,
  after PR #433's third review round). Provisioning runs inside the access-token customizer, before steps that can
  still refuse the token (the FB_51 `customerResourceURI` check, refresh-token generation, the AS's save). Under A′
  (§5) an ACTIVE grant whose exchange then failed would be live for its whole term with no token behind it, so the
  DC stores it PENDING and `POST /internal/backchannel/v1/authorizations/token-issued` (`correlation_id`) makes it
  ACTIVE. The AS sends it from its token response handler, which Spring AS runs only after the save, and only for
  an `authorization_code` exchange of a customer grant. The update is atomic and only from PENDING, so a revoke is
  never undone; 204, or the fixed 404 when the grant is neither PENDING nor ACTIVE. If the call fails, the token
  stands (it is saved and valid) and the Third Party's reads are refused until its first refresh: the refresh call
  activates a grant still PENDING. That needs a refresh token, which every CMD-certified Third Party has (it must
  support `authorization_code`, `client_credentials` and `refresh_token`); for an authorization without one the AS
  removes it and answers `server_error` (owner ruling 1b, PR #433 round 4), but only when the DC certainly did not
  activate: a `4xx`, or a connection never made. Any other failure (a read timeout or a reset after sending, a `5xx`,
  which a proxy can answer after the DC committed, a success status other than `204`) leaves the outcome unknown: the
  AS retries the call once (activation is idempotent), and if it is still unknown keeps the token, since removing it could
  leave an ACTIVE grant with no token behind it (owner ruling, PR #433 round 5, option A). Round 6 found the rule
  still incomplete (a retry's refused connection, another 4xx, or a proxy's 404 after an unknown first call still
  removes the authorization); the owner deferred both findings to #429, whose AS→DC compensating revoke makes
  refusing an exchange safe in every case (2026-12-30; built as refuse-and-revoke, see
  `2026-12-30-429-as-side-grant-revocation-design.md`, which replaces the retry and keep-the-token rules above). PENDING grants are already outside every
  feed, Bulk and export (#412); the portal labels one PENDING inside its term (revocable) and EXPIRED outside it,
  never by its stored expiry. Aligning client registration with the CMD requirement is a follow-up issue.
- New `POST /internal/backchannel/v1/authorizations/token-refreshed` (name left to the builder) with
  `correlation_id` and `expires_at`. The DC looks the Authorization up by correlation id, requires a customer
  grant that is ACTIVE (or PENDING, which it activates first) and inside its term, and sets `expiresIn` (never earlier than the stored value: refreshes
  may race; the later expiry wins). Same HTTP Basic security as the other back-channel endpoints; fixed 400 /
  404 bodies with no hint which check failed; never logs customer data.

### 5. DC reads

- One rule for a live customer grant, `AuthorizationEntity.isLiveCustomerGrant(now)`: **ACTIVE and inside
  `authorizedPeriod`** (duration 0 = no end; no term = not live). **The access-token expiry (`expiresIn`) never
  decides it** (owner ruling A′, 2026-12-29, replacing "and `expiresIn` not passed"): per RFC 6749 §1.5 and
  OAuth 2.1 §4.3, an expired access token with a valid refresh token is still a live grant, and the refresh token
  lives for the term (§3). `expiresIn` stays informational: still stored, moved later on each refresh and exported
  as `expires_at`. The rule is used by `BulkAccess.members`, the DC's checks on a customer token
  (`SubscriptionAccess.reader`: `Batch/Subscription` and the usage resources refuse after the term's end even if
  introspection still says active; an expired access token is introspection's to refuse), the token-refreshed
  back-channel, `AuthorizationMapper`'s ESPI status code (a customer grant exports Active when live, else Revoked)
  and the portal's status labels (`AuthorizationStatusLabel`: ACTIVE when live, EXPIRED outside the term, never
  EXPIRED between refreshes). A client access token's Authorization keeps the #412 expiry rule.
- `AuthorizationMapper` exports `expires_at` from `expiresIn` (already, #412) and `authorizedPeriod`.

### 6. Data

- `AuthorizationEntity` already has `authorizedPeriod` (embedded `DateTimeInterval`) and `expiresIn`: expected to
  need no Flyway change. If a column is missing for customer grants, the migration is corrected in place
  (`flyway.md`).

## Security

Security-sensitive throughout (AS token issuance, the handoff, the back-channel, what a Third Party reads):
`/code-review high`. The new endpoint is reachable only through the back-channel's HTTP Basic chain and must not
let a caller learn whether a correlation id exists.

## Tests

- DC: a customer Authorization provisioned through the back-channel exports an `espi:Authorization` that
  validates against espi.xsd (#415's "done when").
- DC: Bulk membership (A′): inside term → member, with a live or an expired access token; term ended → not;
  no term → not; a refresh call moves `expiresIn` forward, an earlier expiry never moves it back.
- DC: back-channel validation (missing / malformed `authorized_period` or `expires_at`, unknown or ended grant on
  refresh → fixed bodies).
- AS: code exchange caps `exp` at the term's end and sends both values; a refresh calls the DC and fails closed
  when the DC refuses; a refresh after the term's end is `invalid_grant`; the wire-contract tests on both sides
  (`BackchannelWireContractTest`) cover the new fields and endpoint.
- Handoff: codec round trip with a term; allow without a term is refused.
- Consent screen: the choice is required; a term not offered is refused; the preferred date is pre-selected;
  a term ending before the minimum shows the warning and is still accepted; past or inconsistent dates fall
  back to the default.
- AS scope check: a request adding `PreferredAuthEndDate` / `MinAuthEndDate` to a registered scope passes;
  any other added or changed term is still refused.
- `EspiScope`: both terms parse as typed epoch seconds; malformed values refuse the scope.
- "No end" (duration 0) grant: never capped at a term end, its refresh token never expires (A′); a grant with no
  `authorizedPeriod` fails closed.
- AS scope check (round 2): a scope repeating `PreferredAuthEndDate` or `MinAuthEndDate` (any case) is
  `invalid_scope`; the date terms are checked on every requested scope, an exactly registered one too, and a
  malformed or repeated one is refused at registration (`ClientMetadataValidator.validateScopes`).

## Terms (owner, 2026-12-29)

- **Offered on the consent screen:** 1 month, 3 months, 1 year, 2 years; **default 1 year**. Configurable per
  utility. "No end" is not offered unless a utility enables it.
- **"No end" is not the same as "no term".** "No end" is a chosen term, stored as `authorizedPeriod` duration 0
  (espi.xsd: "a duration value of 0 (zero) indicates an infinite duration period"): the grant has no term end,
  and the AS caps nothing at a term end: its refresh token never expires (A′), and each access token still
  expires as usual. **No term at all** (a missing
  `authorizedPeriod`, e.g. a grant from before this change) fails closed: refused on refresh, never a Bulk
  member. The two are never confused in code: duration 0 is a value, null is absence.
- **The Third Party's suggestion comes from the scope (REQ.21.6.1.2.1).** The scope EBNF's ValueTerms include
  `PreferredAuthEndDate=` and `MinAuthEndDate=`, each a `timeType` (Int64UTC, epoch seconds); REQ.21.4.2.1.3.3
  defines them as the "Preferred Authorization Termination Date" and the "Minimum Authorization Termination
  Date". `EspiScope` parses them today only as unnamed extras; this work parses them as typed terms, validated
  (non-negative integers; a malformed value refuses the scope as other malformed terms do).

- **The consent screen (owner, 2026-12-29: "Option 2 with the warning"):**
  - pre-selects "until {PreferredAuthEndDate}" when the request carries one, else the 1-year default;
  - offers the configured terms as well (and "no end" where enabled), longer or shorter than the preferred
    date;
  - every choice that ends before `MinAuthEndDate` stays selectable but carries a warning beside it: "{Third
    Party} says its service needs access until at least {date}." The customer decides;
  - a preferred or minimum date already in the past, or a minimum after the preferred date, is ignored for
    pre-selection and warnings (the request is not refused for it), and the default applies.
- **The AS's scope check (#211) is relaxed for these two terms only:** a requested scope is a narrowing of a
  registered one when its other terms match exactly, ignoring `PreferredAuthEndDate` and `MinAuthEndDate`, which
  the Third Party may add (no registered scope can hold a per-request date). The customer's approved scope keeps
  the Third Party's terms unchanged.
- **How the Third Party learns the chosen end** (owner, 2026-12-29): from the Authorization resource at its
  `authorizationURI` (`authorizedPeriod`, ESPI-standard), read with its client access token as REQ.21's token
  table defines (p.165), not by rewriting the scope string (that would redefine `PreferredAuthEndDate` and break
  #211's narrowing rule) and not in a new token-response claim (#160). A Third Party that needs at least
  `MinAuthEndDate` reads it there and may decline or work with less.

## Open for the owner

None.

## Left to the builder

- Endpoint and field names for the refresh call; how the refresh token's lifetime is cut per authorization in
  Spring Authorization Server 7.2; where the "live grant" rule lives (entity method or a small policy class).
