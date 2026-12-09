# Ad click aggregation

The counting core of the ad click design: clicks go into Kafka, a Kafka Streams job counts them per ad and minute by event time, and the counts land in PostgreSQL exactly once. A daily close then recounts the day from a raw archive and makes it final. The project is small on purpose. Each class serves one of the four concepts below, and the tests prove them.

Articles:

- 328: [Design Ad Click Aggregation, Part 1: Requirements, APIs and Data Model](/system-design/sd-ad-click-requirements)
- 329: [Design Ad Click Aggregation, Part 2: The Aggregation Pipeline](/system-design/sd-ad-click-design)
- 330: [Design Ad Click Aggregation, Part 3: Time, Windows, Delivery Guarantees, Scaling and Reconciliation](/system-design/sd-ad-click-deep-dive)

## The concepts and where they live

```text
POST /clicks ──► clicks.raw (key: impression ID) ──┬──► Archiver ──────────────► clicks_raw (every copy, with partition + offset)
                                                   │
                                                   └──► ClickTopology (Kafka Streams, exactly_once_v2)
                                                          Classifier      store "billed-impressions": drop resent copies,
                                                                          one billable click per impression
                                                          1-min windows   per (ad, country, device), event time, 2-min grace
                                                        ──► click_minute.updates ──► ClickMinuteSink (read_committed,
                                                                                     version = offset) ──► click_minute
POST /days/{day}/close        DailyClose.close    cutoff offsets, wait for the archive, Recount, compare, replace the day
POST /days/{day}/adjustments  DailyClose.adjust   the closed day's clicks past the cutoff ──► adjustments (late:<click_id>)
```

| Concept (article) | Code | Proved by |
|---|---|---|
| Event-time windows: a late click within the grace corrects its minute, a later one is dropped and counted (330, deep dive 6) | `ClickTopology`, `ClickTimestamps` | `ClickTopologyTest`: the 18:12 row goes from 1 to 2 when a click 50 s late arrives; after stream time passes 18:16 a click for 18:12 changes nothing and `dropped-records-total` is 1 |
| Two dedups: a resent copy (same click ID) vanishes, a second click on an impression is invalid `duplicate`; the billable click is the earliest (event time, click ID), never the first to arrive (330, deep dive 7) | `Classifier.decide`, `Seen` | `ClassifierTest` (every `Decision`, ties broken by click ID, a swap moves the old click to invalid); `ClickTopologyTest`: copy + double tap + bad token give 1 click, 2 invalid; an earlier click arriving later is billed in its own minute |
| Exactly-once output: aggregator transactions plus a sink whose `version` is the update's offset (330, deep dive 8) | `application.yml` (`exactly_once_v2`, `read_committed`), `ClickMinuteSink` | `ExactlyOnceIT`: the aggregator crashes halfway through a transaction; a reader that ignores transactions sees more than 200 updates, a `read_committed` reader sees exactly 200 and every minute ends at 20. `ClickMinuteSinkIT`: the same or an older offset changes nothing, a closed day is never written |
| Reconciliation: the final day is a recount of the archive below cutoff offsets with the stream's own code; later clicks become adjustments, once (330, deep dive 9) | `DailyClose`, `Recount` | `ClassifierTest`: article 330's archive recounts to the same rows in 20 shuffled orders. `PipelineIT`: article 330's day end to end: the stream has 8 clicks, the close finds 9 (the dropped 3.5-hour-late click), closing again changes nothing, a click after the cutoff becomes one `late:c08` adjustment however often the job runs |

## Run it

```bash
docker compose up --build          # app on http://localhost:8080, Kafka 4.4.0, PostgreSQL 18.7
```

**1. Article 330's clicks for 26 November.** Each call returns `202` once Kafka has the click (`acks=all`):

```bash
click() { curl -s -X POST localhost:8080/clicks -H 'Content-Type: application/json' \
  -d "{\"clickId\":\"$1\",\"impressionId\":\"$2\",$3,\"eventTime\":\"2026-11-26T$4Z\"}"; echo; }
NP='"adId":5520931,"country":"NP","device":"phone","priceMicros":180000'
DE='"adId":6100417,"country":"DE","device":"desktop","priceMicros":240000'
click c01 i1 "$NP" 18:12:05
click c02 i2 "$NP" 18:12:40
click c03 i3 "$NP" 18:12:58
click c03 i3 "$NP" 18:12:58      # a resent copy: same click ID
click c04 i3 "$NP" 18:12:59      # a double tap: second click on impression i3
click c06 i5 "$DE" 18:12:30
click c05 i4 "$NP" 18:13:10      # stream time is now 18:13:10
click c09 i8 "$NP" 18:12:20      # 50 s late, inside the 2-minute grace
click c10 i9 "$DE" 18:20:00      # stream time 18:20: the minutes up to 18:17 are closed
click c07 i6 "$DE" 18:13:20      # too late for the stream; the archive still has it
click c11 i10 "$DE" 18:20:30
```

The stream's rows (`version` numbers vary from run to run; Kafka Streams caches updates for up to 100 ms before it writes them):

```bash
docker compose exec postgres psql -U adclicks -d adclicks -c \
  "SELECT ad_id, to_char(minute, 'HH24:MI') AS minute, clicks, invalid_clicks, spend_micros, version FROM click_minute ORDER BY 1, 2"
```

```text
  ad_id  | minute | clicks | invalid_clicks | spend_micros | version
---------+--------+--------+----------------+--------------+---------
 5520931 | 18:12  |      4 |              1 |       720000 |       4
 5520931 | 18:13  |      1 |              0 |       180000 |       3
 6100417 | 18:12  |      1 |              0 |       240000 |       2
 6100417 | 18:20  |      2 |              0 |       480000 |       7
```

The copy of c03 left no trace, c04 is the invalid click, c09 was added to 18:12, and there's no row for 6100417 at 18:13.

**2. Close the day.**

```bash
curl -s -X POST localhost:8080/days/2026-11-26/close
```

```json
{"day":"2026-11-26","streamClicks":8,"finalClicks":9,"streamInvalid":1,"finalInvalid":1,"differingRows":1,"cutoff":{"0":11},"closedAt":"..."}
```

The recount found c07 in the archive. Run the query from step 1 again: the day's rows now come from the recount (`version` 0), including `6100417 | 18:13 | 1`. Closing again returns the same result.

**3. A click after the close.** c08 belongs to the closed day but reaches Kafka after the cutoff:

```bash
click c08 i7 "$DE" 18:13:45
curl -s -X POST localhost:8080/days/2026-11-26/adjustments     # {"inserted":1}
curl -s -X POST localhost:8080/days/2026-11-26/adjustments     # {"inserted":0}
docker compose exec postgres psql -U adclicks -d adclicks -c "SELECT * FROM adjustments"
```

One row, `late:c08`, 1 click, 240000 micros. The day's `click_minute` rows don't change.

```bash
docker compose down -v
```

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

`ClassifierTest` and `ClickTopologyTest` need no Docker (the topology runs in Kafka's `TopologyTestDriver`). The `*IT` tests start Kafka and PostgreSQL with Testcontainers; `ExactlyOnceIT` uses a broker of its own.

## Simplified compared with production

- **Kafka Streams instead of Flink, PostgreSQL instead of ClickHouse and Iceberg.** The concepts don't depend on the engines. PostgreSQL's conditional upsert (`WHERE click_minute.version < EXCLUDED.version`) does what ReplacingMergeTree(version) does, and the close replaces the day's rows in one transaction where ClickHouse would use `REPLACE PARTITION` (330). The archive is a table that the archiver fills straight from Kafka, standing in for Iceberg on object storage (329).
- **One partition per topic and a 2-minute grace**, so stream time is one clock and tests finish quickly. Production has 96 partitions of `clicks.raw` and 3 hours of allowed lateness (329, 330).
- **No pre-aggregation, top-N, 15-minute rows, pacing, verdicts or click tokens.** `POST /clicks` stands in for the click server's write: no signed token, no redirect, no spool.
- **The classifier's state never expires.** Production drops an impression 27 hours after it was served, on an event-time timer (330).
- **The close always publishes.** It records the difference (`differing_rows`) but doesn't hold the day when the difference is unexplained, and the recount doesn't load the previous day's billed impressions.
- **The demo's clicks are dated 26 November 2026.** Kafka deletes records by timestamp, so the topics use the broker's clock (`LogAppendTime`, as article 330 recommends for `clicks.raw`) while the event time travels in the click, and window-store changelogs are kept for 400 days. Before this was set, `ExactlyOnceIT` once under-counted a minute after the crash: restoring a window store relies on changelog records that the broker may already have deleted by their old timestamps.
