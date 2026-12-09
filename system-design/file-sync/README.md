# File sync

The server core of the file sync design, plus its desktop planner: a Spring Boot service on PostgreSQL that stores files as content-addressed blocks, commits versions against the revision they started from, wakes waiting devices with a long poll, and garbage-collects blocks without racing a commit. It's small on purpose. Every class serves one of the concepts below, and the tests prove them.

Articles:

- 307: [Design Cloud File Storage and Sync, Part 1: Requirements and APIs](/system-design/sd-file-sync-requirements)
- 308: [Design Cloud File Storage and Sync, Part 2: High-Level Design and Sync Conflicts](/system-design/sd-file-sync-design)
- 309: [Design Cloud File Storage and Sync, Part 3: Blocks, Deduplication, Consistency and Notifications](/system-design/sd-file-sync-deep-dive)

## The concepts and where they live

```text
POST /v1/namespaces/{ns}/blocks:check   Blocks.missing      which hashes aren't stored yet (stored ones are touched)
PUT  /v1/namespaces/{ns}/blocks/{hash}  Blocks.put          refused unless SHA-256(bytes) == hash; stored once
POST /v1/namespaces/{ns}/files:commit   CommitService       one transaction:
                                          blocks.touch        every listed block exists?   else 422 {missing}
                                          files ... FOR UPDATE  current rev == parent_rev?  else 409 {current_rev}
                                          files, revisions    new rev; the old one kept 30 days
                                          namespaces.last_seq next seq, taken last; journal entry
                                          after commit        NamespaceHeads.advance -> wake waits
GET  /v1/namespaces/{ns}/changes?cursor= Journal.since      entries after the cursor, in order
GET  /v1/changes:wait?cursors=7001:2     WaitController     long poll: register first, then check
BlockCollector (hourly)                  one DELETE         unused by kept revisions AND untouched for 7 days
sync.SyncPlanner                         plain class        the desktop's three-tree planner (no server calls)
```

| Concept (article) | Code | Proved by |
|---|---|---|
| Content-addressed blocks: verified on upload, stored once, deduplicated per namespace only (307, 309) | `Blocks` | `BlocksIT`: bytes that don't hash to their name are refused; `blocks:check` reports only the missing block; a second upload stores nothing new; another namespace still has to upload it |
| Commit protocol: contents before metadata, parent revisions, conflicted copies, the journal (307) | `CommitService`, `Journal` | `CommitIT`: article 307's round (422 with the missing hash, rev 2 after upload, the phone's 409 and its conflicted copy, a device at cursor 1 gets entries 2 and 3, 29,665,824 logical vs 15,582,912 stored bytes, case-only name clash refused); 10 devices committing on rev 1 at once give exactly one winner |
| Three-tree planner: compare each side with the synced tree, merge field by field, edit beats delete, only content vs content conflicts (308) | `sync.SyncPlanner` | `SyncPlannerTest`: every case of article 308's runnable, the mirror cases, identical edits, and `todo.md` vs `TODO.md` (also NFD vs NFC) |
| Garbage collection that never races a commit: mark and sweep, grace period, touch-in-commit (309) | `BlockCollector`, `Blocks.touch` | `GarbageCollectionIT`: article 309's timeline collects exactly the expired-version block and the abandoned upload; a stale commit then gets 422 and succeeds after re-upload; a collector that runs while a commit holds a block waits for it and keeps the block |
| Long-poll wake-ups: register before checking (309) | `WaitController`, `NamespaceHeads` | `WaitTest`: a commit landing right after the check still wakes the wait (fails if the two steps are swapped); `WaitIT`: woken by a commit, answered at once when behind, empty after the timeout |

## Run it

```bash
docker compose up --build          # app on http://localhost:8080, PostgreSQL 18.7
```

Blocks here are small strings so you can type them; real clients cut files into 4 MiB blocks. Name each by its SHA-256:

```bash
A=$(printf 'garden plan, part 1' | shasum -a 256 | cut -c1-64)
B=$(printf 'garden plan, part 2' | shasum -a 256 | cut -c1-64)
B2=$(printf 'garden plan, part 2, edited' | shasum -a 256 | cut -c1-64)
api=localhost:8080/v1/namespaces/7001
put() { printf "$1" | curl -s -o /dev/null -w '%{http_code}\n' -X PUT -H 'Content-Type: application/octet-stream' --data-binary @- "$api/blocks/$2"; }
```

**1. Send only what's missing, and only bytes that match their name.**

```bash
curl -s -X POST $api/blocks:check -H 'Content-Type: application/json' -d "{\"hashes\":[\"$A\",\"$B\"]}"
put 'garden plan, part 1' $A        # 201
put 'garden plan, part 1' $A        # 200: already stored, nothing new
put 'something else' $B             # 400: those bytes don't hash to $B
put 'garden plan, part 2' $B        # 201
```

The check answers `{"missing":["<A>","<B>"]}` (both hashes); after the uploads it would answer `{"missing":[]}`.

**2. Commit, then lose a conflict.**

```bash
commit() { curl -s -w ' %{http_code}\n' -X POST $api/files:commit -H 'Content-Type: application/json' -d "$1"; }
commit "{\"path\":\"/Projects/garden-plan.xlsx\",\"parent_rev\":0,\"blocks\":[\"$A\",\"$B\"],\"device_id\":\"laptop\"}"
```

Expected: `{"file_id":"f_1","rev":1,"seq":1} 200`. The laptop edits part 2 and commits before uploading the new block, then after:

```bash
commit "{\"file_id\":\"f_1\",\"path\":\"/Projects/garden-plan.xlsx\",\"parent_rev\":1,\"blocks\":[\"$A\",\"$B2\"],\"device_id\":\"laptop\"}"
put 'garden plan, part 2, edited' $B2
commit "{\"file_id\":\"f_1\",\"path\":\"/Projects/garden-plan.xlsx\",\"parent_rev\":1,\"blocks\":[\"$A\",\"$B2\"],\"device_id\":\"laptop\"}"
```

Expected: `{"missing":["<B2>"]} 422`, then `201`, then `{"file_id":"f_1","rev":2,"seq":2} 200`. Now the phone, which edited rev 1 offline:

```bash
commit "{\"file_id\":\"f_1\",\"path\":\"/Projects/garden-plan.xlsx\",\"parent_rev\":1,\"blocks\":[\"$B\"],\"device_id\":\"phone\"}"
commit "{\"path\":\"/Projects/garden-plan (phone's conflicted copy).xlsx\",\"parent_rev\":0,\"blocks\":[\"$B\"],\"device_id\":\"phone\"}"
commit "{\"path\":\"/projects/GARDEN-PLAN.xlsx\",\"parent_rev\":0,\"blocks\":[\"$A\"],\"device_id\":\"linux\"}"
```

Expected: `{"current_rev":2} 409`, then `{"file_id":"f_2","rev":1,"seq":3} 200` (both versions kept), then `409` with `path taken`: a name that differs only in case is refused.

**3. Follow the journal, and wait for the next change.**

```bash
curl -s "$api/changes?cursor=1"
```

Expected: entries `seq` 2 (`f_1` rev 2, blocks A and B2) and 3 (the conflicted copy), `"cursor":3,"has_more":false`. Then hold a wait in one terminal:

```bash
curl -s 'localhost:8080/v1/changes:wait?cursors=7001:3,7002:0&timeout=90'
```

It hangs. In a second terminal (with the variables above), commit anything to 7001, for example `commit "{\"file_id\":\"f_2\",\"path\":\"/Projects/garden-plan (phone's conflicted copy).xlsx\",\"parent_rev\":1,\"blocks\":[\"$A\"],\"device_id\":\"phone\"}"`. The wait returns at once with `{"changed":["7001"]}`. Asked again with `7001:3`, it returns at once, because that cursor is already behind (also after `docker compose restart app`: the heads are reloaded from the database at startup). With `cursors=7002:0&timeout=2` it returns `{"changed":[]}` after about 3 seconds: the timeout, up to a third more of jitter, and Tomcat checks for expired waits once a second.

**4. Garbage collection** runs hourly with a 7-day grace period, so a walkthrough can't show it in minutes; `GarbageCollectionIT` replays article 309's timeline with a test clock.

```bash
docker compose down -v
```

## Run the tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

22 tests: unit tests (`*Test`) need nothing; integration tests (`*IT`) start PostgreSQL 18.7 with Testcontainers. They move a test clock instead of sleeping.

## What production adds (and why it's left out)

- **Object storage and block servers.** Bytes live in a `bytea` column so the whole demo is one database; the design keeps them in object storage under `blocks/{ns}/{hash}` behind separate block servers (308), and deletes objects 7 days after their rows, with tombstones (309).
- **Chunking.** The project takes blocks as given. Real clients cut files with FastCDC at 1 / 4 / 16 MiB (309), which matters for insertions, not for the server.
- **The rest of the sync engine.** `SyncPlanner` is the planning step only; applying a plan safely (staging, atomic rename, file-system events, a local database of the three trees) is in 308.
- **Change data capture for wake-ups.** Here the commit advances the in-memory heads after its transaction commits; a crash in between loses one wake-up, which the timeout covers. The design reads the journal's inserts instead and fans them out to 250 notification servers (309).
- **Everything around the core:** accounts and roles, idempotency keys for creates, moves and deletes with cycle checks, trash and restore, 410 for cursors older than the journal, sharding by namespace, coalesced wake-ups for busy folders.
