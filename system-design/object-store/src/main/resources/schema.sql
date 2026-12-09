-- The metadata: one row per key, pointing at the immutable object ID that holds its bytes.
-- COLLATE "C" keeps keys in byte order, the order S3 lists them in.
CREATE TABLE IF NOT EXISTS objects (
    bucket       text COLLATE "C" NOT NULL,
    key          text COLLATE "C" NOT NULL,
    object_id    uuid        NOT NULL UNIQUE,
    size         bigint      NOT NULL,
    segment_size int         NOT NULL,
    etag         text        NOT NULL,
    crc32c       text        NOT NULL,
    committed_at timestamptz NOT NULL,
    PRIMARY KEY (bucket, key)
);
