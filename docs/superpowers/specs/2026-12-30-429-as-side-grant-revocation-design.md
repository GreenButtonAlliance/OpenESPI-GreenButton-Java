# #429 AS-side revocation of a customer grant reaches the DC — design

Status: draft for owner approval (2026-12-30). Issue: #429 (launch blocker for Bulk; "Next after #415" on #255).

## 1. Intent

A customer grant that ends at the Authorization Server before its term must end at the Data Custodian too. Under
#415's live-grant rule (A′: a grant is live while ACTIVE and inside the customer's term; the access token's expiry
never decides), Bulk membership (#256) is decided from the DC's stored Authorization alone. A grant that ended at the
AS but stays ACTIVE at the DC keeps releasing the customer's data in the Third Party's Bulk until its term ends (up
to two years, or never for "no end").

The same mechanism closes the gap deferred from PR #433 (rounds 5–6): the AS cannot today undo an activation at the
DC, so refusing a code exchange after `token-issued` may leave a grant ACTIVE with no token behind it.

## 2. The rule (owner, 2026-12-30)

**A customer grant ends at the DC whenever the AS can no longer issue a token for it.**

| AS event | Ends the grant at the DC? |
|---|---|
| A Third Party revokes the **refresh token** at `/oauth2/revoke` (RFC 7009). Spring AS 7.2.1's `OAuth2Authorization.Builder.invalidate` then also invalidates the access token and any unused code. | **Yes** |
| A Third Party revokes only the **access token** | No: the refresh token still works and the grant continues (every customer grant has one, §5a) |
| An admin revokes one token (`POST /admin/oauth2/tokens/revoke`, removes the authorization) | Yes |
| An admin revokes all of a client's tokens (#349, `ClientAdminService.revokeTokens`) or deletes the client (`RegisteredClientAdminDao.deleteByClientId`) | Yes, for every customer grant the client holds |
| The AS refuses a code exchange after `token-issued` failed (§5) | Yes |
| The AS answers `invalid_grant` to a refresh because the DC answered its fixed 404 (§6) | Already ended at the DC; the AS removes its authorization, nothing to send |

Out of scope: term expiry (A′ covers it); a revocation in the DC portal (the DC refuses the grant at once and the next
refresh gets `invalid_grant`); a client whose status is suspended, revoked or locked (#345: the status is reversible
and deletes nothing; while it lasts the client's tokens are inactive at introspection, so it reads no Bulk and its
customer tokens read nothing; on reactivation its grants resume, as they should; builder-check call, 2026-12-30); client access tokens (`client_credentials`, #202: every Bulk read introspects the client's own token); the
legacy `DataCustodianIntegrationController.revokeGrant` (deleted by #407, next after this issue); Bulk notifications
(#427).

## 3. Approaches considered

| | Chosen? | Why |
|---|---|---|
| **A. Hand-written outbox table in the AS + scheduled sender** | **Yes (owner, 2026-12-30)** | Guaranteed delivery through a DC outage and an AS restart; no new dependency; same pattern as the purge job (#192); exact backoff; safe on several AS instances; schema owned by the AS's Flyway scripts |
| B. Spring Modulith event publication registry | No | New dependency family in the AS for one event type; retry is still a job we write; approximate backoff; no documented cross-instance claiming; its schema would have to be copied into Flyway |
| C. One synchronous call, no retry | No | A DC outage leaves a revoked grant in Bulk until its term ends |

Token handler on a failed `token-issued`: **R, refuse and revoke (owner, 2026-12-30)** over K (keep the token). See §5.

## 4. Design

### 4.1 DC: `POST /internal/backchannel/v1/authorizations/revoked`

- Same HTTP Basic back-channel and controller family as `token-refreshed` / `token-issued` (`TokenRefreshedController`).
  Request: `{"correlation_id": "..."}` (`@NotBlank`, `@Size(max = 64)`), new contract fixture
  `contracts/backchannel-revoked-request.json`, bound by the AS consumer test and the DC provider test.
- One atomic statement in `AuthorizationRepository`: `UPDATE ... SET status = 'REVOKED' WHERE correlationId = :id AND
  retailCustomer IS NOT NULL AND status IN ('ACTIVE', 'PENDING')`, `@Modifying(flushAutomatically = true,
  clearAutomatically = true)` like `activatePendingCustomerGrant`. It writes only `status`, so it never races the
  expiry update or the activation into a lost update.
- **Idempotent:** updated → `204`; not updated but the grant exists as a customer grant already `REVOKED` (or
  `EXPIRED`) → `204`; otherwise (unknown id, a client Authorization) → the same fixed 404 body as `token-refreshed`
  (`{"error":"not_found","error_description":"The request cannot be processed"}`). Malformed → the fixed 400.
- The service method lives in `SubscriptionProvisioningService` next to `activateCustomerGrant`.
- Logged at INFO by authorization id only (never the correlation id above DEBUG, as today).

### 4.2 AS: the outbox

- **Table `dc_grant_revocation`** (new Flyway script in both `db/vendor/mysql` and `db/vendor/postgresql`, the next
  free version in each set; `flyway.md`): `correlation_id` (VARCHAR(64), primary key: one pending revocation per grant,
  a second insert re-arms the row: `generation + 1`, due now, §5c), `reason` (short code: `refresh_token_revoked`, `admin_token_revoked`,
  `client_tokens_revoked`, `client_deleted`, `exchange_refused`), `created_at`, `attempts`, `next_attempt_at`,
  `last_error` (short, no DC body), `failed_at` (null until given up), `generation` (BIGINT, 0 on insert, §5c).
  Timestamps `DATETIME(6)` on MySQL (the 2038
  lesson of #415).
- **Written in the same transaction as the AS change** that ends the grant, so the AS never ends a grant without
  the row, and never writes the row for a change that rolled back.
- **Sent right after commit** (a `TransactionSynchronization.afterCommit` hook, or the equivalent) so the DC normally
  knows within a second, then by the scheduled sender.
- **Scheduled sender**, registered like `AuthorizationPurgeConfig` (fixed delay, own properties
  `espi.authserver.grant-revocation.*`, a `Clock` bean in tests): claims due rows with `SELECT ... FOR UPDATE SKIP
  LOCKED` (MySQL 8 and PostgreSQL) in small batches, posts each, and in the same transaction:
  - `204`, or the DC's own fixed 404 body → delete the row (done: revoked, or nothing live to revoke). The 404 is
    final at once, with no time window: a revocation that reaches the DC before a code exchange of the same grant
    was provisioned there is handled at the exchange instead (§5b). The delete, like every outcome write, applies
    only at the generation the lease read (§5c);
  - anything else (transport failure, 5xx, a 4xx or 404 without the DC's fixed body, a 2xx other than 204) →
    `attempts + 1`, `next_attempt_at` with exponential backoff from a few seconds up to a 5-minute ceiling;
  - after a configurable give-up age (default about one day) → set `failed_at`, keep the row, log at ERROR once. A
    failed row is never deleted silently; an operator can reset it. Rows with `failed_at` are still retried at the
    ceiling interval (the grant stays revoked at the AS whatever happens; the DC must hear it eventually).
- **Exposure window (owner accepted the bound):** normally under a second. If the DC is fully down it serves no
  Bulk, so nothing leaks. Only an AS↔DC split while the DC still serves Third Parties leaves the grant in Bulk, for at
  most the retry ceiling after connectivity returns.
- **One DC per AS for now** (builder-check call, 2026-12-30): the back-channel client has one endpoint
  (`espi.backchannel.endpoint`), so the table has no DC column. When one AS fronts several DCs (an architecture
  constraint, not yet built), the routing key is added to this table with the rest of that work; migrations are edited
  in place before the first release.
- **Back-channel client:** new `DataCustodianBackchannelClient.revoked(...)`. **"Grant ended" (404) counts only when
  the body is the DC's fixed `not_found` JSON**, for `revoked`, `token-refreshed` and `token-issued` alike (closes PR
  #433 round 6 finding 2: a proxy's 404 is a transport-level failure, not a DC answer).

### 4.3 AS: where rows are written

- **`GrantContextEnrichingAuthorizationService`** (the decorator every authorization save and remove goes through):
  - `save`: when a customer grant's refresh token goes from valid to invalidated (the `/oauth2/revoke` path), write
    the row with the save, in one transaction;
  - `remove`: for a customer grant (it carries `ATTR_GRANTED_SCOPE` and `ATTR_CORRELATION_ID`), write the row with
    the delete, in one transaction. This covers the admin single-token revoke and the refused exchange (§5).
  - A customer grant is recognised exactly as the token response handler does today (both attributes present and
    non-blank). Client access tokens never get a row.
  - `save` of a customer grant that carries an access token locks its stored row first and refuses an authorization
    removed meanwhile (§5b).
- **Bulk deletes** (`ClientAdminService.revokeTokens`, `RegisteredClientAdminDao.deleteByClientId`) bypass the
  decorator with SQL. The correlation id is inside the serialized `attributes` column, so the AS reads the client's
  authorizations first (the existing row lock on the client is already held), extracts each customer grant's
  correlation id in Java, inserts the rows, then deletes, all in the existing transaction.

### 4.4 Purge (#192)

The purge job deletes only fully expired authorizations, i.e. past their term (a customer refresh token lives for the
term, #415), so the DC already treats them as not live. It writes no row. A "no end" grant's refresh token never
expires, so it is never purged.

## 5a. Every customer grant has a refresh token (owner, 2026-12-30)

A customer grant to a client not registered for `refresh_token` would outlive its only access token: the AS could
issue nothing more, yet under A′ the DC grant stays live for its whole term. The AS refuses such grants at the source:

- **At the authorization request**, before the customer is sent to the DC to consent: a client asking for a customer
  grant (an `authorization_code` request) whose registration lacks `refresh_token` gets `unauthorized_client`, as an
  OAuth2 error redirect to its registered redirect URI (or the error page when the redirect URI cannot be trusted).
- **Again at the code exchange** (`GrantBackchannelTokenCustomizer`, before provisioning), as defence in depth:
  `unauthorized_client`, nothing reaches the DC.

This is the token-issuing half of #434 (CMD: a Third Party supports `authorization_code`, `client_credentials` and
`refresh_token`); #434 keeps the registration-time checks and public clients. With it, no customer grant ever lacks a
refresh token, so the outbox needs no "last token ended" rule.

**Known gap, owned by #434 (owner, 2026-12-30).** #429 enforces this rule only when a token is issued. Registration
still accepts `authorization_code` without `refresh_token` (RFC 7591 self-registration and the admin API), and an
admin update can remove `refresh_token` from a client that already holds customer grants; #429 queues no revocation
for that update, so the DC grants it leaves stay live for their term. Refusing such clients at registration and on update is #434, by owner decision.
Reviews of #429 should not raise it as a gap in this PR.

## 5. Code exchange: refuse and revoke (owner, 2026-12-30)

`EspiTokenResponseSuccessHandler.activateCustomerGrant` becomes one rule: **the Third Party receives a token only
after the DC answered `204` to `token-issued`.** On any failure: remove the AS authorization through the decorator
(which writes the `exchange_refused` row in the same transaction) and answer `server_error` (thrown as
`OAuth2AuthenticationException`, reaching Spring AS's failure handler as today). If the DC had activated, the outbox
revokes it; if it had not, the revocation finds PENDING and makes it REVOKED.

Removed with this: the second `token-issued` call, `DataCustodianBackchannelException.isNotApplied()`,
`DataCustodianBackchannelClient.connectionNeverMade`, and the refresh-token / no-refresh-token split (ruling 1b and
the round 5 option A are superseded). Both PR #433 round 6 findings disappear. If the removal itself fails, the
exchange is still refused (the token is never sent), the AS authorization survives with a token nobody holds and the
DC grant stays PENDING or ACTIVE: log at ERROR; this is the one residual case, and the builder should make the
removal and the row one transaction so it cannot half-happen.

Provisioning (`GrantBackchannelTokenCustomizer`) is unchanged: a provisioned grant is PENDING, never live, and a
refused exchange there leaves only PENDING. Whether to also enqueue a revocation for it (tidiness, not safety) is the
builder's call.

## 5b. An authorization removed during its exchange (PR #435 rounds 1-2, owner 2026-12-30)

**The race.** An admin removes a customer grant's authorization (revokes one token, revokes all of a client's tokens,
or deletes the client) while a code exchange of that grant is waiting on the DC's `subscriptions` provisioning. The
admin's revocation reaches the DC before the DC has saved the grant; the DC answers its own fixed 404 and the outbox
row ends. The exchange then completes: `JdbcOAuth2AuthorizationService.save` finds no row and inserts the
authorization again, and `token-issued` activates the grant, live on both sides with nothing pending. The same
removal can land during a refresh.

**The rule (option B).** In `GrantContextEnrichingAuthorizationService.save`, every save of a customer grant that
carries an access token (the code exchange, a refresh, a token revocation; not the first save at the authorization
request) runs in the decorator's transaction and first locks the stored row: `SELECT id FROM oauth2_authorization
WHERE id = ? FOR UPDATE`, through the delegate's `JdbcTemplate`, under the one transaction manager (H2, MySQL,
PostgreSQL).
- **Row present:** the save goes on unchanged (the refresh-token valid → invalidated rule of §4.3 included), holding
  the lock; an admin delete that arrives now waits, runs after the commit, and its revocation reaches a DC that knows
  the grant.
- **Row gone:** the authorization is never inserted again. A code exchange (the token request's `grant_type` is
  `authorization_code`; the authorization cannot tell, it keeps its invalidated code on every later save) queues
  `exchange_refused` in that transaction: provisioning precedes the save, so the DC knows the grant by now and the
  revocation ends the PENDING grant (`204`). A refresh queues nothing: the admin's own revocation already reached a
  DC that knew the grant. The transaction commits, and only then the request is refused with `invalid_grant` "The
  authorization was revoked" (Spring AS's token endpoint answers it as a 400 OAuth2 error; no token, no
  `token-issued`). A save that only invalidates a token (`/oauth2/revoke`, a code replay) has nothing left to end:
  it saves and queues nothing and does not fail.
- The correlation id is logged at DEBUG only.

**Removed: the time window (commit 0f257b78).** Round 1's first fix kept the DC's 404 from ending a row younger than
`backoff-max`. Round 2 showed it leaked (`backoff-max` has no floor; the age ran from queue time, not first send) and
that the AS still re-inserted the revoked authorization; it depended on guessing how long an exchange takes. It was
reverted: the DC's own fixed 404 ends a row at once (§4.2). Settled by the owner; later reviews should not re-raise
the window or the race without a new failure case.

## 5c. A revocation queued while its grant's row is in flight (PR #435 round 3, owner 2026-12-30)

**The failure.** The outbox kept one row per grant and skipped a second enqueue, on the assumption that the first
delivery covers every later one. It does not when the first delivery covered nothing: an admin revocation of grant X
is leased and in flight, and the DC, which has not yet saved X, will answer its fixed 404. Meanwhile an exchange of X
(provisioned by now) commits its refusal and queues `exchange_refused`; the row exists, so the enqueue was skipped.
The 404 outcome then deleted the row, and X stayed PENDING at the DC with nothing left to revoke it.

**The rule (option A, re-queue on a duplicate).**
- **Enqueue of a grant already queued re-arms its row**, in the caller's transaction: `generation + 1` and
  `next_attempt_at = now`. Everything else is kept: the first `reason` and `created_at` (the give-up age still runs
  from the first revocation, so repeated events cannot postpone the ERROR forever), `attempts` (the backoff resumes
  where it was) and `last_error` / `failed_at` (a given-up row stays given up, so it does not log the give-up ERROR
  again, but being due now it is sent at once). The re-arm is a send trigger, not a new row. It is also sent right
  after commit, as a new row is.
- **Vendor upserts**, one statement where the database can abort or deadlock: PostgreSQL `INSERT ... ON CONFLICT
  (correlation_id) DO UPDATE ... RETURNING generation` (a failed INSERT would abort the caller's transaction); MySQL
  `INSERT ... ON DUPLICATE KEY UPDATE` (takes the row's exclusive lock at once; an insert, catch and update would take
  a shared lock first, and two concurrent re-queues could deadlock); H2 (local and tests) insert, and on a duplicate
  key update, inserting again if the row was deleted in between.
- **The sender's lease records the generation it read** (the claim holds the row lock, so it cannot move before the
  lease commits). **Every outcome write is conditional on it**: `DELETE ... WHERE correlation_id = ? AND generation
  = ?` for a `204` or the DC's fixed 404, and `UPDATE ... WHERE correlation_id = ? AND generation = ?` for the failure
  backoff and the give-up. A write that matches no row leaves the row as the re-queue left it, due now, and the
  sender neither counts it as removed nor logs the give-up; the next claim (the after-commit send or the retry job)
  sends the newer generation.
- Ordering does not matter: if the old outcome's delete commits before the re-queue, the re-queue inserts a fresh row;
  if after, the delete matches nothing.

This keeps the rest of the design (one row per grant, lease-then-send, §5b's row lock). The DC-404 time window stays
removed: the generation, not a guess at how long an exchange takes, decides whether a 404 ends the row.

## 6. Refresh refused by the DC

When `token-refreshed` gets the DC's fixed 404, the AS answers `invalid_grant` as today **and removes its
authorization**, so the refused refresh token stops working and retries stop reaching the DC (follow-up proposed on
PR #433). The removal goes through the decorator; the row it writes is harmless (the DC answers its 404 and the row
is deleted), or the builder may skip the row for this reason.

## 7. Tests (each behaviour with its test)

- DC: `revoked` 204 from ACTIVE and from PENDING; 204 again when already REVOKED; fixed 404 for unknown and for a
  client Authorization; fixed 400 malformed; 401 without credentials; the statement never touches `expires_in`; a
  revoked grant leaves Bulk and customer reads 403 (`BatchBulkIntegrationTest`); wire contract on both sides.
- AS: a row is written with each §2 event and not for an access-token-only revocation or a client access token; no
  row when the AS change rolls back; bulk deletes write one row per customer grant; sender: 204 and the DC's 404
  delete the row, a proxy 404 / 5xx / timeout reschedule with backoff, give-up marks `failed_at`; two senders never
  claim the same row (Testcontainers MySQL and PostgreSQL, `testcontainers-it`); a client without `refresh_token`
  is refused at the authorization request and at the code exchange, and nothing is provisioned; handler: any `token-issued` failure
  refuses and writes `exchange_refused`; refresh 404 removes the authorization; only the DC's fixed body is "grant
  ended"; §5b: an admin revoke-all during provisioning refuses the exchange with `invalid_grant`, leaves no
  authorization, queues `exchange_refused` and sends no `token-issued` (H2, end to end); a refresh whose row is gone is
  `invalid_grant` with nothing queued; the locked save on MySQL and PostgreSQL (`testcontainers-it`); §5c: a
  re-queue during the old lease's send survives that send's 404, 204 and failure outcome (still due, newer
  generation) and the next send's 204 ends it; a given-up row re-queued is sent at once; the upsert and the
  generation-conditional delete and reschedule on H2, MySQL and PostgreSQL (`testcontainers-it`).

## 8. Docs

`contracts/README.md` (new endpoint, fixture), `.claude/rules/datacustodian-api.md` (back-channel paragraph; replace
the round 6 known-gap text), the #415 spec's §4 note pointing here, `openespi-authserver` deployment notes (new table,
properties).

## 9. Deploy notes

AS and DC together (new endpoint, new table). Local MySQL/PostgreSQL AS databases may be recreated (pre-release
migration rule).

## 10. Left to the builder

Class and package names; the exact backoff constants and property names; whether `remove` on a §6 refresh writes a
row; whether a refused provisioning enqueues a revocation; batch size; how the after-commit send is wired; operator
reset of failed rows (a log line and a SQL note are enough for now).
