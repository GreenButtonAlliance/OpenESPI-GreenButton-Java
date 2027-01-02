---
paths:
  - "openespi-thirdparty/src/**"
---

# Third Party (openespi-thirdparty)

- **Notification receiver** (`/espi/1_1/Notification`, unauthenticated as ESPI requires): acts only on URIs the TP stored itself (`notification/NotificationTargets`: an active Authorization's resource, customer resource or Authorization URI, or an ApplicationInformation's registration client URI, compared without the query, confirmed with `String.equals` because MySQL's collation ignores case), records them (every kind: customer `Batch/Subscription` and `Batch/RetailCustomer`, Bulk decided by the stored grant type, Authorization, ApplicationInformation) and answers 200 (GHSA-4jh5-c6xr-c68p).
- **Nothing is fetched on a notification yet.** #400 designs that: merge repeated notifications instead of dropping them, a token lock shared with the token store so a parallel refresh with a rotated refresh token cannot revoke or overwrite a grant, a total time limit per fetch, a stated single-instance limit.
- **Each URI is to be read with its own token** (owner ruling): a customer Authorization's resource URIs, its access token; a Bulk Authorization's resource URIs and every Authorization URI, the client access token; the registration client URI, the registration access token.
- **Subscription fetch:** the TP fetches the customer's `Batch/Subscription` feed, validates it against the ESPI XSDs (`espi.thirdparty.xml-validation` off/report/enforce, default report), saves every fetch in the TP-only `subscription_feed_fetches` table and shows it on `/subscription/{authorizationId}`; importing the feed into the usage tables is the remainder of #89.
- **TLS:** `SubscriptionClient` uses TLS 1.3 only and requires an https `espi.datacustodian.base-url` outside the local/dev profiles (#298).
- **Configured secrets:** the TP's client secrets and its field encryption key (#453) are checked by its own `ConfiguredSecretsCheck` with common's `EspiIdProperties.DEV_PROFILES` (CLAUDE.md "Configured secrets"). The stored access and refresh tokens are encrypted with that key, the TP's own, never the DC's, and the TP does not start with a key that reads none of them (`StoredSecretsCheck` in common).
- **Legacy code:** most portal controllers in `web/` are original legacy code (`Long` ids, field `@Autowired`, commented-out bodies) whose views have no templates; port or delete them, do not copy their patterns.
