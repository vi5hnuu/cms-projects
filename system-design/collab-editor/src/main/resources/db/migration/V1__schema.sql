-- The op log from article 352: documents, the update log and snapshots (named versions are left out).
CREATE TABLE documents (
  doc_id      text PRIMARY KEY,
  title       text NOT NULL,
  owner_epoch bigint NOT NULL DEFAULT 0,  -- raised each time a session server takes the document
  latest_seq  bigint NOT NULL DEFAULT 0   -- position of the last stored update
);
CREATE TABLE doc_updates (
  doc_id           text   NOT NULL REFERENCES documents,
  seq              bigint NOT NULL,        -- gap-free position in this document's log
  author_id        text   NOT NULL,
  client_update_id text   NOT NULL,        -- chosen by the client; a resend reuses it
  epoch            bigint NOT NULL,        -- which owner wrote the row
  payload          text   NOT NULL,        -- the CRDT update as JSON
  PRIMARY KEY (doc_id, seq),
  UNIQUE (doc_id, author_id, client_update_id)
);
-- Production keeps the encoded state in object storage and only its key here.
CREATE TABLE doc_snapshots (
  doc_id text   NOT NULL REFERENCES documents,
  seq    bigint NOT NULL,                  -- the state after this update
  state  text   NOT NULL,
  PRIMARY KEY (doc_id, seq)
);

-- Roles (production: the authorization service) and CRDT client IDs, each owned by one user.
CREATE TABLE doc_members (
  doc_id  text NOT NULL REFERENCES documents,
  user_id text NOT NULL,
  role    text NOT NULL CHECK (role IN ('editor', 'commenter', 'viewer')),
  PRIMARY KEY (doc_id, user_id)
);
CREATE TABLE client_ids (
  client_id text PRIMARY KEY,
  user_id   text NOT NULL
);
