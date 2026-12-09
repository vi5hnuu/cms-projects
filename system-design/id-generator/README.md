# Id generator

A Snowflake-style ID service: one Spring Boot app that hands out roughly time-ordered 64-bit IDs, plus PostgreSQL as the lease store for node numbers. It is the companion project of [article 310, Design a Unique ID Generator Service from Requirements to Deep Dive](/system-design/sd-unique-id-service-design), and builds on [article 216, Snowflake IDs](/system-design/sd-ids-snowflake), and [article 192, distributed locks and leases](/system-design/sd-distributed-locks-leases).

It shows three ideas and nothing else:

| Concept | Where in the code | Proved by |
|---|---|---|
| **The layout:** sign bit 0, 41 bits of ms since 2026-01-01 UTC, 3 bits region, 7 bits node, 12 bits sequence, decoded by arithmetic alone | `IdLayout` | `IdLayoutTest`, `IdApiIT` |
| **Clocks that jump.** A step back of up to 10 ms is waited out; a larger one is refused (`503 clock-behind`) until the clock passes the last millisecond used; 4,096 IDs in one ms roll over to the next ms. Before claiming, the node's clock must be within 500 ms of the store's `now()`; a renewal showing more than 1 s drains the node. | `IdGenerator.next`, `LeaseKeeper` | `IdGeneratorTest`, `LeaseKeeperIT` |
| **Node numbers that can never be held twice.** Claim the longest-free number (`FOR UPDATE SKIP LOCKED`), renew every 10 s, generation checked on renewal, 60 s quarantine after expiry. IDs can't be fenced, so the holder writes a deadline (its clock + 50 s) and never mints a later time; the next holder gets `not_before` = old deadline + 1 and waits for it. | `LeaseStore`, `LeaseKeeper`, `IdGenerator.start` | `LeaseStoreIT`, `LeaseKeeperIT` |

```
 client ──POST /v1/ids:generate──►  node1 (region 1, node 0)  ─┐  claim / renew every 10 s
 client ──POST /v1/ids:generate──►  node2 (region 1, node 1)  ─┴─►  PostgreSQL: id_workers
                                    (IDs never touch the store)
```

## Code map

- `IdLayout`: bit layout, epoch, `decode`.
- `IdGenerator`: `next(count)` (the article's snippet), `start` (after a claim: behave as if `not_before - 1` were full), `extend`, `stop`.
- `Lease`: the confirmed lease; `deadlineMs()` is the wall deadline, or "passed" once 50 s have run out on the monotonic clock.
- `LeaseStore`: the claim and renew statements on `id_workers` (`src/main/resources/db/migration/V1__id_workers.sql`).
- `LeaseKeeper`: every 10 s, claim (after the clock check) or renew (and check the clock again).
- `IdController`: `POST /v1/ids:generate`, `GET /v1/ids/{id}`, 400/503 problem details. `IdNodeHealth`: readiness DOWN while the node can't issue.

## Run it

```bash
docker compose up --build -d        # node1 on :8131, node2 on :8132, PostgreSQL
```

Tests (unit tests, then integration tests on a real PostgreSQL via Testcontainers), all inside Docker:

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

## Try this

1. **Two nodes, two numbers.** Ask each node for IDs and decode one from each:

   ```bash
   curl -s -X POST localhost:8131/v1/ids:generate -H 'Content-Type: application/json' -d '{"count": 3}'
   # {"ids":["124026375283146752","124026375283146753","124026375283146754"]}
   curl -s localhost:8131/v1/ids/124026375283146752
   # {"id":"124026375283146752","time":"2026-12-09T05:56:32.166Z","region":1,"node":0,"sequence":0}
   ```

   Node2's IDs decode to `"node":1`. The lease table shows both holders, generation 1, with an expiry about 60 s ahead and a deadline (in ms since the epoch) about 50 s ahead:

   ```bash
   docker compose exec postgres psql -U ids -d ids -c \
     "SELECT worker, holder, generation, expires_at, last_ms, deadline_ms FROM id_workers WHERE holder IS NOT NULL"
   ```

2. **Every start claims afresh.** `docker compose restart node1`, then generate and decode again: `"node":2`. Number 0 is still leased to the old process until it expires, and then quarantined for 60 s.

3. **The lease store goes away.** `docker compose stop postgres` and keep generating on node1. It keeps answering `200` for 40 to 50 s (its last confirmed deadline), then:

   ```
   HTTP/1.1 503
   Retry-After: 0
   {"detail":"no valid node-number lease","status":503,"title":"Service Unavailable","type":"no-lease"}
   ```

   and `curl localhost:8131/actuator/health/readiness` reports `idNode` DOWN with `"reason":"no-lease"`. `docker compose start postgres`: within one renewal period (10 s) the node renews or, if its lease expired meanwhile, claims a new number and answers `200` again.

4. **Bad input.** `{"count": 0}` or `{"count": 1001}` gives `400` with a problem-details body.

Clock steps can't be shown with curl (a container can't set its clock), so the tests drive an injected clock instead:

- `IdGeneratorTest`: a 5 ms step back waits and continues above the last ID; a 2 s step back throws `ClockBehindException` until the clock catches up; 4,097 IDs in one ms give sequences 0 to 4,095 and then the next ms; no time past the lease deadline; a refused call leaves no state behind (otherwise a later call could repeat a sequence); a new holder's first ID is at exactly `not_before`; 8 threads × 100,000 IDs are all distinct and each thread's are increasing.
- `LeaseStoreIT`: 16 concurrent claims get 16 different numbers; a full region claims nothing; an expired number stays out for the 60 s quarantine; `not_before` is the old holder's deadline + 1; a stale generation can never renew.
- `LeaseKeeperIT`: a clock 2 s ahead of the store refuses to claim; a renewal showing 1.5 s of skew drains the node; the next holder's generator refuses until its clock passes the old deadline, and its first ID carries `not_before`; a lost lease is replaced by a fresh claim.
- `IdApiIT`: IDs as strings in increasing order, 400 outside 1 to 1,000, and the article's example `119738991108444167` decodes to 2026-11-27 10:00:00.123 UTC, region 1, node 5, sequence 7.

Clean up: `docker compose down -v && docker rmi id-generator:1.0.0`.

## What production adds

Article 310 covers each of these; they are left out because they don't change the concepts above:

- **Client libraries** in each language with an adaptive buffer (about 50 ms of use, discarded after 1 s), client-side load balancing and retry on `503` (deep dive 3).
- **Six nodes per region** in three zones, and a lease store with a synchronous standby so a confirmed renewal survives a failover. Here: two nodes, one PostgreSQL.
- **chrony checks and alerts.** The project checks only the lease store's clock.
- **Per-caller quotas** (`429`) and mutual TLS identities.
- **Several regions**, each with its own lease store; here the region code is just configuration (`IDGEN_REGION`).
