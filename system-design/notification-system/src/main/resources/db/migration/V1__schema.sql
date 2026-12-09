-- The records from article 292 (stage 4), plus the outbox (293, deep dive 1)
-- and the delivery state machine (294, deep dive 9).

CREATE TABLE users (
  user_id     text PRIMARY KEY,
  locale      text NOT NULL,                 -- e.g. de-AT; templates fall back to de, then en
  time_zone   text NOT NULL,                 -- IANA zone; quiet hours are local wall-clock times
  quiet_start time,
  quiet_end   time);

CREATE TABLE contacts (
  contact_id     bigserial PRIMARY KEY,
  user_id        text NOT NULL REFERENCES users,
  channel        text NOT NULL CHECK (channel IN ('push', 'sms', 'email')),
  address        text NOT NULL,              -- push token (apns:… / fcm:…), phone number, email
  status         text NOT NULL DEFAULT 'active' CHECK (status IN ('active', 'invalid')),
  invalid_reason text);

-- Per category and channel: on unless turned off, off until opted in, or locked (mutable = false).
CREATE TABLE channel_defaults (
  category   text,
  channel    text,
  default_on boolean NOT NULL,
  mutable    boolean NOT NULL,
  PRIMARY KEY (category, channel));

-- Only the choices users (or providers, for STOP replies) made.
CREATE TABLE preferences (
  user_id    text REFERENCES users,
  category   text,
  channel    text,
  enabled    boolean NOT NULL,
  source     text NOT NULL,                  -- app | provider
  changed_at timestamptz NOT NULL,
  PRIMARY KEY (user_id, category, channel));

CREATE TABLE notifications (
  id              bigserial PRIMARY KEY,
  caller          text NOT NULL,
  idempotency_key text NOT NULL,
  type            text NOT NULL,
  user_id         text NOT NULL REFERENCES users,
  data            jsonb NOT NULL,
  expires_at      timestamptz NOT NULL,
  created_at      timestamptz NOT NULL,
  UNIQUE (caller, idempotency_key));         -- a retried request finds the first one

-- Written in the same transaction as the notification; the relay publishes and deletes.
CREATE TABLE outbox (
  id      bigserial PRIMARY KEY,
  topic   text NOT NULL,
  key     text NOT NULL,
  payload text NOT NULL);

CREATE TABLE deliveries (
  id                  bigserial PRIMARY KEY,
  notification_id     bigint NOT NULL REFERENCES notifications,
  contact_id          bigint NOT NULL REFERENCES contacts,
  channel             text NOT NULL,
  provider            text NOT NULL,         -- apns | fcm | sms | email
  lane                text NOT NULL,         -- Kafka topic: push.high, sms.normal, email.bulk, …
  category            text NOT NULL,
  state               text NOT NULL CHECK (state IN ('scheduled', 'queued', 'sending', 'retrying',
                        'sent', 'unknown', 'failed', 'expired', 'suppressed')),
  reason              text,
  attempts            int NOT NULL DEFAULT 0,
  not_before          timestamptz NOT NULL,
  expires_at          timestamptz NOT NULL,
  queued_at           timestamptz,
  claimed_at          timestamptz,
  provider_message_id text,
  UNIQUE (notification_id, contact_id));     -- natural key: planning twice creates nothing new

CREATE INDEX deliveries_due ON deliveries (not_before) WHERE state IN ('scheduled', 'retrying');
CREATE INDEX deliveries_queued ON deliveries (queued_at) WHERE state = 'queued';
CREATE INDEX deliveries_in_doubt ON deliveries (claimed_at) WHERE state IN ('sending', 'unknown');
