ALTER TABLE eod_provider_collection_state
    ADD COLUMN last_attempted_at TIMESTAMPTZ;

UPDATE eod_provider_collection_state
SET last_attempted_at = COALESCE(retrieved_at, first_requested_at)
WHERE last_attempted_at IS NULL;

CREATE INDEX eod_provider_options_attempt_idx
    ON eod_provider_collection_state(provider, dataset, security_id, observation_date, last_attempted_at);