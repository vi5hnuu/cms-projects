# Web crawler

A small, polite web crawler built the way the course designs it: one queue per host behind a heap of host clocks, so a host never gets two requests at once or requests closer together than its delay; a delay that adapts to how the site answers; `robots.txt` per RFC 9309, fetched first and cached; URL normalization with 64-bit fingerprints and an exact URL-seen set; exact and near-duplicate detection (SHA-256 and SimHash); per-host URL budgets against crawl traps; refetch intervals that follow how often a page changes; and crawl state in PostgreSQL, so a crashed crawler picks up where it stopped.

It crawls nothing on the internet. A synthetic web of eight fake hosts (robots rules, a sitemap, redirects, duplicates, a slow host, a host whose `robots.txt` answers `503`, an endless calendar) runs in a container next to it, and every host name is a network alias of that container.

It belongs to these articles:

- 289: [Design a Web Crawler, Part 1: Requirements, Estimates, Interfaces and Data](/system-design/sd-web-crawler-requirements): politeness and `robots.txt` as hard rules, the control API (`POST /v1/seeds`, `PUT /v1/hosts/{host}/policy`, `POST /v1/refetch`, `GET /v1/hosts/{host}`), WARC output plus one `pages.fetched` event per fetch, the `hosts` and `urls` tables, 64-bit URL fingerprints, conditional requests.
- 290: [Design a Web Crawler, Part 2: Components and Workflow](/system-design/sd-web-crawler-design): the fetch path, the `robots.txt` status table and matcher, fetch rules (timeouts, 5 MB cap after decompression, redirects by host, status codes), normalization, the URL-seen decision, SHA-256 and SimHash duplicates.
- 291: [Design a Web Crawler, Part 3: URL Frontier, Politeness, Freshness and Traps](/system-design/sd-web-crawler-deep-dive): the frontier (per-host back queues, a heap of host clocks), adaptive politeness, recrawl scheduling and sitemaps, crawl traps and budgets.

## Architecture

```
 operator ─► ControlController  /v1/seeds  /v1/refetch  /v1/hosts/{host}[/policy]  /v1/urls  /v1/events
                 │ seeds go through the same admission as links
                 ▼
 CrawlPipeline.admit: normalize ─► filter (scheme, length, file type, depth, repeated segments)
                      ─► UrlSeen (exact set of 64-bit fingerprints) ─► host URL budget ─► urls table (PostgreSQL)
                                                                                              │
 FrontierLoader: due URLs, best first, into memory ◄──────────────────────────────────────────┘
                 ▼
 Frontier: one HostQueue per host (best URL first) in a DelayQueue ordered by the host's clock
                 │ next(): the host that may be asked soonest; out of the heap while its request is in flight
                 ▼
 CrawlLoop (16 fetch slots) ─► Fetcher: robots.txt first (cached 24 h) ─► allowed? ─► GET with timeouts,
                 │              User-Agent, If-None-Match/If-Modified-Since, gzip, 5 MB cap, same-host redirects
                 ▼                                                    ▲
 Frontier.done: Politeness adapts the host's delay, clock = now + delay (or Retry-After / pause)
 CrawlPipeline.handle: SHA-256 exact copy? ─► WARC revisit record, links skipped
                       else SimHash near copy? ─► stored, marked ─► WARC response record ─► links ─► admit
                       pages_fetched event; the URL's next fetch from what happened (304, changed, gone, moved)

 synthetic web (one container, eight host names) ◄── every request; its /log is what the tests check
```

| Class | Idea | Article |
|---|---|---|
| `url/UrlNormalizer`, `Fingerprint` | RFC 3986 normalizations + policies; first 8 bytes of SHA-256; same output as the article's Python | 289, 290 |
| `url/UrlFilter` | http(s), 2,000 characters, file types, path depth, repeated segments | 290, 291 |
| `url/UrlSeen` | exact in-memory fingerprint set ("seen" = known, not fetched), rebuilt from PostgreSQL at startup | 290 |
| `robots/RobotsRules` | groups, longest match, `Allow` wins ties, `*` and `$`, percent-encoding, `Crawl-delay`, `Sitemap`; 2xx/4xx/5xx meaning | 290 |
| `fetch/Fetcher`, `FetchResults` | robots first, conditional GET, 30 s deadline, 5 MB after gunzip, ≤ 5 same-host redirects | 290 |
| `frontier/Frontier`, `HostQueue` | back queue per host, `DelayQueue` of host clocks, one request in flight per host | 289, 291 |
| `frontier/Politeness` | speed up after healthy runs, double on slow answers/errors, Retry-After exactly, error-streak pause with jitter, ≥ 10 × download time, Crawl-delay and operator cap as ceilings | 291 |
| `content/SimHash`, `Blake2b` | 3-word shingles, 64 votes, 16-bit blocks; same fingerprints as the article's Python | 290 |
| `crawl/CrawlPipeline` | storage, duplicates, link extraction, admission with the per-host budget, scheduling by status | 290, 291 |
| `crawl/Recrawl` | per-URL interval halved on change, doubled when unchanged (1 h to 30 days); sitemap `lastmod` makes a page due | 291 |
| `crawl/ContentIndex` | content index: SHA-256 key, SimHash looked up by its four 16-bit blocks | 290 |
| `store/WarcWriter`, `crawl/PagesFetched` | WARC 1.1 records gzipped one by one, read back by (file, offset, length); the `pages.fetched` log | 289, 290 |
| `crawl/CrawlerLifecycle` | after a crash: hosts (clocks, cached robots.txt) and the seen-set from the database, URLs of the dead frontier back on disk | 289 |

The synthetic web is one Java file, [`synthetic-web/SyntheticWeb.java`](synthetic-web/SyntheticWeb.java), run with the JDK's source launcher:

| Host | What it tests |
|---|---|
| `news.example.com` | `robots.txt` with `Disallow: /private/` and `Crawl-delay: 3`; a sitemap with `lastmod`; one page linked five ways; an `ETag` page (`304`); `301`, `410`, `404`; a `.jpg`, `mailto:` and `javascript:` link |
| `blog.example.org` | article 290's `robots.txt` (our own group, `/tag/bread$`, `*.pdf$`); the sourdough post of article 290's SimHash example |
| `mirror.example.org` | no `robots.txt` (`404`); a byte-for-byte copy of the post, the post with a new timestamp (3 bits away), the post under a link-farm header (6 bits) |
| `docs.example.com` | `301` to the same host, `302` to another host, an endless redirect chain, a relative-link loop, a 20 MB gzip bomb (20 KB on the wire) |
| `shop.example.net` | `robots.txt` answers `503` |
| `calendar.example.org` | every month links to the next one, forever |
| `slow.example.net` | 1.2 s per answer; `/busy` answers `503` with `Retry-After: 120` |

## Run it

Needs only Docker with Compose.

```bash
docker compose up --build -d      # crawler on http://localhost:8080, the sites' request log on http://localhost:8081/log
docker compose ps                 # wait until app is "healthy"
```

Stop and delete everything with `docker compose down -v`.

## Try this

Each step's output comes from a run on a fresh stack. Times are this laptop's; the order and the gaps are the point.

**1. Seed one URL.** Everything else is discovered.

```bash
curl -s -X POST localhost:8080/v1/seeds -H 'Content-Type: application/json' -d '{"urls":["http://news.example.com/"]}'
# [{"url":"http://news.example.com/","result":"admitted"}]
```

**2. Watch from the websites' side.** Column 2 is the host, 3 the request, 4 the status:

```bash
curl -s localhost:8081/log | cut -f2-4 | head -8
```

```
news.example.com      /robots.txt   200
news.example.com      /             200
blog.example.org      /robots.txt   200
calendar.example.org  /robots.txt   404
docs.example.com      /robots.txt   404
slow.example.net      /robots.txt   404
shop.example.net      /robots.txt   503
blog.example.org      /             200
```

Every host's first request is `robots.txt`. `shop.example.net` answered `503`, so the crawler assumes it may fetch nothing there: wait a minute and that line is still the shop's only request (it retries the file every hour).

**3. Nothing disallowed was requested, and politeness held.**

```bash
curl -s localhost:8081/log | cut -f3 | grep -cE '^/private/|^/search|page=2|menu\.pdf|^/deals'   # 0
curl -s localhost:8081/log | awk -F'\t' '$2=="news.example.com"{printf "%5.1f s  %s %s\n", $5/1e6, $3, $4}'
```

```
 10.6 s  /robots.txt 200
 13.6 s  / 200
 16.6 s  /sitemap.xml 200
 19.6 s  /world/storm-update 200
 22.6 s  /archive/2019/05 200
 25.6 s  /old-world 301
 25.6 s  /world/moved-here 200
 28.6 s  /gone 410
 31.6 s  /missing 404
 34.7 s  /world/markets 200
```

Three seconds apart, the news site's `Crawl-delay` (the default would be 2 s); the `301` to the same host is followed at once. `/world/markets` is linked from nowhere: the sitemap listed it. The home page links `/world/storm-update` five ways (`?utm_source=feed#comments`, `/world/../world/%73torm-update`, `HTTP://News.Example.com:80/...`, `?sessionid=`); `curl -s localhost:8081/log | cut -f3 | grep -c '^/world/storm-update$'` prints `1`.

**4. The slow host.**

```bash
curl -s localhost:8081/log | awk -F'\t' '$2=="slow.example.net"{printf "%5.1f s  %s %s\n", $5/1e6, $3, $4}'
curl -s localhost:8080/v1/hosts/slow.example.net
```

```
 14.6 s  /robots.txt 404
 16.6 s  / 200
 29.9 s  /p1 200
 43.3 s  /p2 200
 56.7 s  /busy 503
176.7 s  /busy 503
```

Each answer takes 1.2 s, so the crawler waits 10 × that (12 s) before the next request. `/busy` said `503` with `Retry-After: 120`: the host's `delay_ms` doubles to about 24,000 and its next request comes exactly 120 s later (the last line appears two minutes after the others; after a third `503` the URL is parked as `error`).

**5. Duplicates.**

```bash
curl -s 'localhost:8080/v1/events?after=0&limit=1000' | grep -o '{"id":[0-9]*,"url":"http://mirror[^}]*}' \
  | grep -o '"url":"[^"]*"\|"duplicate_of":"[^"]*"\|"near_duplicate_of":"[^"]*"\|"near_distance":[0-9]*'
```

```
"url":"http://mirror.example.org/"
"url":"http://mirror.example.org/copy/sourdough"
"duplicate_of":"http://blog.example.org/posts/sourdough"
"url":"http://mirror.example.org/copy/sourdough-new-time"
"near_duplicate_of":"http://blog.example.org/posts/sourdough"
"near_distance":3
"url":"http://mirror.example.org/copy/sourdough-farm"
```

The exact copy got a WARC `revisit` record instead of the page, and its links weren't followed (the blog's `/about` was fetched, `mirror.example.org/about` never). The copy with a new timestamp is 3 bits away, a near-duplicate; the link-farm copy is 6 bits away, outside the threshold, exactly as in article 290's table. Read the stored records with `docker compose exec app sh -c 'zcat /data/warc/crawl-00000.warc.gz | head -20'`.

**6. Traps.** `curl -s localhost:8081/log | grep -c calendar.example.org` prints `17`: `robots.txt` and 16 months. The calendar was reached at depth 1, and links are followed to depth 16; the host's URL budget (200 here, 25 in the tests) is the other limit. The docs host's `/hop/1` redirects forever: the log shows `/hop/1` to `/hop/6`, then nothing. Its relative-link loop stops at `/loop/a/b/a/b/` (a third `a` would repeat a segment three times).

**7. Refetching.** Ask for an urgent refetch of the storm page, then change the page and ask again:

```bash
curl -s -X POST localhost:8080/v1/refetch -H 'Content-Type: application/json' -d '{"urls":["http://news.example.com/world/storm-update"]}'
curl -s -X POST 'localhost:8081/bump?host=news.example.com&path=/world/storm-update'
curl -s -X POST localhost:8080/v1/refetch -H 'Content-Type: application/json' -d '{"urls":["http://news.example.com/world/storm-update"]}'
curl -s localhost:8081/log | awk -F'\t' '$3=="/world/storm-update" {print $3, $4, $8}'
curl -s 'localhost:8080/v1/urls?url=http://news.example.com/world/storm-update'
```

```
/world/storm-update 200 -
/world/storm-update 304 "storm-v1"
/world/storm-update 200 "storm-v1"
```

The refetch sent `If-None-Match` and got `304` (the revisit interval doubled from 1 day to 2); after the change the same header got `200`, the record shows `"changes":1` and the interval halved back to 1 day. Both refetches waited for the news host's 3-second clock: a hint changes priority, never politeness.

**8. Steer a host.**

```bash
curl -s -X PUT localhost:8080/v1/hosts/blog.example.org/policy -H 'Content-Type: application/json' -d '{"max_rate_per_s":0.2}'   # delay_ms 5000
curl -s -X PUT localhost:8080/v1/hosts/calendar.example.org/policy -H 'Content-Type: application/json' -d '{"blocked":true}'
curl -s -X POST localhost:8080/v1/seeds -H 'Content-Type: application/json' \
  -d '{"urls":["http://calendar.example.org/events?month=2030-01","http://news.example.com/world/storm-update#top","http://docs.example.com/a.zip"]}'
# blocked_host, known, filtered
```

**9. Kill the crawler in the middle of a crawl.**

```bash
docker compose down -v && docker compose up -d                # a fresh stack
curl -s -X POST localhost:8080/v1/seeds -H 'Content-Type: application/json' -d '{"urls":["http://news.example.com/","http://blog.example.org/"]}'
until [ $(curl -s localhost:8081/log | wc -l) -ge 20 ]; do sleep 1; done
docker compose kill app && docker compose up -d app
docker compose logs app | grep recovered
# ... recovered 7 hosts, 37 known URLs, 19 URLs back from the previous frontier   (counts depend on timing)
```

Once the crawl has settled (a few minutes), `curl -s localhost:8081/log | awk -F'\t' '$2 ~ /news|blog/ {print $2 $3}' | sort | uniq -d` prints nothing: no page and no `robots.txt` of the two seeded sites was requested twice (within the hour, before their sitemaps fall due again; the slow host's `/busy` is retried on purpose). Finished URLs were already scheduled in PostgreSQL, the URLs that only existed in the dead process's memory went back to disk, and the host clocks and cached `robots.txt` came back with the hosts table.

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

Unit tests (`*Test`) run first, then integration tests (`*IT`) against real PostgreSQL and the synthetic web, both started by Testcontainers through the mounted Docker socket (`host.docker.internal` is how a container reaches the host on Docker Desktop; on Docker Engine for Linux add `--add-host=host.docker.internal:host-gateway`). In the tests the crawler sends every request to the synthetic web as an HTTP proxy, since the fake host names only resolve inside Compose.

Most integration tests run the crawl in virtual time: `CrawlDriver` fetches everything that may be fetched now, then moves the injected clock to the next host clock or due time. The requests are real; only the waiting is skipped, so a day of recrawling takes a second and every gap is exact. `PolitenessRealTimeIT` checks the same promise in real time and from the websites' side.

| Test | What it proves |
|---|---|
| `UrlNormalizerTest` | article 290's seven spellings give its fingerprints (`f85744b1fe3ecd74` …, trailing slash `4ae062000576c504`); relative links; the filter's limits; the exact seen-set |
| `RobotsRulesTest` | the article's ten rows and both try-its; 4xx = allow all, 5xx/429 = disallow all; `%62` = `b`; `Crawl-delay`, `Sitemap`; a hostile pattern stays fast |
| `SimHashTest` | BLAKE2b against RFC 7693's test vector; article 290's SimHash table bit for bit (3, 6, 8, 30 bits; 2 shared blocks); navigation outside `<main>` doesn't count |
| `PolitenessTest` | speed-up to the 0.5 s floor; ≥ 10 × download time; much slower than usual doubles; an always-slow host settles instead of doubling forever; `Retry-After` exact; error-streak pause with jitter; cap at 10 min; `Crawl-delay` and the operator's rate as ceilings |
| `FrontierTest` | article 291's program on the real frontier: 100 URLs, 4 slots → all done 100.0 s, small sites done 8.0 s, at most 4 big-site requests in 10 s; best URL first; a host's clock survives an empty queue; one request in flight per host; `Retry-After` pushes the clock |
| `RecrawlTest`, `WarcWriterTest` | interval halves/doubles within bounds; one record read back by (file, offset, length), revisit records are small |
| `RobotsIT` | blog `/search`, `/tag/bread?page=2`, `/files/menu.pdf` and news `/private/` never requested, `/drafts/new-post` (our own group) is; `robots.txt` first on every host; a `503` `robots.txt` → only `robots.txt` requests, hourly; refetched after 24 h before the next page |
| `DuplicatesIT` | five spellings → one request, one row; exact copy → revisit record, its links not followed, stored once; new timestamp → near-duplicate at 3 bits; link-farm copy (6 bits) is not |
| `TrapsIT` | endless calendar → exactly 25 URLs (the budget), then the crawl comes to rest; link loop cut at three repeats; redirect chain followed five times |
| `FetchRulesIT` | same-host `301` followed inline and recorded as moved; cross-host `302` target fetched only after its own `robots.txt`; gzip bomb cut at 5 MB; `410` rechecked more rarely than `404` |
| `PolitenessIT` | `Crawl-delay: 3` → no two news requests closer than 3 s; a fast host adapts below 2 s but not below 0.5 s; 1.2 s answers → ≥ 12 s gaps; three `503` + `Retry-After: 120` → ≥ 120 s silences, then the URL is parked |
| `RecrawlIT` | refetch after a day sends `If-None-Match` and gets `304`, interval 1 → 2 days; a change announced by the sitemap's `lastmod` is fetched within the hour, `changed: true`, interval back to 1 day; the refetch API jumps the schedule but waits for the host's clock |
| `ControlApiIT` | seeds go through normalization, seen-set and filter; host state; a blocked host gets no further request; a 0.2/s cap → ≥ 5 s gaps; events carry the WARC pointer |
| `CrashResumeIT` | a crawler process stops mid-crawl with URLs in its frontier; a new process on the same database finishes the crawl with every page and `robots.txt` requested exactly once, and the news host's 3 s gap holds across the restart |
| `PolitenessRealTimeIT` | real clock, 8 fetch slots, four hosts: the synthetic web never sees two requests at once on one host, always ≥ the delay between the end of one request and the start of the next, while hosts are fetched in parallel |

## What is simplified, and why

- **One node.** Article 290 hashes hosts into 1,024 buckets over about 40 machines and forwards cross-host links through a partitioned log. Here one process owns every host, so there is no bucket map or forwarding, and "lease" means "held in this process's frontier" (reset at startup) rather than a time-limited lease another node could take over.
- **One frontier priority per URL** instead of Mercator's front queues with a biased selector: the loader takes due URLs best first, and each host queue serves its best URL first (seeds 1.0, sitemap entries 0.9, links 0.9 × their page's priority, refetch hints 2.0 until fetched). There is no PageRank-like importance and no split of the budget between daily tier, refetches and discovery.
- **Recrawl intervals** halve on a change and double otherwise. Article 291 estimates each page's change rate from its content-hash history and spends a budget where it buys the most freshness weighted by importance; the halving/doubling rule is the smallest version of "follow the page's own rate".
- **The frontier's disk is PostgreSQL**, not per-queue files touched only at their ends, and the URL-seen set is a plain in-memory set of fingerprints. Both are fine at this size; article 291 explains why the real thing uses large sequential files.
- **Politeness per hostname only.** The per-IP and per-registered-domain caps of article 291 aren't built (every fake host is one container anyway).
- **Plain HTTP, no TLS**, and no DNS cache of our own (the JVM caches lookups for 30 s; Docker's DNS answers for the aliases). No JavaScript rendering, no feeds or IndexNow, no soft-404 probe, no learned parameter rules.
- **Content hashing** uses the raw body for exact duplicates and the text of `<main>` (or `<body>`) for SimHash; production extracts the main text with a boilerplate-removal step and may hash that for exact matches too.
- **`pages.fetched` is a table** read by offset (`GET /v1/events?after=`), not a log topic, and the WARC files stay on a volume instead of object storage (100 MB files instead of ~1 GB).
- **Seeding real URLs would crawl the real internet**: only the fake hosts resolve to the synthetic web. Seed only the hosts in the table above.
