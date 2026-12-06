ALTER TABLE provider_api_usage
    ADD COLUMN request_duration_ms BIGINT,
    ADD COLUMN provider_request_id VARCHAR(200),
    ADD COLUMN ticker VARCHAR(20),
    ADD COLUMN records_received INTEGER,
    ADD COLUMN estimated_api_usage INTEGER NOT NULL DEFAULT 1;

ALTER TABLE ingestion_runs
    ADD COLUMN records_requested INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN records_received INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN records_skipped INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN records_failed INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0;
