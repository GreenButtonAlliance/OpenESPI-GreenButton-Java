# #372 Resource ids: custodian namespace and business-key UUID v5 names — design

**Issue:** #372 (overlaps #281, which keeps the Atom `<entry>` work). **Size:** a project. **Status:** builder-checked; for the owner's approval.

## Intent

Every ESPI resource `<id>` must be a version 5 UUID that is **unique, repeatable and permanent**, with a matching
`rel="self"` href (REQ.21.6.1.1.6). The procedure is the GBA page
[Generating Persistent UUIDs](https://www.greenbuttonalliance.org/generating-persistent-uuids): a custodian
namespace (`v5(DNS, <custodian domain>)`), and each id built in it from a stable business key.

ESPI allows v3 or v5. GBA CMD certification accepts **only v5**, so **no v4 anywhere**, feed ids included.

Today only RetailCustomer follows this (#368). Everything else gets:
- a random v4 (the `IdentifiedObject` constructor default, three customer services, the DC Authorization);
- a v5 of an href in the shared public DNS namespace (the sample seed, feed ids);
- a time-salted v5 that never repeats (`generateSubscriptionId`: Subscription, CustomerAccount, the DTO export entries).

This must land **before #313** (the customer endpoints) **and before any deployment**, so no id is ever published in
the old form. Nothing has been released, so existing ids are simply re-keyed; there is no compatibility path.

## Goals

1. **One rule for every ESPI resource id.** `v5(custodianNamespace, "<Type>:" + nameSecret + ":" + key)`:
   - the custodian namespace and the name secret are #368's `espi.ids.custodian-domain` and `espi.ids.name-secret`;
   - `<Type>` is the ESPI resource name;
   - `key` is that resource's documented business key (table below).
2. **A random id is no longer possible.** `IdentifiedObject` loses its random default; persisting a resource without
   an id fails immediately.
3. **No timestamp of the request, random value, title or URL is part of any name.** The time-salted
   `generateSubscriptionId` and the href-based `generateEspiId` disappear for resource ids.
4. **Repeatable for the same inputs; new for a new event.** A new grant gives a new Authorization and Subscription;
   the same grant derived again gives the same ids. The same MeterReading and interval start give the same
   IntervalBlock id.
5. **Feed ids** are v5 in the custodian namespace too (built from the feed's own href, with the secret). Feed ids
   need not be repeatable, but must be v5.
6. **Tests prove, for every resource:** version 5, lowercase, repeatable for the same key, different for a different
   key, different for another custodian domain, and different for another secret.

## Non-goals

- **The Atom `<entry>` on single-resource endpoints:** stays in #281 (owner decision).
- **Creating the Authorization and Subscription (Bulk) for client access tokens and registration access tokens:**
  ESPI requires one for every such token, but today the AS calls the DC only for authorization_code grants. #372
  defines and tests their **id rule only**; #202 (client access token) and #251 (registration access token) create
  them using it (owner decision, recorded on both issues).
- **Storing each resource's business key** (approach B): added when the first importer exists.
- **Importers** from the utility's systems: none exist yet. #372 defines the key each importer must supply.
- **Child tables that are not ESPI resources** (no `IdentifiedObject`, no `atom:id`): LineItem,
  ServiceDeliveryPoint, PnodeRef, AggregatedNodeRef, BatchList (`Long` key). Unchanged.
- **Non-ESPI ids:** the OAuth `state` (`StateServiceImpl`), the AS's own user, client and handoff correlation ids,
  and the Third Party's fetch log (`SubscriptionFeedFetchEntity`). They are never published as an ESPI `<id>`.

## Anti-goals

- A business key recoverable from a published id (hence the secret on every name).
- An id that changes after it is published: ids are computed once, at creation, and stored.
- Any v4, or any v5 of a timestamp, title or URL as a resource id.
- A rule that differs between resources without a reason.

## Constraints

- Lowercase UUIDs; example ids in code, tests and docs at least 48 bits (CLAUDE.md).
- The secret and the business keys never appear in a log line, message, `toString()`, ESPI XML or link (#368 rule,
  extended to every key).
- **The secret is permanent** once ids are published: changing it changes every id. The deployment docs say so.
- openespi-authserver does not depend on openespi-common. Anything the AS must supply (a grant key) travels over the
  existing back-channel as a plain value.

## Approaches

- **A. One generator, a method per resource, the caller supplies the key (chosen by the owner).**
  - `CustodianIdGenerator` gets one method per resource; each builds the name above.
  - Creation sites call it.
  - Resources without a stored natural key take a documented key from their creator: the future importer passes the
    utility's number, the sample seed fixed sample keys.
  - The id is stored, the key is not. No schema change.
  - Follows the RetailCustomer pattern (#368).
- **B. As A, plus a stored `source_key` column on every resource.** Gives lookup by key, duplicate-free re-import and
  re-derivation checks, but needs Flyway migrations for ~20 tables on three vendors, for importers that do not exist
  yet. Deferred until an importer exists.
- **C. Ids computed automatically at persist from each entity's own fields (an entity listener).** Dropped: seven
  resources have no field to compute from, and an id that depends on mutable fields at save time fails silently.

## Owner decisions (2026-12-05)

- Approach A.
- **The name secret is part of every id's name**, as RetailCustomer's is (#368). Without it, keys from small sets
  (account, meter serial and service point numbers) could be recovered by hashing candidates, leaking customer
  identifiers to a Third Party granted only energy data.
- The Atom `<entry>` work stays in #281.
- Client and registration access tokens: the rule only; #202 and #251 create the records.
- **Meter and EndDevice:** keyed by the utility's device or asset id, not `serialNumber` (serial numbers repeat
  across manufacturers). A swapped device is a different physical device, so it is a new resource with a new id;
  the old device keeps its own. Linking a Meter or EndDevice to the UsagePoint it serves is a schema change, already
  open as openADE-Task-Force #1 (schema changes go to the OpenADE Task Force since the GBA fork from NAESB).
- **CustomerAccount and CustomerAgreement are qualified by their ServiceSupplier**, always. Most deployments have
  one supplier, but a ServiceSupplier's `kind` may be `utility`, `retailer` (deregulated markets) or `other` (e.g. a
  DER or renewable energy certificate supplier), each with its own billing system, so account and agreement numbers
  can repeat across suppliers. Qualifying from the start means adding a supplier later never collides with a
  published id.
- **ServiceSupplier key is `{scheme}:{number}`:**
  - `eia:{EIA utility number}` for a US electric utility or retailer. It is publicly assigned and stable, and would
    change only with an ownership change. Even then, published ids do not change, because ids are stored, and
    accounts use the stored supplier id. A new number matters only for a new supplier record.
  - Otherwise a registry id such as `mrets:{id}`, or `utility:{the utility's own code}`.
  - The scheme prefix keeps numbering systems from colliding. `issuerIdentificationNumber`, an ISO/IEC 7812
    financial-transaction prefix, is not used.
- **MeterReading is keyed by its channel**, `{UsagePoint id}:{channel key}`, not by its ReadingType:
  - A UsagePoint has several MeterReading–ReadingType pairs, one per meter data channel, and a ReadingType may be
    shared by several MeterReadings, so a ReadingType-based key could repeat.
  - The MeterReading id is the parent of every IntervalBlock id: correcting a ReadingType must not re-key the
    channel's whole interval history.
  - The channel key is the logical channel at the service point, so a meter exchange continues the same
    MeterReading.

## Naming scheme

Name = `"<Type>:" + nameSecret + ":" + key`, in the custodian namespace. Where the key contains another resource's
id, it is that id's lowercase string. Instants are ISO-8601 UTC (`Instant.toString()`), or the entity's epoch
seconds where the field is a `Long`.

| Resource | `<Type>` | Key | Source |
|---|---|---|---|
| RetailCustomer | `RetailCustomer` | `partyId` | unchanged (#368) |
| Authorization | `Authorization` | the grant key: authorization_code → `correlationId`; client or registration access token → the AS's own record id for that token issuance (#202, #251) | per token issuance; a refresh keeps it |
| Subscription | `Subscription` | `{Authorization id}:{kind}`, kind `energy`, `customer` or `bulk` | derived |
| ApplicationInformation | `ApplicationInformation` | the Third Party's `clientId` | stored field |
| UsagePoint | `UsagePoint` | the utility's service point key | supplied by the creator |
| ReadingType | `ReadingType` | the utility's reading type key | supplied by the creator |
| MeterReading | `MeterReading` | `{UsagePoint id}:{channel key}`: the meter data management system's identifier for the logical data channel at the service point | channel key supplied by the creator |
| IntervalBlock | `IntervalBlock` | `{MeterReading id}:{interval start}` | derived (the GBA page's rule) |
| UsageSummary | `UsageSummary` | `{UsagePoint id}:{series key}:{billing period start}`. The series key (e.g. `billing`, `billing-tariff-a`) keeps summaries that start together apart. The period's length is not in the key: it varies with the fixed billing date and grows while the period is current, and the id must not change with it (owner, PR #383 review). CMD Certification requires a `billingPeriod`, so a UsageSummary without one is refused and gets no id (#381) | series key supplied by the creator |
| ElectricPowerQualitySummary | `ElectricPowerQualitySummary` | `{UsagePoint id}:{series key}:{summary interval start}`, the series key e.g. `epqs-daily`, `epqs-monthly`. As for UsageSummary, the interval's length is not in the key. The CMD `billingPeriod` rule is UsageSummary's only; here espi.xsd itself requires `summaryInterval` and its `start`, so a summary without a start is schema-invalid. The id methods take the start as a primitive `long`, so the importer must refuse such a summary, naming the field, before it asks for an id (#381) | series key supplied by the creator |
| LocalTimeParameters (TimeConfiguration) | `LocalTimeParameters` | the utility's time configuration key | supplied by the creator |
| Customer | `Customer` | the utility's customer number | supplied by the creator |
| CustomerAccount | `CustomerAccount` | `{ServiceSupplier id}:{accountId}` | stored field, qualified by its supplier |
| CustomerAgreement | `CustomerAgreement` | `{ServiceSupplier id}:{agreementId}` | stored field, qualified by its supplier |
| ServiceLocation | `ServiceLocation` | the utility's premise or location key | supplied by the creator |
| ServiceSupplier | `ServiceSupplier` | `{scheme}:{number}`: `eia:{EIA utility number}` for a US electric utility or retailer; a registry id (e.g. `mrets:{id}`) or `utility:{the utility's own code}` otherwise | supplied by the creator |
| Meter | `Meter` | the utility's device or asset id | supplied by the creator |
| EndDevice | `EndDevice` | the utility's device or asset id | supplied by the creator |
| Statement | `Statement` | `{CustomerAccount id}:{issue date-time}` | derived |
| ProgramDateIdMappings | `ProgramDateIdMappings` | the utility's mapping key | supplied by the creator |
| Feed (not a resource) | `Feed` | the feed's self href | per request; need not repeat |

- **Uniqueness across resources:** the `<Type>` prefix keeps a Meter and an EndDevice with the same device id, or
  any two types with equal keys, apart.
- **Keys come from the utility's systems; they are not stored** (approach A). Because v5 is repeatable, an importer
  finds an existing resource by computing its id again from the key it already holds: e.g. the next day's interval
  data computes the MeterReading id from the UsagePoint id and the channel key, then each IntervalBlock id from that
  and the interval start, so a block already present is recognised and replaced, not duplicated.
- **A key that contains a parent id uses the stored parent id**, never a recomputed one: a CustomerAccount takes its
  ServiceSupplier's stored id.
- **Uniqueness under parents:** child keys contain the parent id, so the same interval start under two MeterReadings,
  or the same billing period under two UsagePoints, gives different ids.
- **Supplied keys** are validated like `partyId` (#368):
  - invisible characters stripped at both ends;
  - blank, too long (64 characters, the `party_id` limit unless a table needs longer), or an inside space or control
    character → `IllegalArgumentException`;
  - never logged.

## Where ids are assigned

- **`IdentifiedObject`:** the no-arg constructor leaves `id` null; persisting a null id fails (a JPA `@PrePersist`
  check with a clear message, or Hibernate's own "ids must be manually assigned").
- **The DC's Authorization and Subscription:** `SubscriptionProvisioningServiceImpl` uses `authorizationId(correlationId)`
  and `subscriptionId(authorizationId, kind)`. Provisioning is already idempotent by `correlationId`.
- **The DC sample seed** (`LocalSampleDataSeedRunner`): fixed sample keys through the generator instead of hrefs,
  e.g. `utility:sample-utility` for the supplier, `sample-service-point-1`, `sample-channel-1`. Runbook URLs that
  hard-code the sample ids are updated.
- **Customer services:** the dead `if (getId() == null)` branches use the generator with the key from the table:
  CustomerAccount and CustomerAgreement their stored number qualified by the stored ServiceSupplier id (the
  time-salted CustomerAccount call goes); Customer, ServiceLocation, ServiceSupplier, Meter and EndDevice a key from
  the caller (a `save` that receives an entity without an id and has no key fails).
- **Feed ids** (`BaseExportService`) use the custodian generator.
- **`DtoExportServiceImpl` / `DtoExportServiceFacade`:** no live caller. Their entry ids become the stored entity id
  and their feed ids the feed rule (or the dead methods are deleted; left to the builder).
- **`EspiIdGeneratorService`:** keeps only the plain `uuid5(namespace, name)` primitive. `generateEspiId`,
  `generateEntityId` and `generateSubscriptionId` are removed; their callers move to `CustodianIdGenerator`.
- **The Third Party** builds ids for its own records (e.g. its copy of an Authorization, today
  `generateEntityId("ThirdPartyAuthorization", ...)`) with its own `CustodianIdGenerator` (TP domain and secret,
  already configured since #368), with no timestamp. Ids it reads from a DC are kept as the DC sent them.

## Tests

- **`CustodianIdGeneratorTest`**, for every method:
  - version 5, lowercase;
  - the same key gives the same id;
  - a different key, custodian domain or secret gives a different id;
  - golden values for one fixed domain, secret and key per resource, so an accidental change of rule fails.
- **Two grants of the same client and customer** get different Authorization and Subscription ids; the same
  `correlationId` provisioned twice gives the same ones.
- **Two IntervalBlocks** with the same start under different MeterReadings get different ids; the same MeterReading
  and start give the same id.
- **Persisting an `IdentifiedObject` subclass without an id fails.**
- **No secret or key** appears in an exception message or `toString()`.
- **The ~270 test constructions** that relied on the random default get ids from a test helper (`TestIds`, a fixed
  test domain and secret).

## Calls made after the builder check (author's, for the owner to check)

- **Missing `correlationId`:** the back-channel refuses provisioning without one (400), instead of today's random
  fallback. Every customer authorization is delegated to the DC (#276/#299), so the AS always sends one. This
  touches the security-sensitive back-channel, so the PR's first review is at `high`.
- **Empty key:** a creator with no key (blank, or the stored key field empty) gets an `IllegalArgumentException`,
  never a fallback key. The sample seed sets every key.
- **Key field edited later:** ids are computed once and stored. Before saving, each creator checks whether the
  derived id already exists (as `RetailCustomerFactory` does), so a collision fails clearly instead of overwriting.
  Key fields do not become read-only and the schema does not change.
- **The Third Party's own Authorization rows:** one row per registration and principal, as today. Only the
  generator changes, to the TP's own namespace and secret. One row per grant is not part of #372.
- **Creation paths the design did not list** (`SubscriptionServiceImpl.createSubscription`, the create in
  `AuthorizationServiceImpl`, the TP's placeholder entities): deleted if no live code calls them, otherwise moved
  to the rule.
- **Key length:** derived keys can exceed 64 characters (a parent id alone is 36). The 64-character limit applies
  to a supplied key, the part the utility provides, not to the whole name.

## Left to the builder

- The exact method signatures, and whether the per-resource methods live on `CustodianIdGenerator` or on a small
  `EspiResourceIds` facade over it.
- The null-id guard mechanism (`@PrePersist` or Hibernate's).
- Delete or fix the dead DTO export methods.
- The test helper's shape, and how the 54 test files move onto it.
- Any key length beyond 64 characters a table needs (documented per resource).
