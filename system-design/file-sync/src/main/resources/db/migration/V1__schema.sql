-- One namespace = one ordered journal. last_seq is the position of its newest entry.
CREATE TABLE namespaces (
  ns_id    bigint PRIMARY KEY,
  last_seq bigint NOT NULL
);

-- Content-addressed blocks: named by the SHA-256 of their bytes, stored once per namespace.
-- (Production keeps the bytes in object storage under blocks/{ns}/{hash}; here they sit in the row.)
CREATE TABLE blocks (
  ns_id     bigint      NOT NULL,
  hash      text        NOT NULL,
  size      int         NOT NULL,
  data      bytea       NOT NULL,
  last_seen timestamptz NOT NULL,      -- uploaded, reported by blocks:check, or listed by a commit
  PRIMARY KEY (ns_id, hash)
);

-- The current state: one row per file, a stable ID across renames.
CREATE TABLE files (
  ns_id   bigint NOT NULL,
  file_id text   NOT NULL,
  path    text   NOT NULL,
  rev     int    NOT NULL,
  PRIMARY KEY (ns_id, file_id)
);
CREATE UNIQUE INDEX files_path_ci ON files (ns_id, lower(path));   -- no 'Plan.xlsx' next to 'plan.xlsx'

-- Every version is just a list of block hashes.
CREATE TABLE revisions (
  ns_id      bigint      NOT NULL,
  file_id    text        NOT NULL,
  rev        int         NOT NULL,
  size       bigint      NOT NULL,
  block_list text[]      NOT NULL,
  device     text,
  keep_until timestamptz,             -- NULL: the current version; else restorable until then
  PRIMARY KEY (ns_id, file_id, rev)
);

-- The ordered list of changes that devices follow with a cursor.
CREATE TABLE journal (
  ns_id   bigint NOT NULL,
  seq     bigint NOT NULL,
  file_id text   NOT NULL,
  rev     int    NOT NULL,
  path    text   NOT NULL,
  PRIMARY KEY (ns_id, seq)
);

CREATE SEQUENCE file_ids;
