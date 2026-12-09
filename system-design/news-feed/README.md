# News feed

The core of the news feed design: a Spring Boot service on PostgreSQL and Redis that pushes friends' posts into feeds, pulls big pages at read time, re-checks visibility every time a feed entry is served, and pages a ranked feed through a session snapshot. It's small on purpose. Every class serves one of the concepts below, and the tests prove them.

Articles:

- 295: [Design a News Feed, Part 1: Requirements and APIs](/system-design/sd-news-feed-requirements) (the API, the data model and the visibility rule)
- 296: [Design a News Feed, Part 2: Feed Publishing and Feed Building](/system-design/sd-news-feed-design)
- 297: [Design a News Feed, Part 3: Fan-Out Service, Cache Layers and Scaling](/system-design/sd-news-feed-deep-dive)

## The concepts and where they live

```text
POST /v1/posts ──► PostService.publish     one transaction: posts row + post_events (outbox) row
                   FeedStore.addRecent     then recent:{author} in the same request (read-your-own-posts)
OutboxRelay (200 ms) ─► LaneRouter.route   CREATED <= 60 s old -> fanout-fresh, older -> fanout-late,
                                           DELETED / AUDIENCE_CHANGED -> fanout-changes, TEXT_EDITED -> nothing
FanoutWorker (lanes in priority order)
  fresh, late ─► onPost                    person or small page: receivers in batches of 1,000 -> ZADD + trim 500
                                           big page: nothing, readers pull recent:{page}
  changes ────► onChange / Backfill        re-push with the new version, remove, push a widened audience;
                                           new friend or follow: copy the other side's recent posts
GET /v1/feed ──► FeedService               candidates: feed:{viewer} + recent lists of pulled pages + own recent list
                   visible                 deleted, blocks, mutes, still connected, audience version; full rule on mismatch
                   Ranker + SessionStore   ranked: rank once, snapshot 200 entries for 30 min, cursor = session + position
                   latest                  cursor = last post ID (keyset)
```

| Concept (article) | Code | Proved by |
|---|---|---|
| Push for people and small pages, pull for big pages; the switch has hysteresis, and a page going back to push is still pulled for 3 days (296) | `FanoutWorker.onPost`, `FanoutPolicy`, `GraphChanges.countFollower`, `Graph.pulledPagesFollowedBy` | `FanoutPolicyTest` (100,000 / 80,000); `FanoutIT`: a pulled page's post is in no feed yet every follower sees it; a page that drops back to push keeps its pulled-period posts visible for exactly 3 days |
| Fan-out applies the audience and blocks, writes are idempotent, feeds keep the newest 500 (296, 297) | `Graph.receivers`, `FeedStore.addAll` | `FanoutIT`: Tomás gets 3 posts, Jun 2, Ren (blocked) and Ola none; a task replayed 3 times leaves one entry; 510 inserts leave the newest 500 |
| A feed entry is a pointer: visibility is re-checked on every build and on every page served from a snapshot (295, 296) | `FeedService.visible`, `AudienceRule` | `AudienceRuleTest`: article 295's matrix; `VisibilityIT`: narrowing hides the post from Jun while the stale entry is still in Redis; a deleted post is skipped on page 2 of an older snapshot; a block hides even public posts and old snapshots; unfriend and mute; a pulled `only_me` post never shows |
| Changes are cleaned up afterwards, widening pushes to the difference (296) | `FanoutWorker.onChange` | `VisibilityIT`: cleanup removes Jun's entry and moves Tomás's to version 2; widening a list post reaches Jun but not Ren |
| A list membership change is an audience change: it bumps the version of every post shared with the list (296) | `GraphChanges.listChanged` | `VisibilityIT`: Tomás, taken off the close-friends list, loses its posts on the next read while the stale entry is still in Redis; cleanup then removes it; a member added to the list gets them pushed |
| Lanes: after an outage the backlog never delays fresh posts, cleanup gets leftover capacity (297) | `LaneRouter`, `Lanes.claimNext` | `LaneRouterTest`; `LanesIT`: a post queued after a 10-minute outage is fanned out before the backlog; a delete waits behind a new post |
| Ranked pages come from a session snapshot, Latest pages by post ID, so new posts never cause repeats or skips (295) | `FeedService`, `SessionStore`, `Cursor`, `Ranker` | `PagingIT`: a post arriving between pages appears in neither page 2 nor as a repeat, only in the next session; Latest keyset; an expired session starts a new one; `CursorTest`, `RankerTest` |
| Backfill when a connection starts, both ways; following a pulled page needs none (296) | `Backfill` | `BackfillIT` |

## Run it

```bash
docker compose up --build          # app on http://localhost:8080, PostgreSQL 18.7, Redis 8.12.0
```

The database starts with article 295's people: Mira `u-1001` (close-friends list 1 = Tomás), Tomás `u-1002`, Jun `u-1003`, Ola `u-1004` (not a friend) and Ren `u-1005` (a friend whom Mira blocked). Tomás and Jun follow Riverside Bakery `p-2001` (2 followers, pushed). City Weather `p-3001` has 150,000 followers (Tomás and 149,999 generated users), so it's pulled. `X-User` stands in for the logged-in caller.

**1. Mira posts article 295's five posts and deletes the last one.** The sequence starts at 9001, so the IDs match the article.

```bash
post() { curl -s -X POST localhost:8080/v1/posts -H 'Content-Type: application/json' -H "X-User: $1" -d "$2"; echo; }
post u-1001 '{"text":"Garden open day on Saturday","audience":{"type":"public"}}'
post u-1001 '{"text":"Moving house next month","audience":{"type":"friends"}}'
post u-1001 '{"text":"Job interview tomorrow","audience":{"type":"list","list_id":1}}'
post u-1001 '{"text":"Draft: packing list","audience":{"type":"only_me"}}'
post u-1001 '{"text":"Photo I regret posting","audience":{"type":"friends"}}'
curl -s -o /dev/null -w '%{http_code}\n' -X DELETE localhost:8080/v1/posts/9005 -H 'X-User: u-1001'
```

Each answer is `{"post_id":"900N","version":1}`, then `204`. Within a second the feed store holds pointers, never posts:

```bash
for u in 1002 1003 1004 1005; do echo "u-$u: $(docker compose exec -T redis redis-cli ZREVRANGE feed:u-$u 0 -1 | tr '\n' ' ')"; done
```

```text
u-1002: 9003|u-1001|FRIEND|1 9002|u-1001|FRIEND|1 9001|u-1001|FRIEND|1
u-1003: 9002|u-1001|FRIEND|1 9001|u-1001|FRIEND|1
u-1004:
u-1005:
```

Each member is post ID, author, how it got there and the audience version fan-out decided for. Ren's feed is empty because of the block, Ola's because Ola isn't connected to Mira, and 9005 is gone. Now read the feeds:

```bash
ids() { grep -o '"id":"[0-9]*"' | tr -d '"id:' | tr '\n' ' '; echo; }
for u in 1001 1002 1003 1004 1005; do echo -n "u-$u: "; curl -s "localhost:8080/v1/feed?mode=latest" -H "X-User: u-$u" | ids; done
```

Mira `9004 9003 9002 9001` (from their own recent list, including the `only_me` draft), Tomás `9003 9002 9001`, Jun `9002 9001`, Ola and Ren nothing. That's article 295's matrix, except that Ola's feed doesn't show the public 9001: Ola may see it, but a feed only gathers posts from people and pages the viewer is connected to.

**2. Narrow 9002 to the close-friends list.**

```bash
curl -s -X PATCH localhost:8080/v1/posts/9002 -H 'Content-Type: application/json' -H 'X-User: u-1001' \
  -d '{"audience":{"type":"list","list_id":1}}'
curl -s "localhost:8080/v1/feed?mode=latest" -H "X-User: u-1003" | ids
```

Version 2; Jun now sees only `9001`. The read-time check dropped 9002 because the entry's version (1) no longer matched and the full rule said no. A moment later the changes lane has removed it from `feed:u-1003` and rewritten Tomás's entry as `9002|u-1001|FRIEND|2`.

**3. A big page is pulled.**

```bash
post p-3001 '{"text":"Storm warning tonight","audience":{"type":"public"}}'
docker compose exec -T redis redis-cli ZCARD feed:u-f000001
curl -s "localhost:8080/v1/feed?mode=latest&limit=1" -H "X-User: u-f000001"
```

The post is `9006`. `ZCARD` is `0`, no follower's feed was written, yet the follower's feed shows `9006` with `"reason":"page"`. A Riverside Bakery post (`post p-2001 ...`) does land in `feed:u-1002` and `feed:u-1003`.

**4. Ranked paging over a snapshot.**

```bash
curl -s "localhost:8080/v1/feed?mode=ranked&limit=2" -H "X-User: u-1002"
post u-1001 '{"text":"Arrives between the pages","audience":{"type":"friends"}}'
curl -s "localhost:8080/v1/feed?mode=ranked&limit=2&cursor=<next_cursor from the first answer>" -H "X-User: u-1002"
```

The first answer has a `feed_session` and a `next_cursor`. The second page continues the same order and doesn't contain the new post, so nothing repeats or goes missing; the new post appears on the first page of the next session (no cursor). With `mode=latest` the cursor is the last post ID instead, and new posts at the top don't shift older pages either.

**5. New friends and blocks.**

```bash
curl -s -o /dev/null -w '%{http_code}\n' -X PUT localhost:8080/v1/me/friends/u-1001 -H 'X-User: u-1004'
docker compose exec -T redis redis-cli ZREVRANGE feed:u-1004 0 -1
curl -s -o /dev/null -w '%{http_code}\n' -X PUT localhost:8080/v1/me/blocks/u-1001 -H 'X-User: u-1003'
curl -s "localhost:8080/v1/feed?mode=latest" -H "X-User: u-1003" | ids
```

Ola's feed is backfilled with Mira's recent posts that Ola may now see (the friends and public posts, not the list post or the draft). After Jun blocks Mira, Jun's feed holds none of Mira's posts, effective on the next read.

List membership counts as part of a post's audience: `curl -X DELETE localhost:8080/v1/me/lists/1/members/u-1002 -H 'X-User: u-1001'` takes Tomás off the close-friends list, bumps the version of every post shared with it, and 9003 and 9002 (narrowed to the list in step 2) leave Tomás's feed on the next read: `9008 9007 9006 9001` with every step above run.

Stop with `docker compose down -v`.

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

18 unit tests (`*Test`) and 25 integration tests (`*IT`) against real PostgreSQL and Redis started by Testcontainers. The integration tests switch off the 200 ms pollers and run the relay and the worker by hand, with a clock they move, so lane order and the 3-day pull window are tested without sleeping.

## What production adds

Each of these is a design choice in the articles that the project leaves out to stay small:

- **Kafka instead of tables.** The outbox relay stands in for `post-events`, and one `fanout_queue` table with a priority order stands in for the three lane topics, the retry topic with backoff and the dead-letter topic (297). A task that keeps failing here is retried every 200 ms and holds up its lane.
- **Caches.** Visibility reads go to PostgreSQL, which is always current; production reads a post cache and a per-viewer graph cache that are updated in the write path and must reflect a change within 10 seconds in every region (296, 297). Pulled pages' lists are read from Redis on each build instead of an in-process copy refreshed every second or two.
- **Ranking.** `Ranker` is a fixed formula (how the post arrived and its age) plus the diversity rule. The staged pipeline with a cheap score, a full model on the best 200 and a deadline that falls back to Latest order is article 296's runnable.
- **What the read path also filters.** The seen filter (a Bloom filter per day), hidden posts, the "new posts" check, impressions and counts.
- **Fan-out details.** Expanders and writers as separate stages, the activity filter for users inactive 30 days, the one-minute delay before delete cleanup, cleanup after unfriend, unfollow and block (here the read-time check hides those posts and the entries age out of the 500), feed-store format and sharding, regions (297).
- **The rest of the API.** Idempotency keys on `POST /v1/posts`, media, authentication (275) and rate limits (270); the graph writes under `/v1/me/...` belong to the social graph service (368).
- **Time-ordered IDs.** A PostgreSQL sequence orders posts like the 64-bit time-ordered IDs of article 216 on one database; many post shards need the real thing.
