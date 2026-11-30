-- #351: espi_application_info.uuid is NOT NULL on PostgreSQL only (V1); MySQL and H2 have no such column. The
-- admin client API writes the same columns on every database, so on PostgreSQL the uuid gets a default instead
-- of being written. gen_random_uuid() is built in since PostgreSQL 13 (this project supports 15+).

ALTER TABLE espi_application_info ALTER COLUMN uuid SET DEFAULT gen_random_uuid()::text;
