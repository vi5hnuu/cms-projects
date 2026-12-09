-- Metadata only: the bytes live in object storage (originals/{video_id}, media/{video_id}/{version}/...).

CREATE TABLE videos (
    id             text PRIMARY KEY,                 -- 11 random base64url characters
    title          text NOT NULL,
    status         text NOT NULL CHECK (status IN ('uploading', 'processing', 'ready', 'failed', 'removed')),
    failure_reason text,
    duration_s     numeric(9, 3),
    media_version  int  NOT NULL DEFAULT 0,          -- 0 = nothing published; playback URLs contain it
    created_at     timestamptz NOT NULL
);

-- Written in the same transaction that publishes the version they belong to.
CREATE TABLE renditions (
    video_id      text NOT NULL REFERENCES videos,
    codec         text NOT NULL,
    height        int  NOT NULL,
    width         int  NOT NULL,
    kbit          int  NOT NULL,                     -- the rung's bitrate cap
    bandwidth     int  NOT NULL,                     -- measured peak, bits/s (HLS BANDWIDTH)
    media_version int  NOT NULL,                     -- the version whose folder holds its files
    PRIMARY KEY (video_id, codec, height)
);

CREATE TABLE uploads (
    upload_id         text PRIMARY KEY,
    video_id          text NOT NULL UNIQUE REFERENCES videos,
    storage_upload_id text NOT NULL,                 -- the object store's multipart upload ID
    size_bytes        bigint NOT NULL,
    part_size         int  NOT NULL,
    parts             int  NOT NULL,
    status            text NOT NULL CHECK (status IN ('open', 'complete')),
    created_at        timestamptz NOT NULL
);

-- The processing graph: one row per task, started by the upload's completion. The unique name per
-- video makes every enqueue idempotent; job_deps holds the edges of the DAG.
CREATE TABLE jobs (
    id           bigserial PRIMARY KEY,
    video_id     text NOT NULL REFERENCES videos,
    name         text NOT NULL,                      -- probe, encode/h264_240/0, package/h264_240, publish/1
    priority     int  NOT NULL,                      -- media version the task serves: version 1 work first
    state        text NOT NULL CHECK (state IN ('pending', 'running', 'done', 'failed')),
    attempts     int  NOT NULL DEFAULT 0,            -- also the fencing token of the current lease
    run_after    timestamptz NOT NULL,
    locked_until timestamptz,
    output       text,                               -- JSON result, read by dependent tasks
    last_error   text,
    UNIQUE (video_id, name)
);

CREATE TABLE job_deps (
    job_id     bigint NOT NULL REFERENCES jobs,
    depends_on bigint NOT NULL REFERENCES jobs,
    PRIMARY KEY (job_id, depends_on)
);
CREATE INDEX job_deps_depends_on ON job_deps (depends_on);
CREATE INDEX jobs_claimable ON jobs (priority, id) WHERE state IN ('pending', 'running');
