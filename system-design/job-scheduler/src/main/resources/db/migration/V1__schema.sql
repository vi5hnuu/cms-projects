-- Schedules: one row per schedule; the timer reads the front of the (shard, next_fire_at) index.
CREATE SEQUENCE schedule_ids;
CREATE TABLE schedules (
    id           bigint PRIMARY KEY,
    shard        smallint NOT NULL,                      -- id mod 8; one timer owns each shard
    cron         text,                                   -- NULL for a one-time schedule
    time_zone    text NOT NULL DEFAULT 'UTC',
    target_url   text,                                   -- push: call this webhook ...
    queue        text,                                   -- ... or pull: hold runs in this queue
    payload      jsonb NOT NULL DEFAULT '{}',
    missed       text NOT NULL DEFAULT 'latest' CHECK (missed IN ('latest', 'all', 'none')),
    state        text NOT NULL DEFAULT 'active' CHECK (state IN ('active', 'done')),
    next_fire_at timestamptz,                            -- the next occurrence; NULL when none is left
    CHECK ((target_url IS NULL) <> (queue IS NULL))
);
CREATE INDEX schedules_due ON schedules (shard, next_fire_at) WHERE state = 'active';

-- Runs: one row per occurrence, keyed by <schedule id>@<occurrence>. This table is also the ready queue
-- (the articles' design puts a Kafka topic here).
CREATE TABLE runs (
    run_id           text PRIMARY KEY,
    schedule_id      bigint NOT NULL REFERENCES schedules (id),
    scheduled_for    timestamptz NOT NULL,
    state            text NOT NULL DEFAULT 'ready' CHECK (state IN ('ready', 'running', 'succeeded', 'dead')),
    attempt          int NOT NULL DEFAULT 0,
    next_attempt_at  timestamptz NOT NULL DEFAULT now(),  -- retry wait: ready, but not before this
    lease_owner      text,
    lease_token      bigint NOT NULL DEFAULT 0,           -- per-run fencing token, +1 on every lease
    lease_expires_at timestamptz,
    last_error       text
);
CREATE INDEX runs_ready ON runs (next_attempt_at) WHERE state = 'ready';
CREATE INDEX runs_running ON runs (lease_expires_at) WHERE state = 'running';
CREATE INDEX runs_by_schedule ON runs (schedule_id, scheduled_for);

-- Shard leases: in the same database as the schedules, so the fire transaction can check the token.
CREATE TABLE shard_leases (
    shard      smallint PRIMARY KEY,
    owner      text,
    token      bigint NOT NULL DEFAULT 0,
    expires_at timestamptz NOT NULL DEFAULT '-infinity'
);
INSERT INTO shard_leases (shard) SELECT generate_series(0, 7);
