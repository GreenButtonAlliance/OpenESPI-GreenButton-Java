-- Reporting views and security monitoring for ESPI 4.0 Authorization Server
-- PostgreSQL Implementation
--
-- GHSA-3cmg-wcwf-cfx7: this migration used to register five demo OAuth clients with secrets written here
-- ({noop}, so published with the source), and sample consents, audit entries and metrics for them. They are
-- removed from the migration itself rather than deleted by a later one: no Authorization Server has been released
-- or deployed, so no database needs repairing (owner decision, 2026-12-07). Flyway therefore refuses to start
-- (checksum mismatch for 3.0.0) on a database created by the old version of this file: drop and recreate the
-- Authorization Server database. Do not run `flyway repair` instead: it would keep the demo clients.
-- The file name is kept so that the version and description stay the same.
--
-- V14_0_0 drops v_active_clients, v_security_monitoring, check_security_violations() and
-- idx_v_active_clients_status again; v_client_usage_summary and the other two indexes remain. Removing them here
-- instead is part of the baseline (#389).

-- Create views for common reporting queries
CREATE VIEW v_active_clients AS
SELECT
    c.client_id,
    c.client_name,
    c.client_status,
    c.security_level,
    c.espi_version,
    c.last_used_at,
    c.rate_limit_per_minute,
    c.max_concurrent_sessions,
    e.business_category,
    e.certification_status,
    e.service_territory
FROM oauth2_registered_client c
LEFT JOIN espi_application_info e ON c.client_id = e.client_id
WHERE c.client_status = 'active';

CREATE VIEW v_client_usage_summary AS
SELECT
    m.client_id,
    c.client_name,
    AVG(m.total_requests) as avg_daily_requests,
    AVG(m.successful_requests) as avg_successful_requests,
    AVG(m.failed_requests) as avg_failed_requests,
    AVG(m.avg_response_time_ms) as avg_response_time,
    SUM(m.unique_users_served) as total_unique_users,
    MAX(m.metric_date) as last_metric_date
FROM oauth2_client_metrics m
JOIN oauth2_registered_client c ON m.client_id = c.client_id
WHERE m.metric_date >= CURRENT_DATE - INTERVAL '30 days'
GROUP BY m.client_id, c.client_name;

-- Create view for security monitoring
CREATE VIEW v_security_monitoring AS
SELECT
    c.client_id,
    c.client_name,
    c.security_level,
    c.failure_count,
    c.locked_until,
    c.last_used_at,
    COUNT(al.id) FILTER (WHERE al.success = FALSE AND al.event_timestamp >= CURRENT_DATE - INTERVAL '24 hours') as failed_attempts_24h,
    COUNT(al.id) FILTER (WHERE al.event_timestamp >= CURRENT_DATE - INTERVAL '24 hours') as total_attempts_24h,
    MAX(al.event_timestamp) FILTER (WHERE al.success = FALSE) as last_failure_timestamp
FROM oauth2_registered_client c
LEFT JOIN oauth2_audit_log al ON c.client_id = al.client_id
WHERE c.client_status = 'active'
GROUP BY c.client_id, c.client_name, c.security_level, c.failure_count, c.locked_until, c.last_used_at;

-- Create function for automated security monitoring
CREATE OR REPLACE FUNCTION check_security_violations()
RETURNS TABLE (
    client_id VARCHAR(100),
    violation_type VARCHAR(50),
    violation_count BIGINT,
    recommended_action VARCHAR(200)
) AS $$
BEGIN
    RETURN QUERY
    SELECT
        c.client_id,
        'excessive_failures'::VARCHAR(50) as violation_type,
        COUNT(al.id) as violation_count,
        'Consider temporarily suspending client'::VARCHAR(200) as recommended_action
    FROM oauth2_registered_client c
    JOIN oauth2_audit_log al ON c.client_id = al.client_id
    WHERE al.success = FALSE
      AND al.event_timestamp >= CURRENT_TIMESTAMP - INTERVAL '1 hour'
      AND c.client_status = 'active'
    GROUP BY c.client_id
    HAVING COUNT(al.id) > 10

    UNION ALL

    SELECT
        c.client_id,
        'rate_limit_exceeded'::VARCHAR(50) as violation_type,
        COUNT(tu.id) as violation_count,
        'Review rate limiting configuration'::VARCHAR(200) as recommended_action
    FROM oauth2_registered_client c
    JOIN oauth2_token_usage tu ON c.client_id = tu.client_id
    WHERE tu.usage_timestamp >= CURRENT_TIMESTAMP - INTERVAL '1 minute'
      AND c.client_status = 'active'
    GROUP BY c.client_id, c.rate_limit_per_minute
    HAVING COUNT(tu.id) > c.rate_limit_per_minute;
END;
$$ LANGUAGE plpgsql;

-- Add final audit entry for this migration
INSERT INTO oauth2_audit_log (event_type, client_id, principal_name, success, additional_data)
VALUES ('schema_migration', 'system', 'migration', TRUE,
        jsonb_build_object('version', 'V3_0_0', 'description', 'Added reporting views and security monitoring',
                          'migration_timestamp', NOW()));

-- Create indexes for the new views (PostgreSQL automatically creates indexes for materialized views)
CREATE INDEX IF NOT EXISTS idx_v_active_clients_status ON oauth2_registered_client (client_status) WHERE client_status = 'active';
CREATE INDEX IF NOT EXISTS idx_audit_log_timestamp_success ON oauth2_audit_log (event_timestamp, success);
CREATE INDEX IF NOT EXISTS idx_token_usage_timestamp_client ON oauth2_token_usage (usage_timestamp, client_id);
