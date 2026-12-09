# Wallet

An event-sourced wallet: one Spring Boot app holding four partitions, each a single thread with its balances in memory and an append-only event log on disk. Transfers between partitions run a debit-first saga. No database, no broker. It is the companion project of the digital wallet series:

- 346: [Design a Digital Wallet, Part 1: Requirements and the In-Memory Approach](/system-design/sd-wallet-requirements) (the API and the dinner scenario)
- 347: [Design a Digital Wallet, Part 2: Distributed Transactions with 2PC, TC/C and Sagas](/system-design/sd-wallet-distributed-transactions)
- 348: [Design a Digital Wallet, Part 3: Event Sourcing, CQRS, Raft and Reproducibility](/system-design/sd-wallet-event-sourcing)

It shows four ideas and nothing else:

| Concept | Where in the code | Proved by |
|---|---|---|
| **A partition as a state machine.** `decide(state, command)` holds every rule and returns events plus the reply. `apply(event)` only does the arithmetic. One thread per partition decides a batch, applies it in memory, appends the whole batch with one write and one fsync (group commit), and only then releases the replies. | `WalletMachine`, `WalletState`, `Partition.run`, `EventLog` | `PartitionTest` |
| **Replay and reproducibility.** State is the log, replayed. A restart loads the latest snapshot (taken every 1,000 events, with a hash) and replays only the tail. A torn last record (bad CRC) is cut off. Any past balance is a replay of the events stamped before that moment. | `Partition.rebuild`, `Snapshots`, `EventLog`, `Replay` | `PartitionTest`, `DinnerScenarioTest`, `TransferFaultsTest` |
| **Debit-first saga across partitions.** The sender's partition debits into its `transit` account and records the transfer in its state. The receiver's partition credits once per transfer ID. The refund happens only after a definite (and sticky) refusal. **The point of no return** is the first credit attempt: after it the transfer only goes forward (`202 pending`). A recovery job drives stuck transfers from the partitions' replayed state, so there is no coordinator log. | `TransferCoordinator`, `RecoveryJob` | `TransferProtocolTest`, `TransferFaultsTest` |
| **Idempotency and the cancel marker.** The transfer ID is derived from the sender wallet plus `Idempotency-Key`, so every retry names the same transfer. A repeat gets the recorded answer and writes no event; the same key with a different body gets `idempotency_key_reused`. A debit that got no answer is followed by `abort`, which leaves a `Cancelled` marker so that a late debit is refused. | `TransferIds`, `WalletMachine.debit`, `Command.Abort` | `TransferProtocolTest`, `WalletApiTest` |

```
client ── POST /v1/transfers ──► WalletController ──► TransferCoordinator (stateless)
                                                        │ debit / abort / cancel / finish   │ credit
                                                        ▼                                    ▼
                                    partition 3 (w_10482)  ...  partition 2 (w_77215)   (4 partitions, hash of wallet ID)
                                    inbox ─► one thread: decide ─► apply ─► append batch ─► fsync ─► reply
                                    /data/partition-N.log  +  /data/partition-N.snapshot.json
```

## Code map

- `Command`, `Event`: what a partition is asked to do, and the facts it records. `Decision` = events + reply.
- `WalletMachine.decide`: all the rules. It stamps `max(clock, last stamp)` into the events. `WalletState.apply`: bookkeeping only. `WalletState.hash()`: SHA-256 of the canonical JSON.
- `Partition`: the processor loop from article 348 (`inbox.drain(MAX_BATCH, MAX_WAIT)`, `machine.decide`, `state::apply`, `log.append`, `log.sync`, `Pending::reply`, `snapshots.requestAt`). Also `crash()`, which drops memory and unsynced bytes, and is used by the tests.
- `EventLog`: lines of `<crc32> <json>`, one fsync per batch, torn tail cut on open. `Snapshots`: state plus position plus hash, ignored if the hash doesn't match.
- `TransferCoordinator`: the protocol from article 347. `Retry.untilAnswered`: bounded retries with backoff and jitter. `RecoveryJob`: every 2 s, it pushes forward transfers left debited for more than 5 s.
- `WalletController`: `PUT /v1/wallets/{id}`, `POST /v1/wallets/{id}/top-ups`, `POST /v1/transfers`, `GET /v1/transfers/{id}`, `GET /v1/wallets/{id}/balance[?at=]`.

## Run it

```bash
docker compose up --build -d        # the service on :8148, data in the wallet-data volume
```

Tests (plain JUnit on real partitions in temporary folders, plus one HTTP test), all inside Docker, about a minute:

```bash
docker run --rm -v "$PWD":/w -w /w -v sd-m2:/root/.m2 eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

## Try this

1. **The dinner scenario from Part 1.** Open three wallets and top up two of them. Top-ups stand in for the payment system:

   ```bash
   for w in w_10482 w_77215 w_shop_3391; do curl -s -X PUT localhost:8148/v1/wallets/$w; echo; done
   curl -s -X POST localhost:8148/v1/wallets/w_10482/top-ups -H 'Content-Type: application/json' \
     -H 'Idempotency-Key: top_501_1' -d '{"amount":{"value":5000,"currency":"EUR"}}'
   curl -s -X POST localhost:8148/v1/wallets/w_77215/top-ups -H 'Content-Type: application/json' \
     -H 'Idempotency-Key: top_502_1' -d '{"amount":{"value":2000,"currency":"EUR"}}'
   ```

   Send the dinner transfer twice with the same key, then reuse the key with another amount:

   ```bash
   D='{"from_wallet":"w_10482","to_wallet":"w_77215","amount":{"value":1840,"currency":"EUR"},"note":"dinner"}'
   K='Idempotency-Key: 3e5d9a6c-41b7-4c2e-8f10-9b2a6d4c7e01'
   curl -s -X POST localhost:8148/v1/transfers -H 'Content-Type: application/json' -H "$K" -d "$D"
   # 201 {"transfer_id":"tr_9512edc2364bb1601162","status":"completed"}   (same body on the retry)
   curl -s -X POST localhost:8148/v1/transfers -H 'Content-Type: application/json' -H "$K" -d "${D/1840/2000}"
   # 422 {"detail":"idempotency_key_reused",...,"transfer_id":"tr_9512edc2364bb1601162"}
   ```

   Next, `w_77215` pays the bakery €45.00 (key `k-9a40`): `422 insufficient_funds`. Then it pays €3.80 (key `k-9a41`): `201`. A transfer to a wallet that was never opened (`w_closed`) is debited, refused by the receiver and refunded: `422 receiver_unavailable`. The balances are now `3160`, `3460` and `380` cents, the same as in Part 1's SQL version.

2. **The log is the truth.** `docker compose exec wallet cat /data/partition-3.log` shows `w_10482`'s partition: `Opened`, `ToppedUp`, `Debited`, `Finished`, and for the refused transfer, `Debited` then `Cancelled` with `"refund":1000`. Each line is `<crc32> <json>`, and every event carries its time stamp. Retries and the reused key added nothing.

3. **Crash and replay.** Run `docker compose kill && docker compose up -d --wait`, then read the balances again. They come back the same, rebuilt from the logs. `GET /v1/transfers/tr_9512edc2364bb1601162` still says `completed`.

4. **The past.** Take the `at` of the dinner's `Debited` line (milliseconds since the epoch) and ask for the balance at that instant, for example `?at=2026-12-09T10:05:02.743Z`. The answer is `5000`, because only events stamped strictly before that moment count. One millisecond later the answer is `3160`. Before the wallet was opened the answer is `404`.

What curl can't show, the tests do:

- `PartitionTest`: a reply waits until its fsync completes. A crash before the fsync loses only events nobody was told about, and the client's retry then succeeds. 2,000 concurrent commands share far fewer than 500 fsyncs. A torn last record is cut off and the log continues after it. A snapshot hashes exactly like a replay up to its position, snapshot plus tail equals the live state, and a tampered snapshot is ignored.
- `DinnerScenarioTest`: article 348's first runnable, end to end. Balances are 31.60, 34.60 and 3.80. `w_77215` at midnight is 38.40, and the bakery at 08:04:30 is 0.00. Five retries write one `Debited` and one `Credited`.
- `TransferProtocolTest`: article 347's crash walk:
  - The coordinator dies after the debit: €18.40 is in flight and the total stays €70.00. Recovery finishes it after 5 s, not before.
  - It dies after the credit: recovery's repeated credit is a no-op.
  - Lost replies are retried without moving money twice.
  - A receiver refusal is refunded, and a retry gets the same `receiver_unavailable`.
  - Three delayed debits, then an abort: the late debits are refused by the marker.
  - An abort that finds the debit goes forward.
  - The receiver is down: `202 pending`, never a refund, and recovery completes the transfer once the receiver is back.
  - 8 concurrent duplicates move the money once.
- `TransferFaultsTest`: 3,000 transfers on 4 partitions with a fixed seed. Faults: lost requests and replies, delayed messages, a coordinator that dies (about 30 times), partitions that crash and rebuild (about 20 times), and closed receivers. Afterwards, wallets plus money in flight equal the top-ups at every check, and in flight ends at 0. No transfer has two debits or two credits. Nobody told "rejected" was paid, and everybody told "completed" was. Every partition's live state hashes the same as a replay of its log. Removing the credit check or the cancel marker makes this test fail.

Clean up: `docker compose down -v && docker rmi wallet:1.0.0`.

## What production adds

Article 348 covers each of these. They are left out because they don't change the concepts above:

- **Replication.** Each partition is a Raft group of three nodes in three zones, and a reply waits until 2 of 3 have the batch on disk. Here there is one local log per partition. Use a library such as Apache Ratis instead of writing Raft yourself.
- **Read models.** History and fast `balance?at=` lookups come from PostgreSQL tables filled by projectors, and an event feed goes to Kafka. Here `?at=` replays the log, which is the audit answer, and there is no `/transactions`.
- **Key expiry.** Idempotency keys expire after 24 h, driven by event time stamps. Here the state keeps every transfer ID. Snapshots go to object storage and are taken by a follower.
- **One-event local transfers.** When both wallets share a partition, one `Transferred` event does the job. Here every transfer takes the saga path, even a local one.
- **Several API servers, auth, frozen wallets, limits, and code versions in events.** Here the service is one process with no authentication. A receiver refuses only when the wallet doesn't exist.
