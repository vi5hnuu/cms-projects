# Payment system

The money core of the marketplace payment design: a Spring Boot service on PostgreSQL that turns retries into one payment, applies signed webhooks once and in order, keeps a double-entry ledger the database refuses to unbalance, and finds lost money by reconciling with the PSP every day. It's small on purpose. Every class serves one of the concepts below, and the tests prove them.

Articles:

- 343: [Design a Payment System, Part 1: Requirements, Pay-In and Pay-Out Flows](/system-design/sd-payment-requirements)
- 344: [Design a Payment System, Part 2: Payment Service Providers and the Double-Entry Ledger](/system-design/sd-payment-ledger)
- 345: [Design a Payment System, Part 3: Reconciliation, Failed Payments, Exactly-Once and Security](/system-design/sd-payment-deep-dive)

## The concepts and where they live

```text
POST /v1/payments ──► PaymentService.create
                        one txn: find (buyer, key) or insert payment + orders   same key -> same payment
                                                                                 other body -> 422, checkout taken -> 409
                        PspAdapter.createPayment(key "<payment_id>:create")      5xx/timeout -> 503, row stays created;
                        payments.registered: created -> requires_payment_method  the retry repeats the same PSP key
FakePsp (/fake-psp)     the buyer's card, then signed webhooks, each sent twice
POST /psp/events ──► WebhookController.onEvent
                        verifier.verify          HMAC over raw bytes, 5-minute window, two secrets   else 400
                        one txn: inbox.record -> payments.transition (CAS) -> ledger.post -> outbox.add
Ledger / V2__ledger.sql  post(kind, ref, ...) once per (kind, ref); balanced at COMMIT; entries append-only
Reconciliation (06:00 UTC)  report import -> Matcher (full join on our payment ID) -> BreakResolver -> ReconRuns
```

| Concept (article) | Code | Proved by |
|---|---|---|
| Idempotent create: the key is scoped to the buyer, the checkout is the backstop, the server computes the amount (343) | `PaymentService`, `Payments.insert`, `V1__payments.sql` | `CreatePaymentIT`: a retry returns the same payment; 20 concurrent retries make one payment here and one at the PSP; a new key for the same checkout is 409 with the existing `payment_id`; the same key with another body is 422 |
| An unknown PSP outcome is never a failure: retry with a key derived from our committed ID (344) | `PspAdapter`, `PspOutcomeUnknown` | `CreatePaymentIT`: the PSP acts then answers 503; the payment stays `created`; the retry gets 201 and the PSP still holds one payment |
| Webhooks you can trust: signature over raw bytes, constant-time compare, timestamp window, secret rotation (344) | `WebhookVerifier` | `WebhookVerifierTest`, `WebhookIT`: tampered, replayed and forged deliveries get 400 and change nothing; the old secret works during a rotation |
| At-least-once, unordered delivery applied once, forward only: inbox + compare-and-set in one transaction with the ledger and the outbox (344) | `WebhookController`, `Inbox`, `PaymentStatus`, `Payments.transition`, `Outbox` | `WebhookIT`: every event delivered twice is applied once; a late `processing` after `succeeded` changes nothing; a redelivered old event can't reopen a declined attempt (only the inbox stops that one); success is accepted even if `processing` never arrived |
| A double-entry ledger PostgreSQL keeps balanced: deferred balance check, append-only entries, idempotent `(kind, ref)` (344) | `V2__ledger.sql`, `Ledger`, `Posting` | `LedgerIT`, `WebhookIT`: article 344's capture postings to the cent; an unbalanced transaction fails at COMMIT and leaves nothing; edits and deletes are refused; the same posting twice is posted once; every currency sums to zero |
| Money as `long` minor units, percentages rounded half up (344) | `Money` | `MoneyTest` |
| Daily reconciliation against the PSP's report: either-side-on-the-day matching, four bins, fixes as new postings, safe re-runs (345) | `Reconciliation`, `ReportImports`, `Matcher`, `BreakResolver`, `ReconRuns`, `V3__reconciliation.sql` | `ReconciliationIT`: one mismatch of each kind on one day lands in its bin (fee differs and missing in ledger: auto; amount differs: person; missing at PSP: unknown; across midnight: timing); the fee gets a `fee_adjustment`; the lost webhook is fixed by asking the PSP; a re-run imports nothing twice and posts no fix twice |

## Run it

```bash
docker compose up --build          # app on http://localhost:8080, PostgreSQL 18.7
```

The database starts with article 343's checkout `chk_8F3K2W` (buyer 3307: ord_5521 from seller 118 for 420.00, ord_5522 from seller 131 for 65.00), plus `chk_4M9Q1Z` (79.00) and `chk_7T5N3C` (129.00). A shell helper for the steps below:

```bash
pay() { curl -s -w ' -> %{http_code}\n' -X POST localhost:8080/v1/payments -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $1" -d "{\"checkout_id\":\"$2\",\"return_url\":\"${3:-https://market.example.com/return}\"}"; }
sql() { docker compose exec -T postgres psql -U payments -d payments -c "$1"; }
```

**1. A double click, a second tab, a buggy client.**

```bash
pay 5f0c2e1a-8d4b-4c3e-9a71-2b6d0e4f9c13 chk_8F3K2W
pay 5f0c2e1a-8d4b-4c3e-9a71-2b6d0e4f9c13 chk_8F3K2W      # the same key again
pay 9b1d7f30-2c6a-4e85-b0f4-71a3c5d8e2b6 chk_8F3K2W      # another tab, its own key
pay 5f0c2e1a-8d4b-4c3e-9a71-2b6d0e4f9c13 chk_8F3K2W https://evil.example.com/return   # first key, other body
```

The first two answers are `201` with the same `payment_id`, status `requires_payment_method`, amount 48500 EUR and the same `psp_ref`. The third is `409` with that `payment_id`; the fourth is `422`.

**2. The buyer pays; every webhook arrives twice.** The fake PSP's confirm endpoint plays the buyer's browser submitting a card (`tok_visa`, `tok_premium`, `tok_decline` or `tok_lost_webhook`). Use the `psp_ref` from step 1:

```bash
curl -s -X POST localhost:8080/fake-psp/v1/payments/<psp_ref>/confirm -H 'Content-Type: application/json' -d '{"token":"tok_visa"}'
docker compose logs app | grep 'webhook msg_'
sql "SELECT t.kind, e.account_id, e.amount FROM ledger_txn t JOIN ledger_entry e USING (txn_id) ORDER BY e.entry_id"
sql "SELECT (SELECT count(*) FROM psp_event) AS inbox, (SELECT count(*) FROM outbox) AS outbox, (SELECT sum(amount) FROM ledger_entry) AS ledger_sum"
```

The log shows four deliveries (`payment.processing` and `payment.succeeded`, `copy 1/2` and `copy 2/2`, each `-> 200`). `GET /v1/payments/<payment_id>` says `succeeded`. The ledger holds article 344's capture once: `psp_balance 48500`, `seller:118:pending -37800`, `seller:131:pending -5850`, `commission -4850`, then the fee `psp_fees 704`, `psp_balance -704`. Inbox 2, outbox 2, ledger sum 0.

**3. The database guards the books.**

```bash
sql "UPDATE ledger_entry SET amount = 48000 WHERE entry_id = 1"
docker compose exec -T postgres psql -U payments -d payments -c "BEGIN" \
  -c "SELECT post('typo', 'demo', 'EUR', '[[\"psp_balance\", 100], [\"commission\", -99]]', now())" -c "COMMIT"
```

The update gets `ERROR: ledger entries are append-only`. The post returns a transaction ID, and then `COMMIT` fails with `ledger txn 3 does not balance: 1 EUR`, so nothing is kept.

**4. The PSP acts but the answer is lost.**

```bash
curl -s -X POST localhost:8080/fake-psp/v1/faults/fail-next-create     # the next create acts, then answers 503
pay 0c7e5a52-6f0e-4d7b-8a3e-1f2b9c4d5e60 chk_4M9Q1Z
pay 0c7e5a52-6f0e-4d7b-8a3e-1f2b9c4d5e60 chk_4M9Q1Z
curl -s "localhost:8080/fake-psp/v1/payments?reference=<payment_id>"
```

The first call is `503` ("PSP outcome unknown; retry with the same Idempotency-Key") with a `payment_id`; the row stays `created`. The retry is `201`, `requires_payment_method`. The PSP lists exactly one payment for that reference: both calls carried the key `<payment_id>:create`.

**5. A lost webhook leaves the outcome unknown.** Pay `chk_7T5N3C` (any new key) and confirm its `psp_ref` with `tok_lost_webhook`. The PSP answers `succeeded`, but our `GET` stays `processing` with no ledger rows, because the success event never came. `GET localhost:8080/fake-psp/v1/reports/settlement?day=<today, UTC>` already lists the charge (12900, fee 206). The next morning's reconciliation finds it as "missing in ledger", asks the PSP and applies `succeeded` through the state machine, which posts capture and fee. That job runs at 06:00 UTC for the previous day, so it's shown by the test:

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal eclipse-temurin:25.0.5.1_2-jdk-noble \
  ./mvnw -B verify -Dit.test=ReconciliationIT -Dtest=MoneyTest
```

`docker compose down -v` removes everything.

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

29 tests: unit tests (`*Test`) for the state machine, money and webhook verification, and integration tests (`*IT`) against a real PostgreSQL 18.7 started by Testcontainers. The integration tests move a `TestClock` instead of sleeping (webhook timestamps, the reconciliation day, a capture at 23:59:58 posted at 00:00:03).

## What is simplified, and why

- **The PSP is a fake inside the same app** (`/fake-psp`), so the demo is one container. Our code still reaches it only over HTTP through `PspAdapter`, with a 5-second timeout. It keeps payments in memory and keeps idempotency keys forever (a real PSP prunes them after about a day, after which you look a payment up by your reference, as `GET /fake-psp/v1/payments?reference=` does).
- **No payouts, refunds, disputes, 3-D Secure, cancel or sweeper.** They reuse the same three tools shown here (a key derived from a committed ID, a compare-and-set, a posting with a unique `(kind, ref)`); articles 343–345 design them. The reconciliation's "ask the PSP" fix is the sweeper's move, run once a day.
- **Reconciliation does one of article 345's three comparisons**: our ledger against the PSP's report. There is no bank statement because there are no payouts to a bank. Breaks are stored per day with their bin; there is no finance work queue.
- **The checkout tables stand in for the order service**, and the buyer comes from the checkout (in production, from the session token).
- **The outbox is written but not relayed.** The point here is that the message commits with the status change; article 175 covers the relay.
- **No cached balance rows**: balances are sums of entries, which is fine at this size (344 explains `account_balance` and checkpoints).
- **Decline reasons are not stored**; a decline only sends the payment back to `requires_payment_method`.
- **The webhook secrets in `application.yml` are demo values**; real ones come from a secret store.
