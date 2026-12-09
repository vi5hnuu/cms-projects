-- The records of article 295 plus pages, mutes, the outbox and the fan-out lanes.
CREATE TABLE users (user_id text PRIMARY KEY, name text NOT NULL);

-- Pages are followed one way. followers and pulled are kept by the graph writes (FanoutPolicy decides
-- pulled); pulled_until keeps a page that just went back to push readable from its recent list.
CREATE TABLE pages (
  page_id      text PRIMARY KEY,
  name         text NOT NULL,
  followers    bigint NOT NULL DEFAULT 0,
  pulled       boolean NOT NULL DEFAULT false,
  pulled_until timestamptz);

CREATE TABLE friendships (user_id text REFERENCES users, friend_id text REFERENCES users,
  PRIMARY KEY (user_id, friend_id));                         -- stored in both directions
CREATE TABLE follows (user_id text REFERENCES users, page_id text REFERENCES pages,
  PRIMARY KEY (user_id, page_id));
CREATE INDEX ON follows (page_id);
CREATE TABLE lists (list_id bigint PRIMARY KEY, owner_id text REFERENCES users, name text);
CREATE TABLE list_members (list_id bigint REFERENCES lists, member_id text REFERENCES users,
  PRIMARY KEY (list_id, member_id));
CREATE TABLE blocks (blocker_id text, blocked_id text, PRIMARY KEY (blocker_id, blocked_id));
CREATE TABLE mutes (user_id text, muted_id text, PRIMARY KEY (user_id, muted_id));

-- Starts at 9001 so the README walkthrough gets the article's post IDs. A single sequence is
-- ordered like the time-ordered IDs of article 216, which is all the feed needs from an ID.
CREATE SEQUENCE post_ids START 9001;
CREATE TABLE posts (
  post_id    bigint PRIMARY KEY DEFAULT nextval('post_ids'),
  author_id  text NOT NULL,                     -- a user or a page
  audience   text NOT NULL CHECK (audience IN ('public', 'friends', 'list', 'only_me')),
  list_id    bigint REFERENCES lists,
  body       text NOT NULL,
  version    int NOT NULL DEFAULT 1,            -- bumped by every edit
  created_at timestamptz NOT NULL,
  deleted_at timestamptz,
  CHECK ((audience = 'list') = (list_id IS NOT NULL)));
CREATE INDEX ON posts (author_id, post_id DESC);

-- Transactional outbox: written in the same transaction as the post change (article 175).
-- Stands in for the Kafka topic post-events.
CREATE TABLE post_events (
  id         bigserial PRIMARY KEY,
  type       text NOT NULL,
  post_id    bigint NOT NULL,
  author_id  text NOT NULL,
  audience   text NOT NULL,
  list_id    bigint,
  version    int NOT NULL,
  created_at timestamptz NOT NULL);             -- when the post was created: the router measures age

-- The three fan-out lanes of article 297 (fanout-fresh, fanout-late, fanout-changes) as one table.
-- Stands in for three Kafka topics; the worker always takes fresh work first.
CREATE TABLE fanout_queue (
  id      bigserial PRIMARY KEY,
  lane    text NOT NULL,
  key     text NOT NULL,                        -- author ID, the Kafka key in production
  kind    text NOT NULL,                        -- 'post' or 'graph'
  payload jsonb NOT NULL);
CREATE INDEX ON fanout_queue (lane, id);
