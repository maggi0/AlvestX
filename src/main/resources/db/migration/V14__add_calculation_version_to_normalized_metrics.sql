ALTER TABLE normalized_financial_metrics
    ADD COLUMN IF NOT EXISTS calculation_version VARCHAR(40) NOT NULL DEFAULT 'sec-normalization-v1';