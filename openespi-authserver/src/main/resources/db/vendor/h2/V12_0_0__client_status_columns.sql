-- #345: a client's status and lock, which the Authorization Server now checks at client authentication,
-- the authorization endpoint and introspection (ClientStatusService). MySQL and PostgreSQL have had these
-- columns since their V2; the H2 schema skipped V2 (#145), so a status change failed there, and so would
-- the check. Same names, defaults and values as MySQL and PostgreSQL; only the
-- columns the status check and PUT /api/v1/oauth2/clients/{clientId}/status use, not the rest of V2.

ALTER TABLE oauth2_registered_client ADD COLUMN client_status varchar(20) DEFAULT 'active';
ALTER TABLE oauth2_registered_client ADD CONSTRAINT ck_oauth2_registered_client_status
    CHECK (client_status IN ('active', 'suspended', 'revoked'));
ALTER TABLE oauth2_registered_client ADD COLUMN locked_until timestamp DEFAULT NULL;
ALTER TABLE oauth2_registered_client ADD COLUMN updated_by varchar(100) DEFAULT 'system';
