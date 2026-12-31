---
paths:
  - "**/db/**"
  - "**/domain/**/*.java"
---

# Flyway migrations

Flyway manages database schema migrations. The DC and TP share one version sequence: V1 and V3 (common), V2 (common, per vendor), V4 (handoff nonces, DC only), V5 and V6 (common), V7 (TP only).
- **Shared scripts**: `openespi-common/src/main/resources/db/migration/` - `V1__Create_Base_Tables.sql`, `V3__Create_additiional_Base_Tables.sql`, `V5__Add_authorization_correlation_id.sql`, `V6__Add_authorization_client_registration_id.sql`
- **Vendor-specific scripts**: `openespi-common/src/main/resources/db/vendor/{mysql,postgres,h2}/V2__*_Specific_Tables.sql`
- **Handoff**: `openespi-handoff/src/main/resources/db/migration/V4__Create_Handoff_Nonces.sql`, used by the DC only
- **Third Party**: `openespi-thirdparty/src/main/resources/db/thirdparty/{mysql,postgres,h2}/V7__Create_subscription_feed_fetches.sql` (#89) runs after the common scripts; V7 is reserved for it in the shared version sequence (V4 is the handoff nonces, used by the DC only)
- **Authorization Server**: has its own Flyway scripts under `openespi-authserver/src/main/resources/db/vendor/`; these currently diverge by vendor (MySQL V6 is `.disabled` and there is no MySQL V3; see #145). V4 and V5 were deleted by #407 and are not reused. The PostgreSQL set applies in full on a fresh database and `PostgreSqlTestcontainersIntegrationTest` runs it (#152)
- **Run migrations**: Automatically on application startup with `spring.flyway.enabled=true`

When adding or modifying an entity, update the Flyway migration scripts to match its JPA definition.

**Until the initial release, every database is modifiable in place** (owner decision, 2026-12-07). Nothing has been released or deployed, so the Flyway migrations of every module (common, DC, TP, AS, handoff; every vendor) may be edited in place to fix a wrong definition: correct the migration that introduced it instead of adding a later migration that repairs existing rows. An existing database then fails Flyway validation (checksum mismatch) and is dropped and recreated; never `flyway repair` it, which would keep the old definition. After the initial release this no longer holds: applied migrations are never edited, and changes go in new migrations.

Known defect: five orphaned `*_related_links` tables are still created in the vendor V2 scripts.
