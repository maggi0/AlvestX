ALTER TABLE sec_xbrl_facts ALTER COLUMN source_record_id TYPE VARCHAR(1200);
ALTER TABLE sec_xbrl_facts ADD COLUMN currency CHAR(3);
ALTER TABLE institutional_ownership_observations ADD COLUMN shares_unit VARCHAR(20);

COMMENT ON COLUMN sec_xbrl_facts.currency IS 'ISO currency extracted from the XBRL unit when the filing declares one; otherwise null.';
COMMENT ON COLUMN institutional_ownership_observations.value_usd IS 'SEC 13F XML reports value in thousands of US dollars; ingestion stores the exact reported value multiplied by 1,000.';
