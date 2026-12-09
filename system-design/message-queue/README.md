# Message queue

One partition of a log-based message queue, replicated on three brokers: a Spring Boot app that stores record batches in segment files and replicates them leader-to-follower over HTTP. Nothing else runs; there's no database. It's the companion project of the last two parts of the distributed message queue series:

- 323: [Design a Distributed Message Queue, Part 3: Storage, Producer and Consumer Flows](/system-design/sd-message-queue-storage)
- 324: [Design a Distributed Message Queue, Part 4: Rebalancing, Replication, ISR and Delivery Semantics](/system-design/sd-message-queue-replication)

It shows three ideas and nothing else:

| Concept | Where in the code | Proved by |
|---|---|---|
| **The storage engine.** A partition is a directory of segment files named after their first offset (zero-padded to 20 digits); only the active one is appended to, with no fsync. A sparse index (one entry per 4 KiB) plus a scan of 61-byte batch headers finds the batch containing any offset. Reads send whole batches, never past the high watermark, with `FileChannel.transferTo`. A restart checks every batch's CRC and cuts a torn or corrupt tail. | `RecordBatch`, `Segment`, `OffsetIndex`, `PartitionLog` | `PartitionLogTest` |
| **Retries without duplicates.** The leader keeps each producer ID's epoch and last five batches. A retried batch gets its original offset back and stores nothing; a gap is refused with `OUT_OF_ORDER_SEQUENCE`, so retries can't reorder; an older epoch is fenced. The state is rebuilt from the log on restart. | `ProducerStateTable`, `Dedup`, `PartitionLog.append` | `IdempotentProducerTest`, `PartitionLogTest`, `PartitionTest`, `ClusterIT` |
| **When a record counts as stored.** Followers fetch like consumers; the fetch offset tells the leader what they have. The high watermark is the lowest log end in the ISR, and an `acks=all` producer waits (in the purgatory) until it passes its batch. A follower that hasn't caught up for `replica.lag.time.max.ms` leaves the ISR; below `min.insync.replicas` = 2, `acks=all` writes are refused and the high watermark stops. | `Partition` (`onFollowerFetch`, `advanceHighWatermark`, `maybeShrinkIsr`), `Purgatory`, `ReplicaFetcher` | `PartitionTest`, `ClusterIT` |

```
 producer ──POST /produce──►  broker1 (leader)  ◄──GET /fetch?replicaId=2&offset=LEO── broker2 (follower)
 consumer ──GET /records───►  segments + index  ◄──GET /fetch?replicaId=3&offset=LEO── broker3 (follower)
                              ISR, high watermark, purgatory
```

## Code map

- `RecordBatch`: the 61-byte header with Kafka's v2 field layout (base offset and leader epoch outside the CRC32C) and the records.
- `Segment`: one `.log` file; `append`, `recover` (CRC check, torn-tail cut), `transferTo` (article 323's snippet), `scanToBatchContaining`, `endOfBatchesBelow`. `OffsetIndex`: the sparse index, in memory.
- `PartitionLog`: the segments, `append` (article 323's snippet), `appendAsFollower`, `roll`, `read`, recovery at start-up. `ProducerStateTable` + `Dedup`: the sequence check.
- `Partition`: leader and follower state, `produce`, `onFollowerFetch` + `advanceHighWatermark` (article 324's snippet), `maybeShrinkIsr` (every second), long polls. `Purgatory`: waiting `acks=all` requests. `ReplicaState`: what the leader knows about one follower.
- `ReplicaFetcher`: the follower's fetch loop. `BrokerApi`: `POST /produce`, `GET /fetch` (raw batches), `GET /records` (the same as JSON), `GET /partition` (state).

## Run it

```bash
docker compose up --build -d        # broker1 (leader) on :8231, broker2 on :8232, broker3 on :8233
```

Tests (14 unit tests, then one integration test that starts three brokers in one JVM), all inside Docker:

```bash
docker run --rm -v "$PWD":/w -w /w -v sd-m2:/root/.m2 eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

## Try this

1. **Produce with `acks=all`, and see what each broker knows.** Producer 4711 sends its first batch (sequence 0):

   ```bash
   curl -s -X POST localhost:8231/produce -H 'Content-Type: application/json' \
     -d '{"producerId":4711,"producerEpoch":0,"baseSequence":0,"records":["L-1 paid","L-2 paid","L-3 paid"]}'
   # {"baseOffset":0}
   curl -s localhost:8232/partition
   # {"brokerId":2,"role":"follower",...,"logEndOffset":3,"highWatermark":3,...}
   ```

   The answer came only after both followers' next fetches moved the leader's high watermark to 3. A follower learns the new high watermark from the response to that fetch, so for up to half a second (its long poll) `/partition` on broker 2 can still show `"highWatermark":0` with `"logEndOffset":3`.

2. **Offsets point inside batches.** Ask for offset 1: the broker sends the whole batch from offset 0, and the reader skips record 0 (here `/records` does what a client library would):

   ```bash
   curl -s 'localhost:8231/records?offset=1'
   # {"highWatermark":3,"records":[{"offset":1,"value":"L-2 paid"},{"offset":2,"value":"L-3 paid"}]}
   ```

3. **Retry and gap.** Send the same batch again (its acknowledgement "was lost"): `{"baseOffset":0}` again, and `/partition` still shows `"logEndOffset":3`. Skip ahead to `"baseSequence":5`: `409 {"error":"OUT_OF_ORDER_SEQUENCE","detail":"expected sequence 3, got 5"}`.

4. **Segments and the sparse index.** Write 300 batches of 10 records (about 140 KB):

   ```bash
   for s in $(seq 3 10 2993); do
     curl -s -o /dev/null -X POST localhost:8231/produce -H 'Content-Type: application/json' -d "{\"producerId\":4711,\"producerEpoch\":0,\"baseSequence\":$s,\"records\":[$(printf '"order paid, 42.00 EUR, card ending 4242",%.0s' {1..9})\"last of batch $s\"]}"
   done
   curl -s localhost:8231/partition
   ```

   `"logEndOffset":3003` and three segments of at most 64 KiB (`mq.segment-bytes` in `application.properties`; Kafka's default is 1 GiB), named after their first offsets (`00000000000000000000.log`, `00000000000000001393.log`, `00000000000000002783.log`); a full one holds 139 batches and has 16 index entries, one per 4 KiB. The followers' `/partition` lists the same files with the same sizes: they store the leader's bytes.

5. **Lose a zone, then another.** `docker compose stop broker3`, then produce the next batch (`"baseSequence":3003`). It waits about 10 s and then answers `200`: broker 3 was still in the ISR, so the high watermark couldn't pass the batch until the leader dropped broker 3 (`replica.lag.time.max.ms`, 10 s in the compose file, 30 s in Kafka). The leader's log shows `ISR [1, 2, 3] -> [1, 2]`.

   `docker compose stop broker2`, wait 10 s for `"isr":[1]` in `/partition`, and produce `"baseSequence":3004`:

   ```
   {"error":"NOT_ENOUGH_REPLICAS","detail":"ISR [1] is below min.insync.replicas 2"}     (HTTP 503)
   ```

   The same batch with `"acks":"1"` is accepted (`{"baseOffset":3004}`), but `/records?offset=3004` doesn't show it: with one copy the high watermark doesn't move (Kafka's rule since eligible leader replicas, KIP-966).

6. **A follower comes back.** `docker compose start broker2`: within a few seconds it fetches from its log end, rejoins (`ISR [1] -> [1, 2]`), and the `acks=1` record becomes readable. `acks=all` writes succeed again: `"baseSequence":3005` gives `{"baseOffset":3005}`.

7. **Restart the leader.** `docker compose restart broker1`: it reopens its segments (checking every CRC), rebuilds the producer state, and resending the last `acks=all` batch (`"baseSequence":3005`) still returns its original offset. Consumers see `"highWatermark":0` for about 10 s: the restarted leader starts with all three brokers in the ISR and knows nothing of their logs, so the high watermark waits until broker 2 has fetched and the still-stopped broker 3 has been dropped. Kafka avoids this pause by checkpointing the high watermark to disk and keeping the ISR in the controller's metadata.

Clean up: `docker compose down -v && docker rmi message-queue:1.0.0`.

The tests drive what curl can't (an injected clock replaces the waits):

- `PartitionLogTest`: 600 random batches over several 256 KiB segments: every file is named after its base offset, the index has about one entry per 4 KiB, and 500 random offsets each find the one batch that contains them; reads stop below the high watermark and send whole batches; a socket that takes 1,000 bytes per call still receives every byte (one `transferTo` call can send less than asked); a torn tail is cut on restart and a retry of the last batch is still a duplicate; a corrupt CRC cuts there and drops later segments.
- `IdempotentProducerTest`: article 323's three scenarios with the same numbers (retry after a lost ack gets offset 20; after five newer batches `expected sequence 80`; a gap `expected sequence 20`, then the retries land in order), epoch fencing, and duplicates without a producer ID.
- `PartitionTest`: the four moments of article 324's high watermark figure (1,000 to 1,010); a silent follower stays in the ISR for exactly 30 s, its removal completes the waiting `acks=all` write; below min ISR writes are refused and `acks=1` records stay above the high watermark until a follower rejoins; a follower one batch behind under steady load stays in sync; a timed-out produce is safe to retry.
- `ClusterIT`: three brokers over HTTP: replication, a long-poll consumer woken by a commit, ISR shrink after the lag time, `NOT_ENOUGH_REPLICAS` and recovery after a restart.

## What production adds

Articles 321 to 324 cover each of these; they're left out because they don't change the three ideas above:

- **Many topics and partitions**, a controller quorum that stores metadata and ISR changes in a Raft log, and leader election from the ISR and eligible replicas (322, 324). Here leadership is fixed in configuration and the leader accepts its own ISR proposals, so the leader epoch is always 0 and followers never need to truncate by epoch (324's deep dive 2).
- **A binary protocol over TCP**, with batches built and compressed by the client, fetch sessions, and `sendfile`. Here the producer sends JSON and the broker builds the batch; `transferTo` writes into the HTTP response stream, which the JDK copies through a buffer, while a socket channel target would use `sendfile` on Linux.
- **Index files on disk** (`.index`, `.timeindex`), a high-watermark checkpoint, producer-state snapshots, a recovery point so restarts don't scan whole logs, retention, compaction and tiered storage (323).
- **Consumer groups, committed offsets, share groups and transactions** (324).
- **TLS, quotas and access control** (321, 323).
