-- The booking database of article 331, trimmed to what the hold/confirm/cancel path needs.

-- One counter row per (hotel, room type, night). A missing row means "not for sale".
CREATE TABLE inventory (
    hotel_id   bigint  NOT NULL,
    room_type  text    NOT NULL,
    night      date    NOT NULL,                                 -- hotel-local date of the night
    rooms      int     NOT NULL CHECK (rooms >= 0),              -- usable rooms
    overbook   int     NOT NULL DEFAULT 0 CHECK (overbook >= 0 AND overbook <= rooms / 10),
    reserved   int     NOT NULL DEFAULT 0 CHECK (reserved >= 0), -- held + confirmed rooms
    stop_sell  boolean NOT NULL DEFAULT false,
    PRIMARY KEY (hotel_id, room_type, night),
    -- The backstop for every writer: no code path can push a night past its limit.
    CONSTRAINT within_limit CHECK (reserved <= rooms + overbook)
);

-- One price per room type and night (the course's rate plans are left out).
CREATE TABLE nightly_rate (
    hotel_id     bigint  NOT NULL,
    room_type    text    NOT NULL,
    night        date    NOT NULL,
    amount_minor bigint  NOT NULL CHECK (amount_minor > 0),      -- cents
    currency     char(3) NOT NULL,
    PRIMARY KEY (hotel_id, room_type, night)
);

CREATE TABLE reservation (
    reservation_id    text        PRIMARY KEY,
    confirmation_code text        UNIQUE,
    hotel_id          bigint      NOT NULL,
    room_type         text        NOT NULL,
    check_in          date        NOT NULL,
    check_out         date        NOT NULL CHECK (check_out > check_in),   -- nights: check_in .. check_out - 1
    rooms             int         NOT NULL CHECK (rooms BETWEEN 1 AND 9),
    status            text        NOT NULL
                      CHECK (status IN ('held', 'confirming', 'confirmed', 'released', 'cancelled')),
    total_minor       bigint      NOT NULL,
    currency          char(3)     NOT NULL,
    hold_expires_at   timestamptz NOT NULL,
    created_at        timestamptz NOT NULL,
    updated_at        timestamptz NOT NULL
);
CREATE INDEX reservation_live_holds ON reservation (hold_expires_at) WHERE status = 'held';

-- Hold requests: one row per (scope, key), written in the hold's own transaction.
CREATE TABLE idempotency_key (
    scope          text        NOT NULL,      -- "customer:<id>": one account can't replay another's key
    key            text        NOT NULL,
    request_hash   text        NOT NULL,      -- same key with a different body is refused (422)
    reservation_id text,                      -- set by complete(), before the transaction commits
    created_at     timestamptz NOT NULL,
    PRIMARY KEY (scope, key)
);

-- Confirm requests: one attempt per confirm key. 'sent' means money may move; only a settle
-- (approved, declined) or the deadline (cancelled at the provider) ends it.
CREATE TABLE payment_attempt (
    attempt_id     bigserial   PRIMARY KEY,
    scope          text        NOT NULL,
    idem_key       text        NOT NULL,
    reservation_id text        NOT NULL REFERENCES reservation,
    provider_key   text        NOT NULL,      -- idempotency key sent to the provider
    amount_minor   bigint      NOT NULL,
    currency       char(3)     NOT NULL,
    state          text        NOT NULL CHECK (state IN ('sent', 'approved', 'declined', 'cancelled')),
    payment_id     text,                      -- the provider's reference once approved
    deadline       timestamptz NOT NULL,
    created_at     timestamptz NOT NULL,
    UNIQUE (scope, idem_key)
);
CREATE INDEX payment_attempt_open ON payment_attempt (created_at) WHERE state = 'sent';

-- Events written in the same transaction as the change they describe (article 175).
-- A relay would publish them to Kafka; this project stops at the table.
CREATE TABLE outbox (
    id           bigserial   PRIMARY KEY,
    event_id     uuid        NOT NULL UNIQUE,
    aggregate_id text        NOT NULL,
    event_type   text        NOT NULL,
    payload      jsonb       NOT NULL,
    created_at   timestamptz NOT NULL
);
