# Plan: notifications never reach internal addresses (#456)

**Goal:** the Data Custodian (DC) refuses to send a notification to an internal address, unless the utility listed that network.
**Design:** `docs/superpowers/specs/2026-12-31-456-notification-address-filter-design.md` (approved, commit `893e7b9e`)
**Branch:** `fix/456-notification-address-filter`, one pull request, "Closes #456"

## Rules for every task
- Write the test first, see it fail, then write the code.
- Messages and logs never contain the full address; a log line may name the host.
- No other HTTP client of the DC changes.
- Edit files with the Edit tool; one commit per task.

## Task 1: move the notification code to the Data Custodian
- [ ] Move `NotificationService`, `NotificationServiceImpl` and `NotificationServiceImplWireContractTest` from openespi-common to a new DC package, `datacustodian/notification`.
- [ ] Fix the import in `BatchNotificationController` and the comments that name the old place (`BatchListXmlCodec`, the Third Party's `SecurityConfiguration`).
- [ ] Keep the Third Party's `RestClient.Builder` bean: `SubscriptionClient` uses it.
- [ ] No behaviour change. Check: common, DC and Third Party tests pass.
- [ ] Commit: `refactor(datacustodian): move the notification sender out of openespi-common (#456)`

## Task 2: the setting
- [ ] New `NotificationSettings`, reading `espi.datacustodian.notification.allowed-networks`, with `InetAddressFilter addressFilter()`: outside addresses, or a listed network.
- [ ] Tests, accepted: empty, `10.20.30.0/24`, `10.1.2.3`, `127.0.0.0/8,::1/128`, spaces around the commas.
- [ ] Tests, startup refused, naming the setting and `ESPI_DATACUSTODIAN_NOTIFICATION_ALLOWED_NETWORKS`: `10.0.0`, `10.0.0.0/33`, `intranet.local`, `0.0.0.0/0`, `::/0`, an empty entry between commas.
- [ ] Tests, refused by the default filter: every address in section 7 of the design, the AWS ones included.
- [ ] `application.yml`: `${ESPI_DATACUSTODIAN_NOTIFICATION_ALLOWED_NETWORKS:}`. The `local`, `dev-mysql`, `dev-postgresql` and `test` profiles: `127.0.0.0/8,::1/128`.
- [ ] Commit: `feat(datacustodian): setting for the internal networks notifications may reach (#456)`

## Task 3: the sender
- [ ] Add `httpclient5` to the DC's `pom.xml`, with no version (Spring Boot manages it).
- [ ] New `NotificationSender` with `void send(String address, String xml)`. It throws `NotificationNotDeliveredException` with a fixed text and closes its client on shutdown.
- [ ] Build the client as in section 4 of the design: filter, no redirects, 10 s connect, 30 s read, 60 s in total, no retries, no JVM proxy, no cookies. Read the status only, then drop the connection.
- [ ] A package-private constructor takes the time limits and a DNS resolver, so the tests stay fast.
- [ ] Fixed texts for: blocked address, not a valid http or https address, not reachable, no answer in time, and "answered with status N".
- [ ] Tests with a real local server, nothing arriving: `127.0.0.1`, `localhost`, `localhost.`, `[::1]`, `[::ffff:127.0.0.1]`, `127.1`, `2130706433`, `0.0.0.0`.
- [ ] Tests, hostile receivers: endless body (200 and 500), slow headers until the total limit, silent, 503 with `Retry-After` (sent once), 307 (not followed, a failure).
- [ ] Tests, rest: a JVM proxy is ignored; a name with an inside and an outside address uses only the outside one; `/n%20b?x=%2F` arrives unchanged; still sends after 60 endless answers.
- [ ] Both paths in `NotificationServiceImpl` use the sender. The wire contract tests change only in how they build the service.
- [ ] `BatchNotificationController` shows the fixed text. New test: a blocked address shows the blocked message, and a receiver's error body never appears on the page.
- [ ] Check that token introspection still uses its own client, now that Apache HttpClient is on the classpath.
- [ ] Commit: `fix(datacustodian): never send a notification to an internal address (#456)`

## Task 4: documentation
- [ ] README: the setting, the limits, and the EC2 points (IMDSv2 required, public hostnames, leave the list empty).
- [ ] `docs/LOCAL_TESTING.md` (the dev value), `.claude/rules/datacustodian-api.md`, `contracts/README.md`, and `HttpUri`'s Javadoc.
- [ ] Commit: `docs: the notification address filter and its limits (#456)`

## Before the pull request
- [ ] Full tests of common, DC and Third Party, run in parallel: containers in WSL, and the tests that need localhost on Windows.
- [ ] Start the DC on the `local` profile: a notification to the local Third Party arrives, and one to `http://10.1.2.3/` shows the blocked message.
- [ ] Ask you before pushing and opening the pull request.
- [ ] `/code-review high`; you approve what happens to each finding.
- [ ] Add to #427: a bounded queue, so one slow Third Party does not delay the others.

## How I suggest building it
- I do the four tasks myself in this session: they are small and each builds on the one before. The `/code-review high` is the independent check.
- The alternative is one subagent per task with a review after each, as for #251. That is more thorough, but slower and costlier than this size needs.
- When you say start, I also commit this plan to `docs/superpowers/plans/`.
