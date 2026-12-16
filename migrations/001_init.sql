CREATE SCHEMA IF NOT EXISTS cron_collision_studio;

CREATE TABLE IF NOT EXISTS cron_collision_studio.schedule_audits (
    id SERIAL PRIMARY KEY,
    preset_id VARCHAR(64) NOT NULL,
    fleet_name VARCHAR(160) NOT NULL,
    verdict VARCHAR(32) NOT NULL,
    job_count INTEGER NOT NULL DEFAULT 0,
    total_runs INTEGER NOT NULL DEFAULT 0,
    peak_concurrency INTEGER NOT NULL DEFAULT 0,
    exact_collisions INTEGER NOT NULL DEFAULT 0,
    near_misses INTEGER NOT NULL DEFAULT 0,
    horizon_hours INTEGER NOT NULL DEFAULT 24,
    overlap_window_min INTEGER NOT NULL DEFAULT 5,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_cron_audits_created_at
    ON cron_collision_studio.schedule_audits (created_at DESC);
