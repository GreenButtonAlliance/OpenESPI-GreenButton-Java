# #456: notifications never reach internal addresses

Status: approved by the owner, 2026-12-31. Issue: #456. Must be merged before Part B of #251.

## 1. Why

A Third Party chooses its `thirdPartyNotifyUri`, and the Data Custodian (DC) later sends an HTTP POST to it. Without a
check on where the address leads, a Third Party can make the DC send requests to machines inside the utility's network
(server-side request forgery). #251 checks the form of the address only (`HttpUri`). Part B of #251 lets a Third Party
register the address itself.

Today only the custodian's "Notify Third Party" page (`BatchNotificationController`) sends notifications; #427 will send
them automatically through the same code.

## 2. Goals and non-goals

**Goals**
- A notification never connects to an internal address, whether it is written in the URI, is what a host name resolves
  to, or is the target of a redirect, unless the utility listed that network.
- The address checked is the address connected to.
- A percent-encoded address is sent unchanged.

**Not part of this**
- https and TLS 1.3 only: #298, which adds its SSL settings to the client built here.
- When notifications are sent, and the old `BR=` code in `notifyAllNeed()`: #427.
- Checking the address at registration. DNS can change afterwards, so the check belongs where the DC connects. `HttpUri`
  stays as it is.

## 3. Approaches

| | Approach | Trade-off |
|---|---|---|
| **1, chosen** | Spring Boot's `InetAddressFilter` on Apache HttpClient, in a client used for notifications only | Filters inside the DNS lookup, so only checked addresses are connected to. One new library |
| 2 | The same filter on the JDK's client | No new library, but Spring resolves the name to check it and the JDK resolves it again to connect; only the first address is checked. The filter's one published flaw was here (CVE-2026-59410, redirects not filtered, Spring Boot 4.1.0 to 4.1.2; 4.2.1 is not listed) |
| 3 | One filter bean for every client of the DC | Would also block calls to the utility's own systems, such as an Authorization Server on the same network |
| 4 | Our own check before sending | The gap of approach 2, and address ranges to maintain ourselves |

The owner chose 1, and a list of allowed networks instead of the on/off switch #456 proposed (2026-12-31).

## 4. Design

**The code moves to the DC.** `NotificationService`, `NotificationServiceImpl` and `NotificationServiceImplWireContractTest`
move from openespi-common to openespi-datacustodian, their only user. The Third Party loads an unused copy today, which
would stay unprotected. `BatchListXmlCodec`, `BatchListDto` and `EspiBatchUri` stay in common.

**The client.** openespi-datacustodian gets `org.apache.httpcomponents.client5:httpclient5` in the version Spring Boot
manages. One Apache client, used for notifications only, is built with Spring Boot's `HttpComponentsHttpClientBuilder`,
which adds the address filter, and is **called directly, not through `RestClient`**. Spring reads an Apache response to
its end when it closes it, so a receiver that never ends its answer would hold the thread for good (section 5).

| Setting | Value | Why |
|---|---|---|
| Address filter | `InetAddressFilter.externalAddresses()` or one of the listed networks | the purpose of this issue |
| Redirects | `DONT_FOLLOW` | a redirect could lead inside |
| Timeouts | connect 10 s, read 30 s | none today |
| Time limit for the whole request | 60 s, then the request is cancelled | the read timeout starts again with every byte received |
| Automatic retries | off | on a 503 Apache waits as long as the receiver's `Retry-After` says, then sends again |
| JVM proxy settings | ignored | through a proxy the filter would check only the proxy's address |
| Cookies, decompression | off | not needed |

`externalAddresses()` refuses loopback, private, link-local (cloud metadata included), unique-local, multicast,
wildcard, carrier-grade NAT and the other special-purpose ranges. No other client of the DC changes.

**The setting.** `espi.datacustodian.notification.allowed-networks`, environment variable
`ESPI_DATACUSTODIAN_NOTIFICATION_ALLOWED_NETWORKS`: a comma-separated list of IP addresses or CIDR blocks, IPv4 or IPv6.
- `application.yml`: empty, so nothing internal is allowed.
- `local`, `dev-mysql`, `dev-postgresql` and `test`: `127.0.0.0/8,::1/128`.
- The DC refuses to start on an entry that is not a complete address or CIDR block, naming the setting and its variable.
  Boot's own check is not enough: it accepts `10.0.0`.
- It also refuses a `/0` block, which would switch the filter off.

**Sending.** Both send paths (`notifyBatchList` and `notifyInternal`) go through one method, which:
- passes `URI.create(address)`, which ends the double encoding;
- counts only a 2xx answer as delivered: a redirect answer means nobody received the notification;
- reads the status code, then drops the connection without reading any body. A failure is reported by its status code;
  today the receiver's error body is loaded in full and shown on the page.

**What people see.** For a blocked address the custodian's page says: "The notification address is inside a private
network that is not in the allowed networks." The log gets one WARN with the host name only, never the full address.
The rule is the same for a registered address and for one typed on the page.

## 5. What a hostile receiver did to the first draft

The first draft used `RestClient` over Apache HttpClient with its default settings. Tried on 2026-12-31 (read timeout 2 s):

| Receiver | First draft | This design |
|---|---|---|
| Sends its answer's body a byte at a time, without end | still hanging after 14 s | done at once, status read |
| Answers 503 with `Retry-After: 9` | waited 9 s, then sent the notification again | done at once, sent once |
| Internal address while a JVM proxy is set | sent through the proxy, filter not effective | refused |

## 6. Limits, to be documented

- **Proxy.** Notifications connect directly. Where the network allows outgoing traffic only through a proxy, they fail
  visibly; supporting a proxy needs its own setting and a block on the proxy.
- **IPv6-only networks with NAT64.** The filter refuses `64:ff9b::/96`, so IPv4-only receivers cannot be notified there.
- **Public addresses of the utility's own systems** are not internal to the filter. Limits outside the application are
  the second layer: they hold even if this code has a bug. On EC2 see below.
- **One notification at a time.** Automatic sending (#427) needs its own bounded queue, so that one slow Third Party does
  not delay the others.

**On AWS EC2** (the owner's deployment, 2026-12-31). The code and the setting do not change.
- The instance metadata service, which hands out the instance's AWS credentials, is refused by the filter:
  `169.254.169.254`, `169.254.170.2` and `fd00:ec2::254`, as is every private VPC range.
- Security groups are not a second layer for it: they do not filter metadata traffic, nor traffic that stays on the
  instance, and they have no deny rules. So require IMDSv2 (`HttpTokens=required`: a token must first be fetched with a
  PUT, which a notification never sends) with a hop limit of 1, give the instance role only the rights it needs, and
  allow outgoing traffic only on the ports the applications use.
- Inside a VPC, an instance's `ec2-...amazonaws.com` name resolves to its private address, and a Route 53 private zone
  can do the same to any name. A notification to such a name is refused. Use the public hostnames of #188: behind
  Cloudflare they resolve to Cloudflare's public addresses.
- Leave `allowed-networks` empty there. Listing the instance's own private address would open every port on it to every
  Third Party.
- The DC's calls to the Authorization Server, private or not, use other clients and are not filtered.

README gets the setting, the EC2 points and the first three limits, #427 the fourth, `docs/LOCAL_TESTING.md` one line on
the dev value, and the rules file `datacustodian-api.md` a short entry. `HttpUri`'s Javadoc points to the new client instead of to #456.

## 7. Tests

Against a real local HTTP server, with no mocks of the client:
- Refused, with the server receiving nothing: `127.0.0.1`, `localhost`, `localhost.`, `[::1]`, `[::ffff:127.0.0.1]`,
  `127.1`, `2130706433`, `0.0.0.0`; and by the filter alone: `10.1.2.3`, `172.16.0.1`, `192.168.1.1`, `169.254.169.254`,
  `100.64.0.1`, `fc00::1`, `fe80::1`, `224.0.0.1`, and the AWS addresses `169.254.170.2` and `fd00:ec2::254`.
- A host name that resolves to one outside and one internal address uses only the outside one (stub DNS resolver).
- With loopback listed, the notification arrives; with only another network listed, it is refused.
- A redirect is not followed, and is reported as a failure.
- `/n%20b?x=%2F` arrives unchanged.
- A 500 with a body is reported by status only; a receiver that does not answer ends in a timeout.
- The three hostile receivers of section 5, and one that keeps the headers coming slowly, which ends at the whole-request
  limit; after many endless answers the client still sends (no connection leak).
- Startup: an empty list and valid entries are accepted; `10.0.0`, `10.0.0.0/33`, a host name, `0.0.0.0/0` and `::/0` are
  refused.
- The existing wire contract tests pass unchanged in their new module.

All of this was tried with Spring Boot 4.2.1 and Apache HttpClient 5.6.5 in a throwaway program on 2026-12-31, except
`::/0` and the whole-request limit: the slow-headers receiver already ended at the read timeout there.

## 8. Calls made while writing, open to correction

The move to the DC; the time limits; refusing `/0`; counting only 2xx as delivered; reading no body; no retries;
ignoring the JVM proxy; the setting's name; logging the host name only.

## 9. Delivery

One pull request, "Closes #456", on `fix/456-notification-address-filter`. Security-sensitive: `/code-review high`.
