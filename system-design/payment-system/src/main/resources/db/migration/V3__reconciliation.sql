-- Daily reconciliation (article 345): the PSP's settlement report kept as received,
-- and each day's run with its breaks.
CREATE TABLE psp_report (
  report_id   text PRIMARY KEY,              -- the PSP's report ID: importing it twice adds nothing
  day         date NOT NULL,
  imported_at timestamptz NOT NULL
);
CREATE TABLE psp_report_line (
  report_id  text NOT NULL REFERENCES psp_report,
  line_no    int NOT NULL,
  reference  text NOT NULL,                  -- our payment ID, attached at the PSP as metadata
  psp_ref    text NOT NULL,
  type       text NOT NULL,                  -- charge
  gross      bigint NOT NULL,
  fee        bigint NOT NULL,
  currency   char(3) NOT NULL,
  created_at timestamptz NOT NULL,
  PRIMARY KEY (report_id, line_no)
);

CREATE TABLE recon_run (
  day          date PRIMARY KEY,
  completed_at timestamptz NOT NULL,
  breaks       int NOT NULL
);
CREATE TABLE recon_break (
  day       date NOT NULL REFERENCES recon_run,
  reference text NOT NULL,
  kind      text NOT NULL,                   -- missing_in_ledger, missing_at_psp, amount_differs, ...
  bin       text NOT NULL,                   -- timing, auto, person, unknown
  our_gross bigint,
  psp_gross bigint,
  our_fee   bigint,
  psp_fee   bigint,
  PRIMARY KEY (day, reference)
);
