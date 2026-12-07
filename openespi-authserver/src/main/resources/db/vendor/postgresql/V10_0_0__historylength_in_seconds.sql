-- #284: HistoryLength in an ESPI scope is a number of SECONDS (REQ.21.6.1.2.1, REQ.21.4.2.1.3.3).
-- The V1 seed data uses a month count (HistoryLength=13 with BlockDuration=monthly), which a REQ.21 Data
-- Custodian reads as 13 seconds. This migration converts the seeded rows (written as a repair before migrations
-- could be edited in place until the initial release; folding it into V1 is part of the baseline, #389):
--   HistoryLength=13 -> 34128000 (395 days, about 13 months)
--   HistoryLength=7  -> 604800   (7 days; the daily rows came from V3's former demo clients, so this
--                                 conversion no longer finds any, and #389 removes it)
-- (?![0-9]) keeps longer values (e.g. HistoryLength=130) unchanged. Audit log rows are history and stay as written.

UPDATE oauth2_registered_client
SET scopes = regexp_replace(
        regexp_replace(scopes, 'HistoryLength=13(?![0-9])', 'HistoryLength=34128000', 'g'),
        'HistoryLength=7(?![0-9])', 'HistoryLength=604800', 'g')
WHERE scopes ~ 'HistoryLength=(13|7)(?![0-9])';

UPDATE espi_application_info
SET scope = regexp_replace(
        regexp_replace(scope, 'HistoryLength=13(?![0-9])', 'HistoryLength=34128000', 'g'),
        'HistoryLength=7(?![0-9])', 'HistoryLength=604800', 'g')
WHERE scope ~ 'HistoryLength=(13|7)(?![0-9])';

UPDATE oauth2_consent_details
SET scopes_consented = regexp_replace(
        regexp_replace(scopes_consented, 'HistoryLength=13(?![0-9])', 'HistoryLength=34128000', 'g'),
        'HistoryLength=7(?![0-9])', 'HistoryLength=604800', 'g')
WHERE scopes_consented ~ 'HistoryLength=(13|7)(?![0-9])';
