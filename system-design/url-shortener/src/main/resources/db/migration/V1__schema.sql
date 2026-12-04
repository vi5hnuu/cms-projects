-- One row per short link (article 286). The code is the key every redirect looks up.
-- Rows are never deleted: a deleted link keeps its row so its code is never handed out again.
CREATE TABLE links (
  code       text PRIMARY KEY CHECK (code ~ '^[0-9A-Za-z_-]{4,30}$'),
  long_url   text NOT NULL CHECK (long_url ~ '^https?://' AND octet_length(long_url) <= 8000),
  owner_id   bigint NOT NULL,
  is_alias   boolean NOT NULL DEFAULT false,
  created_at timestamptz NOT NULL,
  expires_at timestamptz,
  status     text NOT NULL DEFAULT 'active'
             CHECK (status IN ('active', 'disabled', 'deleted', 'blocked'))
);
-- "My links, newest first"; code breaks ties so the list cursor is stable.
CREATE INDEX links_by_owner ON links (owner_id, created_at DESC, code DESC);
-- Aliases that differ only in letter case would be lookalikes: refuse them.
CREATE UNIQUE INDEX links_alias_nocase ON links (lower(code)) WHERE is_alias;

-- The block allocator (article 215): each server claims a block of IDs with one UPDATE ... RETURNING.
-- next_id is also the "highest ID ever issued + 1" that the redirect path compares decoded codes against.
CREATE TABLE id_blocks (
  name    text PRIMARY KEY,
  next_id bigint NOT NULL
);
INSERT INTO id_blocks VALUES ('links', 1);

-- The first response stored for each Idempotency-Key, per account, kept 24 hours (article 42).
-- status IS NULL means the first request is still running.
CREATE TABLE idempotency_keys (
  owner_id     bigint NOT NULL,
  idem_key     text   NOT NULL,
  request_hash text   NOT NULL,
  status       int,
  location     text,
  body         text,
  created_at   timestamptz NOT NULL,
  PRIMARY KEY (owner_id, idem_key)
);

-- Per-minute click counts written by the click aggregator (article 288). Bot and preview
-- fetches are counted, but apart from human clicks.
CREATE TABLE clicks_by_minute (
  code    text        NOT NULL,
  minute  timestamptz NOT NULL,
  country char(2)     NOT NULL,
  bot     boolean     NOT NULL,
  clicks  bigint      NOT NULL,
  PRIMARY KEY (code, minute, country, bot)
);
-- How far into each Kafka partition the counts already include, written in the same
-- statement as the counts, so a replayed batch is never counted twice.
-- max_event_time feeds the watermark that the stats API reports as complete_until.
CREATE TABLE applied_offsets (
  kafka_partition int PRIMARY KEY,
  last_offset     bigint NOT NULL,
  max_event_time  timestamptz NOT NULL
);
