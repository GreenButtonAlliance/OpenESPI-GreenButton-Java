-- #351: the client management columns MySQL and PostgreSQL have had since their V2, which the H2 schema
-- skipped (#145). Creating a client writes them, and the client list and detail read them, so on H2 a create
-- failed after the client was saved. Same names, defaults and values as MySQL and PostgreSQL; only the columns
-- the admin client API (/admin/oauth2/clients) uses, not the rest of V2.

ALTER TABLE oauth2_registered_client ADD COLUMN espi_version varchar(10) DEFAULT '4.0';
ALTER TABLE oauth2_registered_client ADD COLUMN security_level varchar(20) DEFAULT 'standard';
ALTER TABLE oauth2_registered_client ADD CONSTRAINT ck_oauth2_registered_client_security_level
    CHECK (security_level IN ('standard', 'high', 'maximum'));
ALTER TABLE oauth2_registered_client ADD COLUMN rate_limit_per_minute int DEFAULT 100;
ALTER TABLE oauth2_registered_client ADD COLUMN max_concurrent_sessions int DEFAULT 5;
ALTER TABLE oauth2_registered_client ADD COLUMN created_by varchar(100) DEFAULT 'system';
ALTER TABLE oauth2_registered_client ADD COLUMN last_used_at timestamp DEFAULT NULL;

ALTER TABLE espi_application_info ADD COLUMN espi_version varchar(10) DEFAULT '4.0';
ALTER TABLE espi_application_info ADD COLUMN security_classification varchar(20) DEFAULT 'internal';
ALTER TABLE espi_application_info ADD CONSTRAINT ck_espi_application_info_security_classification
    CHECK (security_classification IN ('public', 'internal', 'confidential', 'restricted'));
ALTER TABLE espi_application_info ADD COLUMN certification_status varchar(30) DEFAULT 'self_certified';
ALTER TABLE espi_application_info ADD CONSTRAINT ck_espi_application_info_certification_status
    CHECK (certification_status IN ('self_certified', 'third_party_certified', 'gba_certified'));
ALTER TABLE espi_application_info ADD COLUMN business_category varchar(100) DEFAULT NULL;
ALTER TABLE espi_application_info ADD COLUMN service_territory varchar(200) DEFAULT NULL;
