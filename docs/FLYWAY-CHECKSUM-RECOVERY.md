# Flyway checksum recovery for V12

The V12 normalized-metrics migration was applied to an earlier schema. The current V12 file has since changed, so Flyway correctly rejects startup when its checksum differs from the value recorded in `flyway_schema_history`. Do not edit V12 again or use `repair` as a substitute for a schema change.

V14 adds the `calculation_version` column to databases where it is missing, while remaining safe for fresh databases where the current V12 migration already created it.

## Recovery procedure

1. Back up the database and verify that V12 is the only applied migration with a checksum mismatch, and that its history row has `success = true`. Do not proceed if other migrations differ or V12 failed.
2. Deploy the application artifact containing V14, but do not start normal migration yet.
3. Run Flyway `repair` once against the same database, schema, and migration locations used by the application. This updates Flyway's recorded V12 checksum; it does not apply schema changes.
4. Start the application normally. Flyway will apply pending migrations, including V13 and V14. Confirm startup and verify that `normalized_financial_metrics.calculation_version` exists.

If the database is not known to be at the V12 schema state described above, stop and compare its schema with the migration history before repairing. Never run repair against an unrelated or production database merely to suppress validation errors.