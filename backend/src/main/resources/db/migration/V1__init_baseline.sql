-- Baseline migration for Tomato Live foundation (Phase 01).
-- Verifies Flyway execution and repeatable startup without introducing premature domain tables.

CREATE TABLE IF NOT EXISTS service_metadata (
    service_key     VARCHAR(64) PRIMARY KEY,
    schema_stage    VARCHAR(64) NOT NULL,
    initialized_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

INSERT INTO service_metadata (service_key, schema_stage)
VALUES ('tomato-live', 'phase-01-foundation')
ON CONFLICT (service_key) DO NOTHING;
