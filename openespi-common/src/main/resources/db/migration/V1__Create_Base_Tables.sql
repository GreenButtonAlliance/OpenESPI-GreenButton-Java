/*
 * OpenESPI Base Schema Migration (Vendor-Neutral)
 * 
 * Copyright (c) 2018-2026 Green Button Alliance, Inc.
 * Licensed under the Apache License, Version 2.0
 *
 * This migration creates the vendor-neutral base tables for the OpenESPI database schema.
 * It includes all tables that do not require vendor-specific column types (BLOB/BINARY/BYTEA).
 * 
 * Excluded tables (handled in vendor-specific V2 migrations):
 * - time_configurations (contains BLOB columns)
 * - usage_points (contains BLOB columns)  
 * - time_configuration_related_links (FK dependency)
 * - usage_point_related_links (FK dependency)
 *
 * Total tables in this migration: 15
 * Compatible with: H2, MySQL, PostgreSQL
 */

-- IdentifiedObject Related Links Table (used by all entities extending IdentifiedObject)
CREATE TABLE identified_object_related_links
(
    identified_object_id CHAR(36) NOT NULL,
    rel                  VARCHAR(255),
    href                 VARCHAR(1024),
    link_type            VARCHAR(255)
);

CREATE INDEX idx_identified_object_related_links ON identified_object_related_links (identified_object_id);


-- Application Information Table
CREATE TABLE application_information
(
    id                              CHAR(36) PRIMARY KEY,
    description                     VARCHAR(255),
    created                         TIMESTAMP NOT NULL,
    updated                         TIMESTAMP NOT NULL,
    published                       TIMESTAMP,
    up_link_rel                     VARCHAR(255),
    up_link_href                    TEXT,
    up_link_type                    VARCHAR(255),
    self_link_rel                   VARCHAR(255),
    self_link_href                  TEXT,
    self_link_type                  VARCHAR(255),

    -- Application specific fields
    data_custodian_application_status VARCHAR(255),
    client_name                     VARCHAR(256),
    client_id                       VARCHAR(255) NOT NULL UNIQUE,
    client_secret                   VARCHAR(1024),
    client_id_issued_at             BIGINT,
    client_secret_expires_at        BIGINT,
    registration_client_uri         TEXT,
    registration_access_token       TEXT,
    software_id                     VARCHAR(256),
    software_version                VARCHAR(255),
    
    -- OAuth2 and Third Party specific fields
    third_party_application_description TEXT,
    third_party_application_status VARCHAR(50),
    third_party_application_type VARCHAR(50),
    third_party_application_use VARCHAR(255),
    third_party_phone VARCHAR(50),
    authorization_server_uri TEXT,
    third_party_notify_uri TEXT,
    authorization_server_authorization_endpoint TEXT,
    authorization_server_registration_endpoint TEXT,
    authorization_server_token_endpoint TEXT,
    data_custodian_bulk_request_uri TEXT,
    data_custodian_resource_endpoint TEXT,
    third_party_scope_selection_screen_uri TEXT,
    third_party_user_portal_screen_uri TEXT,
    logo_uri TEXT,
    client_uri TEXT,
    tos_uri TEXT,
    policy_uri TEXT,
    token_endpoint_auth_method VARCHAR(50),
    data_custodian_scope_selection_screen_uri TEXT,
    data_custodian_id VARCHAR(64),
    response_types                  VARCHAR(255),
    grant_types                     VARCHAR(255),
    application_type                VARCHAR(50),
    jwks_uri                        TEXT,
    sector_identifier_uri           TEXT,
    subject_type                    VARCHAR(50),
    id_token_signed_response_alg    VARCHAR(50),
    id_token_encrypted_response_alg VARCHAR(50),
    id_token_encrypted_response_enc VARCHAR(50),
    userinfo_signed_response_alg    VARCHAR(50),
    userinfo_encrypted_response_alg VARCHAR(50),
    userinfo_encrypted_response_enc VARCHAR(50),
    request_object_signing_alg      VARCHAR(50),
    request_object_encryption_alg   VARCHAR(50),
    request_object_encryption_enc   VARCHAR(50),
    default_max_age                 BIGINT,
    require_auth_time               BOOLEAN              DEFAULT FALSE,
    default_acr_values              VARCHAR(255),
    initiate_login_uri              TEXT,
    request_uris                    TEXT
);

CREATE INDEX idx_application_client_id ON application_information (client_id);
CREATE INDEX idx_application_created ON application_information (created);
CREATE INDEX idx_application_updated ON application_information (updated);

-- Related Links Table for Application Information
CREATE TABLE application_information_related_links
(
    application_information_id CHAR(36) NOT NULL,
    rel                        VARCHAR(255),
    href                       VARCHAR(1024),
    link_type                  VARCHAR(255),
    FOREIGN KEY (application_information_id) REFERENCES application_information (id) ON DELETE CASCADE
);

CREATE INDEX idx_app_info_related_links ON application_information_related_links (application_information_id);

-- Grant Types Table for Application Information
CREATE TABLE application_information_grant_types
(
    application_information_id CHAR(36) NOT NULL,
    grant_type                 VARCHAR(255),
    FOREIGN KEY (application_information_id) REFERENCES application_information (id) ON DELETE CASCADE
);

CREATE INDEX idx_app_info_grant_types ON application_information_grant_types (application_information_id);

-- Scopes Table for Application Information
CREATE TABLE application_information_scopes
(
    application_information_id CHAR(36) NOT NULL,
    scope                      VARCHAR(256),
    FOREIGN KEY (application_information_id) REFERENCES application_information (id) ON DELETE CASCADE
);

CREATE INDEX idx_app_info_scopes ON application_information_scopes (application_information_id);

-- Redirect URIs for Application Information (redirect_uri, maxOccurs unbounded in espi.xsd)
CREATE TABLE application_information_redirect_uris
(
    application_information_id CHAR(36) NOT NULL,
    redirect_uri               VARCHAR(1024),
    FOREIGN KEY (application_information_id) REFERENCES application_information (id) ON DELETE CASCADE
);

CREATE INDEX idx_app_info_redirect_uris ON application_information_redirect_uris (application_information_id);

-- Contacts for Application Information (contacts, maxOccurs unbounded in espi.xsd)
CREATE TABLE application_information_contacts
(
    application_information_id CHAR(36) NOT NULL,
    contact                    VARCHAR(256),
    FOREIGN KEY (application_information_id) REFERENCES application_information (id) ON DELETE CASCADE
);

CREATE INDEX idx_app_info_contacts ON application_information_contacts (application_information_id);

-- Retail Customer Table - Moved to vendor-specific V2 migration files
-- RetailCustomer is an application-specific correlation table (not part of ESPI standard)
-- Table creation moved to V2 vendor files due to auto-increment syntax differences

-- Service Delivery Point Table - Moved to vendor-specific V2 migration files
-- ServiceDeliveryPoint extends Object (not IdentifiedObject) per ESPI 4.0 XSD (espi.xsd:1161)
-- Table creation moved to V2 vendor files due to auto-increment syntax differences

-- Authorization Table
CREATE TABLE authorizations
(
    id                         CHAR(36) PRIMARY KEY ,
    description                VARCHAR(255),
    created                    TIMESTAMP NOT NULL,
    updated                    TIMESTAMP NOT NULL,
    published                  TIMESTAMP,
    up_link_rel                VARCHAR(255),
    up_link_href               VARCHAR(1024),
    up_link_type               VARCHAR(255),
    self_link_rel              VARCHAR(255),
    self_link_href             VARCHAR(1024),
    self_link_type             VARCHAR(255),

    -- Authorization specific fields
    authorized_period_start    BIGINT,
    authorized_period_duration BIGINT,
    published_period_start     BIGINT,
    published_period_duration  BIGINT,
    application_information_id CHAR(36),
    retail_customer_id         CHAR(36),
    access_token               VARCHAR(1024),
    refresh_token              VARCHAR(1024),
    code                       VARCHAR(1024),
    authorization_uri          VARCHAR(1024),
    ap_title                   VARCHAR(255),
    ap_description             TEXT,
    ap_duration                BIGINT,
    scope                      VARCHAR(256),
    token_type                 VARCHAR(50)          DEFAULT 'Bearer',
    expires_in                 BIGINT,
    state                      VARCHAR(256),
    error                      VARCHAR(255),
    error_description          TEXT,
    error_uri                  VARCHAR(1024),
    resource_uri               VARCHAR(1024),
    customer_resource_uri      VARCHAR(1024),
    status                     VARCHAR(50)          DEFAULT 'ACTIVE',
    expires_at                 TIMESTAMP,
    grant_type                 VARCHAR(50),
    response_type              VARCHAR(50),
    third_party                VARCHAR(255),

    FOREIGN KEY (application_information_id) REFERENCES application_information (id) ON DELETE CASCADE
    -- FK constraint for retail_customer_id added in V2 after retail_customers table is created
);

CREATE INDEX idx_authorization_app_id ON authorizations (application_information_id);
CREATE INDEX idx_authorization_customer_id ON authorizations (retail_customer_id);
CREATE INDEX idx_authorization_status ON authorizations (status);
CREATE INDEX idx_authorization_expires_at ON authorizations (expires_at);
CREATE INDEX idx_authorization_created ON authorizations (created);
CREATE INDEX idx_authorization_updated ON authorizations (updated);

-- Related Links Table for Authorizations
CREATE TABLE authorization_related_links
(
    authorization_id CHAR(36) NOT NULL,
    rel              VARCHAR(255),
    href             VARCHAR(1024),
    link_type        VARCHAR(255),
    FOREIGN KEY (authorization_id) REFERENCES authorizations (id) ON DELETE CASCADE
);

CREATE INDEX idx_authorization_related_links ON authorization_related_links (authorization_id);

-- Reading Type Table (Independent - no foreign key dependencies)
CREATE TABLE reading_types
(
    id                      CHAR(36) PRIMARY KEY ,
    description             VARCHAR(255),
    created                 TIMESTAMP NOT NULL,
    updated                 TIMESTAMP NOT NULL,
    published               TIMESTAMP,
    up_link_rel             VARCHAR(255),
    up_link_href            VARCHAR(1024),
    up_link_type            VARCHAR(255),
    self_link_rel           VARCHAR(255),
    self_link_href          VARCHAR(1024),
    self_link_type          VARCHAR(255),

    -- Reading type specific fields (in ESPI 4.0 XSD sequence order)
    accumulation_behaviour  VARCHAR(50),
    commodity               VARCHAR(50),
    consumption_tier        VARCHAR(50),
    currency                VARCHAR(3),
    data_qualifier          VARCHAR(50),
    default_quality         VARCHAR(50),
    flow_direction          VARCHAR(50),
    interval_length         BIGINT,
    kind                    VARCHAR(50),
    phase                   VARCHAR(50),
    power_of_ten_multiplier VARCHAR(50),
    time_attribute          VARCHAR(50),
    tou                     VARCHAR(50),
    uom                     VARCHAR(50),
    cpp                     VARCHAR(50),
    interharmonic_numerator DECIMAL(38,0),
    interharmonic_denominator DECIMAL(38,0),
    measuring_period        VARCHAR(50),
    argument_numerator      DECIMAL(38,0),
    argument_denominator    DECIMAL(38,0)
);

CREATE INDEX idx_reading_type_kind ON reading_types (kind);
CREATE INDEX idx_reading_type_commodity ON reading_types (commodity);
CREATE INDEX idx_reading_type_uom ON reading_types (uom);
CREATE INDEX idx_reading_type_created ON reading_types (created);
CREATE INDEX idx_reading_type_updated ON reading_types (updated);

-- Related Links Table for Reading Types
CREATE TABLE reading_type_related_links
(
    reading_type_id CHAR(36) NOT NULL,
    rel             VARCHAR(255),
    href            VARCHAR(1024),
    link_type       VARCHAR(255),
    FOREIGN KEY (reading_type_id) REFERENCES reading_types (id) ON DELETE CASCADE
);

CREATE INDEX idx_reading_type_related_links ON reading_type_related_links (reading_type_id);

-- Subscription Table (application-specific entity, NOT an ESPI resource)
-- Does not extend IdentifiedObject - no self_link, up_link, or timestamps
CREATE TABLE subscriptions
(
    id                             CHAR(36) PRIMARY KEY,

    -- Subscription specific fields
    hashed_id                      VARCHAR(64),

    -- Foreign key relationships
    application_information_id     CHAR(36) NOT NULL,
    -- A subscription has no independent lifecycle: it is always backed by an authorization
    -- (the aggregate root). One authorization may back two subscriptions (energy + customer/PII).
    authorization_id               CHAR(36) NOT NULL,
    -- NULL only for a Bulk Subscription, which belongs to no RetailCustomer (#202)
    retail_customer_id             CHAR(36),

    FOREIGN KEY (application_information_id) REFERENCES application_information (id) ON DELETE CASCADE,
    FOREIGN KEY (authorization_id) REFERENCES authorizations (id) ON DELETE CASCADE
    -- FK constraint for retail_customer_id added in V2 after retail_customers table is created
);

CREATE INDEX idx_subscription_retail_customer ON subscriptions (retail_customer_id);
CREATE INDEX idx_subscription_application ON subscriptions (application_information_id);
CREATE INDEX idx_subscription_authorization ON subscriptions (authorization_id);

-- Batch List Table - Moved to vendor-specific V2 migration files
-- BatchList is a simple operational entity (NOT an ESPI resource)
-- Does NOT extend IdentifiedObject, uses Long ID with auto-increment
-- Table creation moved to V2 vendor files due to auto-increment syntax differences