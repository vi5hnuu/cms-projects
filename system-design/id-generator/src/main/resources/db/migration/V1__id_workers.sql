-- Who holds which node number, per region. Times inside IDs are milliseconds since 2026-01-01 UTC.
CREATE TABLE id_workers (
  region      smallint NOT NULL,                     -- region code 0-7, never reused
  worker      smallint NOT NULL,                     -- node number 0-127 within the region
  holder      text,
  generation  bigint NOT NULL DEFAULT 0,             -- +1 on every claim
  expires_at  timestamptz NOT NULL DEFAULT '-infinity',
  last_ms     bigint NOT NULL DEFAULT 0,             -- highest ms the holder reported using
  deadline_ms bigint NOT NULL DEFAULT 0,             -- highest ms any holder may ever have put in an ID
  PRIMARY KEY (region, worker)
);

INSERT INTO id_workers (region, worker)
SELECT r, w FROM generate_series(0, 7) AS r, generate_series(0, 127) AS w;
