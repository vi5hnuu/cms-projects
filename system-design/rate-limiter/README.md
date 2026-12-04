# rate-limiter: a rate limiting service with shared counters in Redis

A rate limiter in front of a toy version of Cropwell's image API (renders, uploads, sign-in), built to show how the algorithms, rules, responses and failure handling of a real limiter fit together, and what goes wrong when several instances share a limit. Two identical instances run against one Redis.

What it demonstrates:

- **Three algorithms, one atomic script.** Token buckets stored as GCRA, sliding window counters and fixed window counters, all checked by one Lua script per request, [`check_all.lua`](src/main/resources/scripts/check_all.lua): it checks every limit that applies and charges them only if all pass, using Redis's clock, with every key's expiry set in the same step.
- **Rules as data**, in [`rules/cropwell.yaml`](src/main/resources/rules/cropwell.yaml): per API key, per account (all of its keys together), per IPv4 address or IPv6 /64 prefix; every matching rule applies; validated at startup (no limit of 0, no unknown fields); **shadow mode** per rule.
- **What a refused client gets:** `429` with `Retry-After`, `RateLimit-Policy` and `RateLimit` headers following [draft-ietf-httpapi-ratelimit-headers-12](https://datatracker.ietf.org/doc/draft-ietf-httpapi-ratelimit-headers/) (also on every allowed response), and a problem-details body naming the rule.
- **Failing open, or closed to a local limit.** Redis calls time out after 20 ms. Then requests go through unchecked and are counted in a `ratelimit.fail_open` metric, except rules marked `fail_mode: closed` (sign-in), which a strict limit in the instance's own memory enforces instead.
- **Shared versus per-instance counting.** `RATELIMIT_STORE=local` makes each instance count on its own, as NGINX's `limit_req` or Envoy's local rate limit filter do; the load test shows the difference.

## Course articles

- [268 Rate Limiting, Part 1: Token Bucket and Leaky Bucket](/system-design/sd-rate-limiting-buckets): the token bucket and GCRA.
- [269 Rate Limiting, Part 2: Fixed Window, Sliding Log and Sliding Window Counter](/system-design/sd-rate-limiting-windows): the window counters and how accurate they are.
- [270 Rate Limiting, Part 3: Designing a Rate Limiter Service: Rules, Headers and Placement](/system-design/sd-rate-limiter-design): the design this project implements: descriptors, rules, check all then charge all, the response, failing open.
- [271 Rate Limiting, Part 4: Race Conditions, Synchronization and Performance at Scale](/system-design/sd-distributed-rate-limiting): `check_all.lua`, the races it avoids, and local versus global counters.

| Idea | Code | Article |
|---|---|---|
| Token bucket as GCRA | `check_all.lua` (`gcra`), `limiter/LocalLimit.Gcra` | [268](/system-design/sd-rate-limiting-buckets) |
| Sliding window counter, fixed window | `check_all.lua` (`sliding`, `window`), `LocalLimit.SlidingWindowCounter`, `LocalLimit.FixedWindowCounter` | [269](/system-design/sd-rate-limiting-windows) |
| Descriptors, client keys, IPv6 /64, X-Forwarded-For | `web/DescriptorResolver` | [270](/system-design/sd-rate-limiter-design) |
| Rules file, validation, shadow mode, fail mode | `rules/RuleSet`, `rules/Rule` | [270](/system-design/sd-rate-limiter-design) |
| The middleware: 429, Retry-After, RateLimit headers, fail open | `web/RateLimitFilter` | [270](/system-design/sd-rate-limiter-design) |
| Check all, then charge all, atomically; hash tags | `check_all.lua`, `limiter/RedisLimiter` | [270](/system-design/sd-rate-limiter-design), [271](/system-design/sd-distributed-rate-limiting) |
| Per-instance counters | `limiter/LocalLimiter` | [271](/system-design/sd-distributed-rate-limiting) |

`check_all.lua` is the script from article 271 with two additions, marked `(+)` in the file: a third kind of limit, `sliding,<limit>,<window_ms>`, for the sliding window counter (one hash per limit holding the window number, its count and the previous window's count), and, when every limit passes, each limit's remaining quota in the reply, which the `RateLimit` header needs.

## Architecture

```
 client ──► app1 :8091 ┐    RateLimitFilter (every /v1 request)
 client ──► app2 :8092 ┘      1. DescriptorResolver: plan, account, key, endpoint, ip64
                              2. RuleSet.match: every rule that applies
                              3. Limiter.checkAll ──── one EVALSHA check_all.lua ───► Redis 8
                                   (20 ms timeout)       keys rl:{acct_2209}:...      (noeviction)
                              4a. allowed: RateLimit headers, then the endpoint
                              4b. refused: 429 + Retry-After + headers + problem body
                              4c. Redis unavailable: fail open (metric), or a strict
                                  LocalLimiter for fail_mode: closed rules
                              5. shadow rules: checked and charged, only reported
```

All keys of one request share a hash tag (the account, or the IP prefix for anonymous requests), so the script would also run on a Redis cluster, where a script may only touch keys in one slot. The demo's API keys are in `application.yml`:

| Key | Account | Plan |
|---|---|---|
| `k_7f3a`, `k_9c21` | `acct_2209` | free: renders 5/s burst 20 per key, uploads 60 per 60 s per key (sliding), 10,000 per day per account |
| `k_p100` | `acct_3105` | pro: renders 50/s burst 200, uploads 600 per 60 s |

Requests without a valid key count as anonymous: they're limited per IP (the `anonymous` rule, in shadow mode) and the render and upload endpoints answer `401`. `POST /v1/sign-in` needs no key and is limited per IP, 5 at once then one per 5 s, failing closed.

## Run it

Requires only Docker.

```bash
docker compose up --build -d      # app1 on localhost:8091, app2 on localhost:8092, Redis
docker compose ps                 # wait until both apps are healthy (about 10 s)
docker compose down               # stop and delete everything
```

## Try this

Counts and times below are from one run. Requests sent one at a time with curl take a few milliseconds each, so buckets refill a little while they run.

**1. A burst, served by both instances from one bucket.** Twenty renders fit in the bucket; after that, 5 per second:

```bash
A='Authorization: Bearer k_7f3a'
curl -s -i -X POST localhost:8091/v1/renders -H "$A"
# HTTP/1.1 200
# RateLimit-Policy: "free-renders";q=20;w=4, "account-daily";q=10000;w=86400
# RateLimit: "free-renders";a=19;w=1, "account-daily";a=9999;w=45830
for i in $(seq 1 25); do curl -s -o /dev/null -w "%{http_code} " -X POST localhost:8092/v1/renders -H "$A"; done
# 200 200 ... 429 429 429   (19 or 20 more served, the rest refused)
```

The second instance continued the bucket the first one started. `RateLimit-Policy` describes a bucket as its burst (`q=20`) and the time to refill it (`w=4` seconds), the approximation article 270 describes; `w` on `account-daily` is the seconds left until midnight UTC.

**2. A refusal that says why and when.** Uploads use a sliding window counter, 60 per 60 seconds per key:

```bash
B='Authorization: Bearer k_9c21'
for i in $(seq 1 60); do curl -s -o /dev/null -w "%{http_code} " -X POST localhost:809$((i % 2 + 1))/v1/uploads -H "$B"; done
# 200 x 60
curl -s -i -X POST localhost:8091/v1/uploads -H "$B"
# HTTP/1.1 429
# Retry-After: 42
# RateLimit-Policy: "free-uploads";q=60;w=60, "account-daily";q=10000;w=86400
# RateLimit: "free-uploads";a=0;w=42
# Content-Type: application/problem+json
#
# {"type":"https://docs.example.com/errors/rate-limited","title":"Rate limit reached","status":429,
#  "detail":"Rule free-uploads allows 60 requests per 60 s per key. Try again in 42 seconds.","rule":"free-uploads"}
```

`Retry-After` depends on when in the minute you send them: all 60 are in the current window, so the client waits for the next window plus the second it takes for the previous window's weight to drop below 59 (60 × 59/60). From then on uploads come back gradually, one per second, which is how a sliding window counter recovers. Only the refusing rule appears in `RateLimit`, and the refused request cost no daily quota.

**3. Many clients, two instances, one limit.** The load test sends 600 uploads with one key from 32 concurrent clients, alternating between the instances:

```bash
docker compose run --rm --no-deps loadtest /v1/uploads k_7f3a 600 http://app1:8080 http://app2:8080
# 600 requests to /v1/uploads with key k_7f3a from 32 concurrent clients in 497 ms
#   http://app1:8080   served   29  refused (429)  271  other {}  fail-open so far 0
#   http://app2:8080   served   31  refused (429)  269  other {}  fail-open so far 0
#   total served: 60
```

Exactly 60 between them: every decision is one atomic script on the shared counters. Now let each instance count on its own and run it again:

```bash
RATELIMIT_STORE=local docker compose up -d --wait
docker compose run --rm --no-deps loadtest /v1/uploads k_7f3a 600 http://app1:8080 http://app2:8080
#   http://app1:8080   served   60  refused (429)  240  ...
#   http://app2:8080   served   60  refused (429)  240  ...
#   total served: 120
docker compose up -d --wait       # back to shared counters
```

Two instances, twice the limit: what per-server limiters do when a client's requests are spread over the servers (article 271).

**4. Redis goes away.**

```bash
docker compose stop redis
for i in $(seq 1 40); do curl -s -o /dev/null -w "%{http_code} " -X POST localhost:8091/v1/renders -H "$A"; done
# 200 x 40, and no RateLimit headers: nothing was checked
for i in $(seq 1 8); do curl -s -o /dev/null -w "%{http_code} " -X POST localhost:8091/v1/sign-in; done
# 200 200 200 200 200 429 429 429
curl -s localhost:8091/actuator/metrics/ratelimit.fail_open       # "value":40.0
curl -s localhost:8091/actuator/metrics/ratelimit.local_fallback  # "value":8.0
docker compose start redis
sleep 5; curl -s -i -X POST localhost:8091/v1/sign-in | grep RateLimit   # from Redis again: "sign-in";a=4;w=5
```

Renders fail open: a few minutes without exact limits beats an outage of the whole API. Sign-in is a security limit, so it falls back to a strict limit in each instance's memory instead of letting password guesses through. A stopped Redis refuses connections, so calls fail at once; a Redis that hangs (a failover in progress, or `docker compose pause redis`) costs each request the 20 ms timeout first. Other metrics: `ratelimit.decisions` (tags `rule`, `outcome`) and `ratelimit.shadow.would_refuse`.

The client reconnects to Redis within a few seconds of its restart; until then sign-in is still answered by the exhausted local limit (`429`, `"sign-in";a=0`). The Redis client is set to reject commands while disconnected rather than queue them (Lettuce's default), so a stopped Redis costs no waiting at all.

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v rl-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

Unit tests (`*Test`) drive the in-memory algorithms with exact times. Integration tests (`*IT`) run against a real Redis 8.12 in a container started by Testcontainers (hence the Docker socket; on Linux without Docker Desktop, drop the `TESTCONTAINERS_HOST_OVERRIDE` line and add `--network host`). `check_all.lua` decides with Redis's own clock, so the script tests read that clock (`TIME`) too, and use refill rates slow enough (one token per 100 s) that no count depends on how fast the test machine is. The test rules are in `src/test/resources/rules/test.yaml`.

| Test | What it proves |
|---|---|
| `GcraTest` | exactly 20 at once, then exactly one per 200 ms however hard the client pushes; a client at 20/s gets 69 in 10 s (article 268); with 0.4 tokens the wait is 120 ms |
| `WindowAlgorithmsTest.fixedWindowAdmitsTwiceTheLimit...` | 120 requests around a minute boundary: the fixed window lets all 120 through, the sliding log and the sliding window counter 60 |
| `WindowAlgorithmsTest.slidingCounterStaysCloseToTheExactLog...` | 200 seeded clients with busy and quiet spells for 30 minutes: the counter admits within a few percent of the exact log (+3.2%; the fixed window +12.0%), its busiest 60 s is 102 against the fixed window's 120 (limit 60) |
| `WindowAlgorithmsTest.slidingCounterWaitIsExact` | the computed wait is the first millisecond the request fits |
| `RuleSetTest` | every matching rule applies; anonymous traffic gets only per-IP rules; bad rules are refused at load |
| `DescriptorResolverTest` | IPv6 addresses of one /64 are one client; X-Forwarded-For is ignored unless trusted, and then only its last entry counts; unknown keys are anonymous |
| `CheckAllScriptIT.sixtyQuickRequests...` | article 271's lab: 20 served, 40 refused by the bucket, and the daily counter shows 20 |
| `CheckAllScriptIT.allOrNothing...` | a request refused by the daily limit leaves the bucket untouched (and the reverse, above) |
| `CheckAllScriptIT.gcraAllowsExactlyTheBurstThenTheRate` | on Redis's clock: 5 at once, then one per 500 ms, matching the GCRA formula |
| `CheckAllScriptIT.fourTenthsOfATokenMeansWait120Ms` | the script's wait agrees with article 270's practice answer |
| `CheckAllScriptIT.slidingWindowScriptMatchesTheJavaCounter` | the Lua sliding counter computes the same wait as the Java one |
| `CheckAllScriptIT.everyKeyGetsItsExpiryInTheSameStep` | no key is ever left without a TTL (race 2 of article 271) |
| `CheckAllScriptIT.checkThenActOverAdmits...` | race 1, made deterministic: 8 callers all read 99 before any writes, so GET-then-INCR admits 8 and the counter ends at 107; the script admits exactly 1 |
| `RateLimitHttpIT` | the 429: status, `Retry-After`, `RateLimit-Policy`, `RateLimit`, problem body; the account limit sums two keys and its refusal charges no bucket; a shadow rule never refuses but counts "would refuse" |
| `LimiterDownIT` | with Redis paused, renders all pass and `fail_open` counts each; sign-in gets 3 then 429 from the local fallback; decisions return to Redis once it answers |
| `MultiInstanceIT` | two app instances, 32 concurrent clients, 400 requests: exactly 50 of a bucket and 40 of a sliding window are served, and the daily counter shows 90; with per-instance counters, 100 of the bucket's 50 |

## Simplified compared with production

- **The limiter is a filter inside the app**, not a separate rate limit service that an Envoy gateway calls over gRPC (article 270's design). The request path is the same; a real deployment adds the gateway's local token bucket as a backstop.
- **Rules are read once at startup.** Article 270's pipeline (rules in Git, overrides in the accounts database, versioned rule sets pushed and swapped without a restart) isn't built, and there are no per-customer overrides or request costs.
- **API keys come from configuration**; a real gateway authenticates them against an auth service.
- **One Redis, not a cluster.** The keys are tagged so that the script would run on a cluster, but replication, failover and `NOSCRIPT` after a failover are only described in article 271. Spring sends the script with `EVALSHA` and falls back to `EVAL` when Redis doesn't have it.
- **No circuit breaker.** While Redis hangs, every request waits for the 20 ms timeout before failing open; a production limiter would stop calling Redis for a few seconds after repeated failures.
- **The local counters are never cleaned up** and share one lock; they exist to show per-instance counting and the fail-closed fallback.
- **Fixed windows use the app's clock for the window name** (`rl:{acct_2209}:account-daily:2026-12-03T00:00:00Z`) and Redis's clock for nothing else; GCRA and sliding windows decide with Redis's `TIME`.
