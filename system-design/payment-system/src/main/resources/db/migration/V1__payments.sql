-- Payments (article 343): amounts as integer minor units, one currency per payment,
-- an idempotency key scoped to the buyer, and the checkout as a natural-key backstop.
CREATE TABLE currency (code char(3) PRIMARY KEY, exponent smallint NOT NULL);
INSERT INTO currency VALUES ('EUR', 2), ('GBP', 2), ('USD', 2), ('JPY', 0);

-- The checkout the order service hands us. It stands in for that service: the payment's amount
-- is computed from these rows, never taken from the request.
CREATE TABLE checkout (
  checkout_id text PRIMARY KEY,
  buyer_id    bigint NOT NULL,
  currency    char(3) NOT NULL REFERENCES currency
);
CREATE TABLE checkout_item (
  order_id     text PRIMARY KEY,
  checkout_id  text NOT NULL REFERENCES checkout,
  seller_id    bigint NOT NULL,
  amount_minor bigint NOT NULL CHECK (amount_minor > 0)
);

CREATE TABLE payment (
  payment_id    text PRIMARY KEY,
  buyer_id      bigint NOT NULL,
  checkout_id   text NOT NULL UNIQUE,         -- one payment per checkout, whatever the key
  idem_key      text NOT NULL,
  request_hash  text NOT NULL,                -- same key + different body = 422
  amount_minor  bigint NOT NULL CHECK (amount_minor > 0),
  currency      char(3) NOT NULL REFERENCES currency,
  status        text NOT NULL DEFAULT 'created' CHECK (status IN ('created', 'requires_payment_method',
                  'requires_action', 'processing', 'succeeded', 'canceled')),
  psp_ref       text UNIQUE,                  -- set once the PSP has the payment
  client_secret text,
  created_at    timestamptz NOT NULL,
  updated_at    timestamptz NOT NULL,
  UNIQUE (buyer_id, idem_key),                -- the key is scoped to its buyer
  UNIQUE (payment_id, currency)               -- lets orders point at (payment, currency)
);
CREATE TABLE payment_order (
  order_id     text PRIMARY KEY,
  payment_id   text NOT NULL,
  currency     char(3) NOT NULL,
  seller_id    bigint NOT NULL,
  amount_minor bigint NOT NULL CHECK (amount_minor > 0),
  fee_minor    bigint NOT NULL CHECK (fee_minor >= 0 AND fee_minor < amount_minor),   -- our commission
  FOREIGN KEY (payment_id, currency) REFERENCES payment (payment_id, currency)
);

-- The webhook inbox (article 344): one row per PSP event ID handled, written in the same
-- transaction as the change the event caused.
CREATE TABLE psp_event (
  event_id    text PRIMARY KEY,
  received_at timestamptz NOT NULL
);

-- The outbox (article 175): written with the status change; a relay would publish it.
CREATE TABLE outbox (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  topic      text NOT NULL,
  msg_key    text NOT NULL,
  payload    jsonb NOT NULL,
  created_at timestamptz NOT NULL
);
