-- Outbox of grant revocations the Authorization Server owes the Data Custodian (#429)
-- Migration Version: V15.0.0
--
-- A row is written in the same transaction that ends a customer grant and is deleted once the DC
-- has acknowledged the revocation. When the sender gives up it sets failed_at and pushes next_attempt_at
-- out; the row is kept and still claimed whenever next_attempt_at is due.
-- last_error holds only "HTTP <status>", "unexpected <status>" or "transport", never a response body.
-- generation is bumped (and the row made due now) when the grant's revocation is queued again while the
-- row exists; the sender deletes or reschedules a row only at the generation it leased (#429 round 3).

CREATE TABLE dc_grant_revocation (
    correlation_id  VARCHAR(64) NOT NULL,
    reason          VARCHAR(32) NOT NULL,
    created_at      TIMESTAMP(6)   NOT NULL,
    attempts        INT         NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP(6)   NOT NULL,
    last_error      VARCHAR(64),
    failed_at       TIMESTAMP(6)   NULL,
    generation      BIGINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (correlation_id)
);

CREATE INDEX idx_dc_grant_revocation_next_attempt ON dc_grant_revocation (next_attempt_at);
