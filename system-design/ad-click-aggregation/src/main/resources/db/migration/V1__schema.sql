-- The archive: every record of clicks.raw, resent copies included, with its partition and offset.
CREATE TABLE clicks_raw (
    kpartition     int         NOT NULL,
    koffset        bigint      NOT NULL,
    click_id       text        NOT NULL,
    impression_id  text        NOT NULL,
    ad_id          bigint      NOT NULL,
    country        text        NOT NULL,
    device         text        NOT NULL,
    price_micros   bigint      NOT NULL,
    event_time     timestamptz NOT NULL,
    invalid_reason text,
    PRIMARY KEY (kpartition, koffset)
);
CREATE INDEX clicks_raw_event_time ON clicks_raw (event_time);

-- Minute counts: provisional rows from the stream (version = offset in click_minute.updates),
-- replaced by the recount's rows (version 0) when the day closes.
CREATE TABLE click_minute (
    ad_id          bigint      NOT NULL,
    minute         timestamptz NOT NULL,
    country        text        NOT NULL,
    device         text        NOT NULL,
    clicks         bigint      NOT NULL,
    invalid_clicks bigint      NOT NULL,
    spend_micros   bigint      NOT NULL,
    version        bigint      NOT NULL,
    PRIMARY KEY (ad_id, minute, country, device)
);

-- One row per final UTC day: the reconciliation result.
CREATE TABLE day_close (
    day            date        PRIMARY KEY,
    stream_clicks  bigint      NOT NULL,
    final_clicks   bigint      NOT NULL,
    stream_invalid bigint      NOT NULL,
    final_invalid  bigint      NOT NULL,
    differing_rows int         NOT NULL,
    closed_at      timestamptz NOT NULL
);

-- The close's input: every clicks.raw record below these offsets.
CREATE TABLE close_cutoff (
    day        date   NOT NULL REFERENCES day_close,
    kpartition int    NOT NULL,
    end_offset bigint NOT NULL,
    PRIMARY KEY (day, kpartition)
);

-- Changes after the close, settled on the next invoice. The ID comes from the event, so reruns are harmless.
CREATE TABLE adjustments (
    adjustment_id text   PRIMARY KEY,
    day           date   NOT NULL REFERENCES day_close,
    ad_id         bigint NOT NULL,
    kind          text   NOT NULL,
    clicks        int    NOT NULL,
    spend_micros  bigint NOT NULL,
    click_id      text   NOT NULL
);
