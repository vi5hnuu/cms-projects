-- Article 289's data model: one row per host, one per known URL, plus the content index and the
-- pages.fetched log that the indexer reads.

CREATE TABLE hosts (
  host              text PRIMARY KEY,
  delay_ms          bigint NOT NULL,                -- current gap between two requests to this host
  next_fetch_at     timestamptz NOT NULL,           -- politeness clock: earliest start of the next request
  robots_status     int,                            -- HTTP status of the last robots.txt fetch (0 = no answer)
  robots_body       text,
  robots_fetched_at timestamptz,
  robots_expires_at timestamptz,                    -- cached for at most 24 h (RFC 9309)
  error_streak      int NOT NULL DEFAULT 0,
  blocked           boolean NOT NULL DEFAULT false, -- operator policy
  max_rate_per_s    double precision,               -- operator policy
  url_count         int NOT NULL DEFAULT 0          -- URLs admitted, against the per-host budget
);

CREATE TABLE urls (
  url_fp          bigint PRIMARY KEY,               -- 64-bit fingerprint of the normalized URL
  discovered      bigserial,                        -- discovery order: ties in priority are served first come, first served
  url             text NOT NULL,
  host            text NOT NULL REFERENCES hosts,
  kind            text NOT NULL,                    -- PAGE or SITEMAP
  depth           int NOT NULL,
  priority        real NOT NULL,                    -- higher = sooner
  next_fetch_at   timestamptz NOT NULL,             -- when this URL is due
  in_frontier     boolean NOT NULL DEFAULT false,   -- held in memory by this node (reset at startup)
  revisit_s       bigint NOT NULL,                  -- current refetch interval, adapted to how often it changes
  state           text NOT NULL DEFAULT 'new',      -- new, ok, not_modified, moved, redirect, gone, disallowed, blocked, error
  last_status     int,
  last_fetched_at timestamptz,
  etag            text,                             -- for If-None-Match
  last_modified   text,                             -- for If-Modified-Since
  content_sha256  bytea,                            -- to spot unchanged bodies when there is no 304
  fetches         int NOT NULL DEFAULT 0,
  changes         int NOT NULL DEFAULT 0
);
CREATE INDEX urls_due ON urls (next_fetch_at) WHERE NOT in_frontier;
CREATE INDEX urls_host ON urls (host);

-- The content index: exact duplicates by SHA-256 of the body, near-duplicates by SimHash. Each fingerprint
-- is indexed under its four 16-bit blocks; two fingerprints within 3 bits share at least one block.
CREATE TABLE contents (
  sha256      bytea PRIMARY KEY,
  simhash     bigint NOT NULL,
  url         text NOT NULL,                        -- first URL seen with this content
  b0 int NOT NULL, b1 int NOT NULL, b2 int NOT NULL, b3 int NOT NULL,
  warc_file   text NOT NULL,
  warc_offset bigint NOT NULL,
  warc_length bigint NOT NULL
);
CREATE INDEX contents_b0 ON contents (b0);
CREATE INDEX contents_b1 ON contents (b1);
CREATE INDEX contents_b2 ON contents (b2);
CREATE INDEX contents_b3 ON contents (b3);

-- The pages.fetched log: one event per fetch, read by offset (id) at the indexer's own pace.
CREATE TABLE pages_fetched (
  id                 bigserial PRIMARY KEY,
  url                text NOT NULL,
  fetched_at         timestamptz NOT NULL,
  status             int NOT NULL,
  content_sha256     bytea,
  changed            boolean,
  duplicate_of       text,                          -- exact copy of this URL's content (revisit record)
  near_duplicate_of  text,                          -- SimHash within the threshold
  near_distance      int,
  noindex            boolean NOT NULL DEFAULT false,
  truncated          boolean NOT NULL DEFAULT false,  -- body cut at the size cap
  warc_file          text,
  warc_offset        bigint,
  warc_length        bigint,
  outlinks           int
);
