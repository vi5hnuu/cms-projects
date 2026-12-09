# Job scheduler

A small, runnable version of the distributed job scheduler from the System Design course:

- 359: [Design a Distributed Job Scheduler, Part 1: Requirements and Architecture](/system-design/sd-job-scheduler-requirements)
- 360: [Design a Distributed Job Scheduler, Part 2: Leases, Retries, Exactly-Once Execution and Cron at Scale](/system-design/sd-job-scheduler-deep-dive)
- 375: [Exercises: Full Design Problems with Model Answers](/system-design/sd-exercises-full-designs) (webhook delivery and online judge exercises)

One Spring Boot service (Java 25, Spring Boot 4.2) and one PostgreSQL. Nothing else.

```
POST /v1/schedules ──► schedules (next_fire_at index, 8 shards)
                              │  TimerNode: holds shard leases, fires every 200 ms
                              ▼  FireStep: check lease token → lock due rows → insert runs → advance (one transaction)
                          runs  (the ready queue; the articles use Kafka here)
                       ┌──────┴───────┐
        WebhookDispatcher             pull workers: POST /v1/queues/{q}/runs:lease,
        POST + run headers,           /v1/runs/{id}:heartbeat | :complete | :fail
        retries with backoff          (409 for a stale lease token)
```

## The four ideas, and where they live

| Idea (article) | Code | Proved by |
|---|---|---|
| **One run per occurrence, with a stable run ID.** `<schedule id>@<occurrence UTC>`; a crash before commit loses nothing, and the next pass repeats the same IDs (359, stage 4) | `FireStep.fire`, `Schedules.lockDue` (`FOR UPDATE SKIP LOCKED`, due by the database's clock), `Runs.insertReady` (`ON CONFLICT DO NOTHING`), `Occurrence` | `FireStepIT` |
| **Shard ownership by lease, with fencing.** A lease row per shard in the same database; the fire transaction checks the token `FOR SHARE`; a frozen ex-owner can't fire (360, deep dive 1) | `ShardLeases`, `TimerNode` (renew every 3 s, stop after 7 s on its monotonic clock, release on shutdown), `StaleLeaseException`; `idle_in_transaction_session_timeout = 5s` in `application.yml` | `ShardLeaseIT` |
| **Pull leases with heartbeats and per-run tokens.** Expiry hands the run to another worker as the next attempt; the old token gets `409`; a run that kills every worker ends `dead` (360, deep dive 2) | `Runs.claimFromQueue`, `heartbeat`, `complete`, `fail`; `PullController` | `PullLeaseIT` |
| **Cron in a time zone, missed runs, DST, retries.** `latest`/`all`/`none`; a fixed hour fires once per local day (spring gap moves forward, autumn repeat fires the first), a wildcard hour fires every real instant; webhook retries at 10 s × 4^(n−1) ±20%, six attempts, other `4xx` dead at once (360, deep dives 4 and 7) | `NextFire`, `MissedPolicy`, `RetryPolicy`, `WebhookDispatcher` | `NextFireTest`, `MissedPolicyTest`, `RetryPolicyTest`, `WebhookDispatchIT` |

## Run it

```sh
docker compose up --build -d          # app on http://localhost:8080 + PostgreSQL 18
docker compose logs app | grep owns   # "timer-… owns shard 0 with token 1" … shard 7
```

Tests (unit + integration with a real PostgreSQL through Testcontainers), all in Docker:

```sh
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

29 tests: 12 unit tests, 17 integration tests.

## Try this

**1. The DST rule shows up at create time.** The answer lists the next three occurrences in UTC:

```sh
curl -s -X POST localhost:8080/v1/schedules -H 'Content-Type: application/json' \
  -d '{"schedule": {"cron": "30 2 * * *", "time_zone": "Europe/Berlin"}, "target": {"queue": "exports"}}'
# {"id":1,"next_occurrences":["…T01:30:00Z", …]}   01:30 UTC in winter, 00:30 UTC in summer
```

`NextFireTest` pins the two 2027 nights: 28 March fires at 01:30 UTC (03:30 local, the gap rule), 31 October once at 00:30 UTC.

**2. A one-time job, a pull worker, and a stale token.** Create a job due in 3 seconds, lease it for 5 seconds, let the lease run out, lease it again as another worker:

```sh
AT=$(date -u -v+3S +%Y-%m-%dT%H:%M:%SZ)    # GNU date: date -u -d '+3 sec' +%Y-%m-%dT%H:%M:%SZ
curl -s -X POST localhost:8080/v1/schedules -H 'Content-Type: application/json' \
  -d "{\"schedule\": {\"at\": \"$AT\"}, \"target\": {\"queue\": \"exports\"}, \"payload\": {\"day\": \"2027-03-01\"}}"
# {"id":2,…}
sleep 4
curl -s -X POST 'localhost:8080/v1/queues/exports/runs:lease' -H 'Content-Type: application/json' \
  -d '{"worker": "w1", "lease_seconds": 5}'
# [{"run_id":"2@…Z","attempt":1,"lease_token":1,…,"payload":{"day": "2027-03-01"}}]
sleep 6                                       # w1 "freezes" past its lease
curl -s -X POST 'localhost:8080/v1/queues/exports/runs:lease' -H 'Content-Type: application/json' -d '{"worker": "w2"}'
# [{"run_id":"2@…Z","attempt":2,"lease_token":2,…}]     same run ID, next attempt, higher token
RUN='2@…Z'                                    # paste the run_id
curl -s -X POST "localhost:8080/v1/runs/${RUN}:complete" -H 'Content-Type: application/json' -d '{"lease_token": 1}'
# {"error":"stale lease token: stop working on this run"}   (409)
curl -s -X POST "localhost:8080/v1/runs/${RUN}:complete" -H 'Content-Type: application/json' -d '{"lease_token": 2}'
# {"state":"succeeded"}
```

**3. Webhook retries.** Point a schedule at a port where nothing listens, then watch the run:

```sh
curl -s -X POST localhost:8080/v1/schedules -H 'Content-Type: application/json' \
  -d "{\"schedule\": {\"at\": \"$(date -u +%Y-%m-%dT%H:%M:%SZ)\"}, \"target\": {\"url\": \"http://localhost:9/hook\"}}"
# {"id":3,…}
curl -s localhost:8080/v1/schedules/3/runs
# [{"run_id":"3@…","state":"ready","attempt":1,"next_attempt_at":"… about 10 s later","last_error":"ConnectException"}]
```

Ask again over the next minutes: attempt 2 about 10 s after the first, attempt 3 about 40 s after that, then 160 s, 640 s, 2,560 s; after the sixth failure the run is `dead`. The run ID never changes. A webhook call carries `Scheduler-Run-Id`, `Scheduler-Attempt` and `Scheduler-Scheduled-For` (see `WebhookDispatchIT`).

Clean up: `docker compose down -v && docker rmi job-scheduler-app`.

## What is simplified, and what production adds

- **A `runs` table instead of Kafka.** Firing, inserting runs and advancing commit in one transaction, so the "publish, then commit" crash window of part 1 becomes a plain rollback. At the articles' scale (5.6 million runs due in the busiest second) the hand-off goes through a topic keyed by account, and dispatchers drop repeated run IDs (360, deep dive 3).
- **8 shards in one database; one timer node takes every free shard.** Production spreads 64 shards over 8 clusters and each node aims for 64 ÷ N shards.
- **Only `cron` (five fields) and `at` schedules.** No `every`, no flexible windows with a hashed offset, no pause/resume, no `Idempotency-Key` on create, no accounts, quotas or per-account concurrency caps, no overlap policy.
- **Retries:** no `Retry-After`, no `max_age`, no circuit breaker per endpoint, no redrive endpoint (a dead run stays `dead`), no HMAC signature header. The dispatcher waits for its whole batch of up to 50 calls before taking the next; production keeps calls in flight asynchronously under per-account caps.
- **Skipped occurrences are not recorded** as `skipped` runs; the policy just doesn't create them.
- **No timing wheel:** the timer polls every 200 ms, so a run can be up to ~200 ms late (360, deep dive 5).
