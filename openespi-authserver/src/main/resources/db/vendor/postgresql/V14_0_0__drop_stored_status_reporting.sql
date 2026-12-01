-- #355 (owner decision D4, #344): drop the reporting objects that treat the stored client_status as the status in
-- force. Since #345 (PR #350) a timed suspension is stored as client_status = 'active' with locked_until set, and
-- the Authorization Server applies the status in force through ClientStatusService, so these objects count a
-- suspended or locked client as active. No code reads them; reporting the status in force in SQL would copy
-- ClientStatusService's rule a second time. v_security_monitoring also reported failure_count, which #353 retired.
--
-- No CASCADE: if anything depends on one of these, the migration fails rather than dropping it silently.

DROP FUNCTION IF EXISTS check_security_violations();
DROP VIEW IF EXISTS v_security_monitoring;
DROP VIEW IF EXISTS v_active_clients;
DROP VIEW IF EXISTS v_active_client_certificates;
DROP INDEX IF EXISTS idx_v_active_clients_status;
