# URL shortener

A working URL shortener built the way the course designs it: 8-character codes made from IDs claimed in blocks and shuffled with a keyed permutation, a read path that answers most clicks from memory and never waits for anything it can do without, `301` redirects with a deliberately short cache lifetime, and a click pipeline through Kafka into per-minute counts that a replayed batch can't double.

It belongs to these articles:

- 286: [Design a URL Shortener, Part 1: Requirements, Estimation and API](/system-design/sd-url-shortener-requirements): the API (create with `Idempotency-Key`, batch, list with a cursor, get, disable, delete, click counts), problem details errors, alias rules, the `links` table.
- 287: [Design a URL Shortener, Part 2: Redirects, Hash Functions and Base 62](/system-design/sd-url-shortener-design): `301` + `Cache-Control: private, max-age=30`, `404`/`410` with `no-store`, base 62, the Feistel permutation, the block allocator, the read path.
- 288: [Design a URL Shortener, Part 3: Scaling, Analytics and Abuse](/system-design/sd-url-shortener-deep-dive): the bounded click buffer, Kafka keyed by code, idempotent per-minute counts, bot flagging, blocked links, the unknown-code limit, hot links.

## Architecture

```
                     one Spring Boot app (both "hosts" of article 286 in one process)
 click ─► GET /{code} ─► UnknownCodeLimitFilter (30 unknown codes/min per client, else 429)
                          └► RedirectController ─► LinkLookup
                                                    1. could it exist? (syntax; 8-char code → ID ≥ high-water mark → 404, no lookup)
                                                    2. in-process cache, 15 s, single-flight (Caffeine)
                                                    3. Redis  "link:<code>", 5-min backstop TTL ──► redis
                                                    4. PostgreSQL links table ──────────────────────► postgres
                               └► ClickBuffer (ArrayBlockingQueue; full → drop + clicks.dropped)
                                     every 200 ms ─► Kafka topic "clicks", key = code ──────────────► kafka
                                                        └► ClickAggregator ─► clicks_by_minute + applied_offsets (one statement)

 owner ─► /v1/links… ─► ApiKeyFilter ─► IdempotencyFilter ─► LinksController ─► LinkService
                                                                validate → safety check → alias rules or
                                                                Base62.encode(codes.permute(ids.next()), 8) → insertIfAbsent
          changes (disable, delete, block) delete the Redis key, and again 5 s later
```

| Class | Idea | Article |
|---|---|---|
| `codes/Base62` | 0-9a-zA-Z, fixed width 8 | 287 |
| `codes/CodePermutation` | 48-bit Feistel (HMAC-SHA256 rounds) + cycle walking into 62^8; same codes as the article's Python | 287 |
| `codes/IdBlocks` | blocks of IDs claimed with `UPDATE … RETURNING`, next block fetched at 80% | 215, 287 |
| `codes/HighWaterMark` | "a code that decodes to an unissued ID is 404 without a lookup" | 287 |
| `links/LinkService` | the create flow, disable/delete/block | 286, 287 |
| `links/AliasRules`, `UrlValidator`, `SafetyCheck` | alias rules, http(s) ≤ 8,000 bytes, blocklist → 422 | 286, 288 |
| `links/LinkRepository` | `INSERT … ON CONFLICT DO NOTHING RETURNING`, keyset list | 286 |
| `api/IdempotencyFilter` | first response stored per (account, key) for 24 h | 42, 286 |
| `redirect/RedirectController` | 301/404/410/warning page and their cache headers | 287, 288 |
| `redirect/LinkLookup`, `LinkCache` | the read path, cache-aside, double delete | 57, 287, 288 |
| `redirect/UnknownCodeLimitFilter` | per-client budget for unknown codes (IPv6 per /64) | 288 |
| `clicks/ClickBuffer`, `ClickEvents` | bounded buffer, drop-and-count, no IP leaves the server | 288 |
| `clicks/ClickAggregator`, `StatsRepository` | per-minute counts + offsets in one statement; watermark as `complete_until` | 254, 288 |

## Run it

Needs only Docker with Compose.

```bash
docker compose up --build -d      # app on http://localhost:8080, plus postgres 18.7, redis 8.12.0, kafka 4.4.0
docker compose ps                 # wait until app is "healthy" (about 20 s after the others)
```

Two demo accounts are configured in `application.yml`: API key `demo-key-42` (owner 42) and `demo-key-77` (owner 77), 600 creates a minute each. The trust-and-safety endpoint uses `demo-admin-key`. Blocked destination hosts for the demo: `malware.example` and `phish.example.org`.

Stop and delete everything with `docker compose down -v`.

## Try this

Codes look random but are deterministic: on a fresh database (after `docker compose down -v`) the first generated code is `slaoqO9M`, which is ID 1 under the demo key. Set `C` to the code you get.

**1. Create a link, then retry the same request.**

```bash
curl -si -X POST localhost:8080/v1/links -H 'Authorization: Bearer demo-key-42' \
  -H 'Idempotency-Key: 4f1c2a9e-8b7d-4c3e-9a51-0d6e2f7b1c88' -H 'Content-Type: application/json' \
  -d '{"long_url":"https://shop.example.com/sale/winter?utm_source=sms&utm_campaign=nov"}'
```

`201` with `Location: /v1/links/<code>` and a JSON body (`code`, `short_url`, `long_url`, `created_at`, `status: "active"`). Run the same command again: the same body and code, plus `Idempotent-Replayed: true`; no second link exists. Change the URL but keep the key: `422`.

**2. Follow it.**

```bash
C=<your code>
curl -si localhost:8080/$C -A 'Mozilla/5.0' -H 'X-Country: DE' | grep -E '^HTTP|^Location|^Cache'
curl -sI localhost:8080/$C | grep -E '^HTTP|^Cache'          # HEAD: same answer, not counted
```

```
HTTP/1.1 301
Location: https://shop.example.com/sale/winter?utm_source=sms&utm_campaign=nov
Cache-Control: max-age=30, private
```

**3. Unknown codes and aliases.**

```bash
curl -si localhost:8080/nope1234 | grep -E '^HTTP|^Cache'      # 404, Cache-Control: no-store
curl -s -X POST localhost:8080/v1/links -H 'Authorization: Bearer demo-key-42' -H 'Content-Type: application/json' \
  -d '{"long_url":"https://cafe.example.org/menu.pdf","alias":"spring-menu"}'          # 201
curl -s -X POST localhost:8080/v1/links -H 'Authorization: Bearer demo-key-77' -H 'Content-Type: application/json' \
  -d '{"long_url":"https://other.example.com/","alias":"Spring-Menu"}'                # 409: a case variant
curl -s -X POST localhost:8080/v1/links -H 'Authorization: Bearer demo-key-77' -H 'Content-Type: application/json' \
  -d '{"long_url":"https://other.example.com/","alias":"sale2027"}'                   # 400: the generated-code shape
curl -s -X POST localhost:8080/v1/links -H 'Authorization: Bearer demo-key-42' -H 'Content-Type: application/json' \
  -d '{"long_url":"https://login.phish.example.org/account"}'                         # 422: on the blocklist
```

`nope1234` is a well-formed 8-character code that decodes to an ID nobody has claimed, so it's answered without touching Redis or PostgreSQL: `curl -s 'localhost:8080/actuator/metrics/links.lookup?tag=source:filter'` counts it.

**4. Count the clicks.** Click a few more times with different `X-Country` values, and once as a preview fetcher (`-A 'Slackbot-LinkExpanding 1.0'`), then:

```bash
curl -s "localhost:8080/v1/links/$C/clicks?interval=minute&by=country" -H 'Authorization: Bearer demo-key-42'
```

One bucket per minute and country, with `clicks` (people) and `bot_fetches` apart, plus `complete_until`, the watermark: 5 minutes before the newest event the slowest partition has seen. Counts appear within a few seconds of the clicks. `interval=day` without `by` gives one total per day.

**5. Disable it: the 60-second takedown budget at work.**

```bash
curl -s -X PATCH localhost:8080/v1/links/$C -H 'Authorization: Bearer demo-key-42' \
  -H 'Content-Type: application/json' -d '{"status":"disabled"}'
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/$C       # still 301 if you clicked it in the last 15 s: the in-process entry
sleep 16; curl -si localhost:8080/$C | grep -E '^HTTP|^Cache'      # 410, Cache-Control: no-store
```

Redis was cleared at once; the in-process cache isn't invalidated, it expires. A browser that got the `301` may reuse it for 30 more seconds, so the worst case is about 45 s plus replication, inside the 60-second promise.

**6. Block a link (trust and safety).**

```bash
curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:8080/internal/v1/links/spring-menu/block -H 'Authorization: Bearer demo-admin-key'
sleep 16; curl -si localhost:8080/spring-menu | head -12
```

`204`, then `200` with `Cache-Control: no-store` and a "This link was blocked" page with no link to the destination. The owner can't re-enable it (`PATCH` → `409`).

**7. Be a scanner.**

```bash
for i in $(seq 1 31); do curl -s -o /dev/null -w '%{http_code} ' localhost:8080/guess-$i; done; echo
```

`404`s until this client has had 30 in the current minute (fewer than 30 here if earlier steps in the same minute already got `404`s), then `429` with `Retry-After`. Until the minute ends, every code from this client gets `429`, live ones too, so hits can't be told from misses.

**8. Pull out Redis, then Kafka.**

```bash
docker compose stop redis
sleep 16; curl -s -o /dev/null -w '%{http_code} %{time_total}s\n' localhost:8080/<a live code>   # 301, a few ms
docker compose start redis
docker compose stop kafka
for i in 1 2 3 4 5; do curl -s -o /dev/null -w '%{http_code} %{time_total}s\n' localhost:8080/<a live code>; done
sleep 10; curl -s localhost:8080/actuator/metrics/clicks.dropped      # the lost clicks are counted
docker compose start kafka
```

Redirects keep answering in milliseconds through both outages: without Redis they come from PostgreSQL, and without Kafka the clicks are dropped and counted (`clicks.dropped`), never waited for. Statistics lose those clicks; redirects lose nothing, the ranking article 286 set.

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

Unit tests (`*Test`) run first, then integration tests (`*IT`) against real PostgreSQL, Redis and Kafka started by Testcontainers through the mounted Docker socket. `host.docker.internal` is how a container reaches the host on Docker Desktop (the command was run there); on Docker Engine for Linux, add `--add-host=host.docker.internal:host-gateway`. The tests move an injected clock instead of sleeping, so cache lifetimes, expiry and rate-limit windows are checked exactly.

| Test | What it proves |
|---|---|
| `Base62Test` | the article's examples (`9,000,000,000` → `009P558k`, `ZZZZZZZZ` = 62^8 − 1, `00000aZ9` = 42,231); plain base 62 of a counter gives neighbouring codes |
| `CodePermutationTest` | the Java permutation gives the article's codes (`NvOChV7p` … `qJHYqJw6` for IDs 5,500,000,000–004); one-to-one and reversible on 200,000 IDs |
| `AliasRulesTest`, `UrlChecksTest` | alias length/characters/shape/reserved words; http(s) only, 8,000 bytes; blocked hosts and their subdomains → 422 |
| `FixedWindowLimiterTest`, `ClickEventsTest` | per-minute limits and `Retry-After`; preview fetchers flagged as bots |
| `ShortenerIT` | create → immediate `301` with `max-age=30, private` (read-your-writes); HEAD; consecutive IDs give unrelated codes; never-issued code → `404 no-store` without a database lookup; delete and expiry → `410`; disable stops redirects only after the 15 s in-process lifetime; blocked → warning page; alias `409` incl. case variant; bad URL `400`, unsafe `422`, no key `401`; idempotent retry → same code, one row, other body `422`; owner-only access; cursor list with no repeats or skips while links are added; batch with per-item results; creation limit `429`; scanner cut off after 30 unknown codes; a 200-request burst on one code loads it once (single-flight) |
| `ClickPipelineIT` | redirects → buffer → Kafka → per-minute counts by country, bots apart, HEAD not counted; a replayed batch (same or wider offsets) is not counted twice |
| `IdBlocksIT` | four allocators on one table hand out 8,000 distinct IDs; a server that didn't claim a block learns of it within a second |
| `DependencyOutageIT` | Redis stopped: redirects still `301` in well under a second, creates and disables still work; Kafka stopped: 300 redirects all `301` without waiting, and all 300 lost clicks are counted in `clicks.dropped` |

## Load test

```bash
docker compose --profile loadtest run --rm k6                      # one viral link, 2,000 requests/s for 30 s
docker compose --profile loadtest run --rm -e SCENARIO=spread k6   # 500 links picked at random
```

[k6](https://grafana.com/docs/k6/) sends a fixed rate of redirects and, at the end, prints which layer answered the app's lookups. One run on a laptop (Docker Desktop, shared with other containers):

```
scenario=hot links=1 lookups answered by: {"filter":0,"local":59674,"redis":1,"db":1,"miss":0}
http_req_duration: avg=1.3ms p(50)=219.66µs p(95)=1.9ms p(99)=10.27ms
http_reqs: 59687  1983.229263/s
```

About 60,000 clicks on one code cost one database read and one Redis read (when the 15-second entry expired): the in-process cache with single-flight absorbs a hot key, as article 288 describes. With `SCENARIO=spread` each of the 500 links is read once from PostgreSQL and once more from Redis after 15 s. The latencies are this laptop's and vary from run to run; the lookup counts are the point. Raise `RATE` (`-e RATE=5000`) to find where your machine saturates.

## What is simplified, and why

- **One process, one database.** Article 286 puts redirects and the management API on two hosts, and article 287 reads from replicas and falls back to the primary for brand-new codes. Here one app serves both and one PostgreSQL plays every database role, so the replica-to-primary fallback isn't modelled (with one database, every read already sees its own writes).
- **High-water mark refresh.** A server re-reads the highest claimed ID at most once a second when it sees a code above it, so a code from a block another server claimed less than a second ago could get a `404` here. Blocks are claimed when the previous one is 80% used, which normally hides this.
- **Accounts and keys in `application.yml`**, not a table of hashed keys; admin actions use one shared key.
- **Blocklist**: an exact set of hosts. Production uses a large filter with exact confirmation plus a commercial feed, and scans new links asynchronously (article 288); neither the scanner nor re-checks are built.
- **Country** comes from an `X-Country` header that an edge proxy would set; production reads a GeoIP database in memory. The visitor hash (daily-keyed HMAC of IP and user agent) is put on each event, but unique visitors aren't aggregated (article 284 shows the HyperLogLog sketch that would be).
- **Rate limits are per server** (in memory). The course's rate-limiter project shows the shared version.
- **Aggregation** adds counts as events arrive rather than holding each minute open until the watermark passes; the watermark is only reported as `complete_until`. An idle partition holds it back, a known property of per-partition watermarks.
- **No sharding, regions or CDN.** Article 288 explains when and how; none of it changes the code paths shown here.
- **Rows are never deleted** and expired links stay `active` with a past `expires_at`; the redirect checks expiry at read time.
