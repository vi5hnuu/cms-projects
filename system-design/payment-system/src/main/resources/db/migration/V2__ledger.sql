-- The double-entry ledger (article 344): balanced transactions enforced at COMMIT,
-- append-only entries, idempotent posting, balances derived from entries.
CREATE TABLE account (
  account_id text PRIMARY KEY,
  kind       text NOT NULL CHECK (kind IN ('asset', 'liability', 'revenue', 'expense')),
  currency   char(3) NOT NULL REFERENCES currency,
  UNIQUE (account_id, currency)
);
CREATE TABLE ledger_txn (
  txn_id    bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  kind      text NOT NULL,              -- capture, psp_fee, fee_adjustment
  ref       text NOT NULL,              -- the payment that caused it
  posted_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE (kind, ref)                    -- the same business event is posted once
);
CREATE TABLE ledger_entry (
  entry_id   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  txn_id     bigint NOT NULL REFERENCES ledger_txn,
  account_id text NOT NULL,
  currency   char(3) NOT NULL,
  amount     bigint NOT NULL CHECK (amount <> 0),   -- minor units: debit > 0, credit < 0
  FOREIGN KEY (account_id, currency) REFERENCES account (account_id, currency)
);

-- Rule 1: every transaction balances, per currency, when it commits.
CREATE FUNCTION check_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE bad record;
BEGIN
  SELECT currency, sum(amount) AS total INTO bad FROM ledger_entry
  WHERE txn_id = NEW.txn_id GROUP BY currency HAVING sum(amount) <> 0 LIMIT 1;
  IF FOUND THEN
    RAISE EXCEPTION 'ledger txn % does not balance: % %', NEW.txn_id, bad.total, bad.currency;
  END IF;
  RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER entries_balance AFTER INSERT ON ledger_entry
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_balanced();

-- Rule 2: entries are never changed or removed; mistakes get a correcting transaction.
CREATE FUNCTION refuse_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'ledger entries are append-only'; END $$;
CREATE TRIGGER entries_append_only BEFORE UPDATE OR DELETE ON ledger_entry
  FOR EACH ROW EXECUTE FUNCTION refuse_change();

-- Posting: one call per business event; a repeat finds (kind, ref) taken, does nothing, returns NULL.
-- p_at is the application's clock, so tests can post "at 00:00:03 the next day".
CREATE FUNCTION post(p_kind text, p_ref text, p_currency char(3), p_entries jsonb, p_at timestamptz)
RETURNS bigint LANGUAGE plpgsql AS $$
DECLARE t bigint;
BEGIN
  INSERT INTO ledger_txn (kind, ref, posted_at) VALUES (p_kind, p_ref, p_at)
  ON CONFLICT (kind, ref) DO NOTHING RETURNING txn_id INTO t;
  IF t IS NULL THEN RETURN NULL; END IF;
  INSERT INTO ledger_entry (txn_id, account_id, currency, amount)
  SELECT t, e->>0, p_currency, (e->>1)::bigint FROM jsonb_array_elements(p_entries) e;
  RETURN t;
END $$;
