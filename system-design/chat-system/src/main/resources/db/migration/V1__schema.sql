-- The chat records of article 298, minus what the project doesn't use (read state, push tokens).
CREATE TABLE users (
    user_id text PRIMARY KEY,
    name    text NOT NULL,
    version bigint NOT NULL DEFAULT 0              -- bumped whenever anything this user sees changes
);

CREATE TABLE devices (
    device_id text PRIMARY KEY,
    user_id   text NOT NULL REFERENCES users
);

CREATE TABLE conversations (
    conversation_id text PRIMARY KEY,
    kind            text NOT NULL CHECK (kind IN ('direct', 'group')),
    title           text,
    last_seq        bigint NOT NULL DEFAULT 0       -- the conversation's sequence counter
);

-- Member state: written by the fan-out worker after a message is stored, read by sync.
CREATE TABLE members (
    conversation_id text REFERENCES conversations,
    user_id         text REFERENCES users,
    last_seq        bigint NOT NULL DEFAULT 0,      -- newest seq this member has been told about
    changed_version bigint NOT NULL DEFAULT 0,      -- the user's version when this row last changed
    PRIMARY KEY (conversation_id, user_id)
);
CREATE INDEX members_sync ON members (user_id, changed_version);

CREATE TABLE messages (
    conversation_id text REFERENCES conversations,
    seq             bigint,
    sender_id       text NOT NULL,
    sender_device   text NOT NULL,
    client_msg_id   text NOT NULL,
    kind            text NOT NULL CHECK (kind IN ('text', 'edit', 'delete')),
    ref_seq         bigint,                         -- the message an edit or delete applies to
    body            bytea,                          -- opaque to the server
    sent_at         timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (conversation_id, seq),
    UNIQUE (conversation_id, sender_device, client_msg_id)   -- a retry finds its first answer here
);

-- Transactional outbox: written in the send transaction, drained by OutboxRelay.
CREATE TABLE outbox (
    id      bigserial PRIMARY KEY,
    payload text NOT NULL                           -- a MessageStored event as JSON
);
