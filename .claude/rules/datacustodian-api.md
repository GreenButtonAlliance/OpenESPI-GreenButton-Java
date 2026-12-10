---
paths:
  - "openespi-datacustodian/src/**"
  - "openespi-common/src/main/java/**/common/scope/**"
---

# Data Custodian ESPI REST API

REST controllers are in `openespi-datacustodian/src/main/java/org/greenbuttonalliance/espi/datacustodian/web/`:
- **web/api/** - ESPI RESTful API endpoints. GET-only (feed + entry) for ApplicationInformation, Authorization, Customer, CustomerAccount, UsagePoint, MeterReading, ReadingType, IntervalBlock, UsageSummary, ElectricPowerQualitySummary, plus `Batch/Subscription/{id}` (#279: `UsageSubscriptionController` + `SubscriptionFeedAssembler`, one feed of the subscription's usage data; access via `ScopeResolver.canReadSubscription`; its customer counterpart `CustomerSubscriptionController` for `Batch/RetailCustomer/{id}` comes with #313). The six usage resources are thin controllers on the E1 resource engine (#187): `ResourceEngine` serves any resource described by a `UsageResource` (the six descriptors are in `UsageResources`). `web/api/scope/` holds `ScopeResolver`, `ResourceScope`, `EspiQueryOptions` (`ResourceScope`/`EspiQueryOptions` not yet wired into the per-resource controllers).
- **web/custodian/** - Data custodian admin portal (home, BatchList notification send, settings)
- **web/customer/** - Retail customer portal; most classes here are original legacy code with `@Controller` commented out
- **web/authorize/** - Customer authorization (per-FB consent) screen delegated from the AS
- **internal/backchannel/** - AS→DC subscription-provisioning back-channel

## Current state
See the #255 roadmap for priorities, and epic #119 "Remediation: ESPI REST controller modernization" for the controller work.
- All write endpoints (POST/PUT/DELETE) were deliberately removed in #166 and are deferred.
- Not yet implemented: `Batch/Bulk`, `Batch/RetailCustomer`, `Subscription/{id}`, RetailCustomer-scoped URIs, LocalTimeParameters, ReadServiceStatus, and the CustomerAgreement/ServiceSupplier/ServiceLocation/Meter/EndDevice/Statement/ProgramIdMappings endpoints.
- **No resource is addressed through `/Subscription/{id}/...`** (#290). A Subscription is tied to one access token and Authorization, so such an href would change with every grant, violating REQ.21.6.1.1.6's unique, repeatable identifiers (owner ruling, CMDTest#1036). Usage resources are served and linked only in the ROOT form (`UsagePoint/{id}`, `MeterReading/{id}`, ...) and the RetailCustomer XPath collections (`RetailCustomer/{retailCustomerId}/UsagePoint/{id}/MeterReading`, `.../MeterReading/{id}/IntervalBlock`, `.../UsageSummary`, `.../ElectricPowerQualitySummary`). `Batch/Subscription/{id}` takes nothing after the id.
- Row-level access (#286): `web/api/SubscriptionAccess.reader(auth)` is the one place the usage controllers ask which rows a token may read. The DataCustodian admin reads every row; a customer token the rows of its own subscription (`resourceURI`): the UsagePoints its commodity FBs cover and their MeterReadings, IntervalBlocks and ReadingTypes, and those UsagePoints' summaries (any UsagePoint's in the subscription for a token with summary FBs only); IntervalBlocks and summaries within its `HistoryLength` (`Grants.withinHistory`, the same ceiling as `Batch/Subscription`). Any other token gets 403. A root collection holds the reader's rows; a root entry it may not read is 404. A RetailCustomer XPath path is 403 unless the token's own retail customer. `/Customer` and `/CustomerAccount` stay DataCustodian admin only until the customer-scoped paths exist (#291).
- Atom links: `web/api/UsageEntries` builds every usage entry, the same in `Batch/Subscription`, the root and XPath feeds and read on its own (`BaseExportService.buildEntry`): `self` and `up` (its root collection), and the `related` links of the GBA model's `<<link>>` associations, both ends, per DataSDK `REQ21_atom-link-matrix.md`. A UsagePoint links its LocalTimeParameters, and its MeterReadings and summaries each as an `espi-entry` link plus an `espi-feed` link to the XPath collection; a MeterReading its ReadingType, its UsagePoint and its IntervalBlocks (likewise); an IntervalBlock its MeterReading; a summary its UsagePoint; a ReadingType its MeterReadings; a LocalTimeParameters (in `Batch/Subscription`) its UsagePoints. Reverse links are always entries; links to children name only those the token may read. Link types are `espi-...` for usage and `cust-...` for customer resources (`BaseExportService.linkTypePrefix`). The usage feeds do not yet apply the `published-*`/`updated-*` query parameters (only `Batch/Subscription` does).
- ESPI defines no pagination: a customer token's feeds hold every entry it may read. The `limit`/`offset` parameters on the root collections apply to the DataCustodian admin only: a non-ESPI admin convenience, not part of the API a Third Party uses.
- FB gates (#187): `ResourceFbPolicy` + `EspiResource` (openespi-common `common/scope/`, beside `FunctionBlock`) say which Function Blocks each resource needs; usage resources FB_4 + a commodity FB, `Batch/Subscription` FB_4 + an electricity/gas/water FB, customer resources FB_51 + their own FB (FB_71 for Statement), `Batch/RetailCustomer` FB_51. The customer endpoints (#313) are to be built on the engine.

## REST Controller Development
- Controllers in `openespi-datacustodian` implement ESPI REST API
- Use `@RestController` and `@RequestMapping` annotations
- New ESPI resource endpoints should be built on the E1 resource engine (#187) rather than as new per-resource controllers
- FB-to-resource gating has a single source of truth - `ResourceFbPolicy` / `EspiResource` (openespi-common `common/scope/`); `SecurityConfiguration`'s URL gates and `SubscriptionAccess`'s grants read it - do not duplicate FB rules in controllers or security config
- Legacy controllers (`Long` ids, field `@Autowired`, commented-out bodies) remain in DC `web/customer/`, `web/custodian/RetailCustomerController`, `UploadController`, and most of openespi-thirdparty `web/`; port or delete them, do not copy their patterns
