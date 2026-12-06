ALTER TABLE insider_transactions ADD COLUMN shares_unit VARCHAR(30) NOT NULL DEFAULT 'shares';
ALTER TABLE insider_transactions ADD COLUMN price_currency CHAR(3);

COMMENT ON COLUMN insider_transactions.price_currency IS 'Null unless the filing explicitly provides currency metadata; transaction price is retained as reported.';
