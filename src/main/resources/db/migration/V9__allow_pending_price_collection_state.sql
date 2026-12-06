-- V3 created this table with a terminal-status-only constraint. V8 used
-- CREATE TABLE IF NOT EXISTS, so existing databases kept the V3 constraint.
ALTER TABLE provider_collection_state
    DROP CONSTRAINT IF EXISTS provider_collection_state_status_check;

ALTER TABLE provider_collection_state
    ADD CONSTRAINT provider_collection_state_status_check
        CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED'));
