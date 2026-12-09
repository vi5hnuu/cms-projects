# Collab editor

The session server of a shared-document editor: one Spring Boot app that owns each open document on a single thread, merges edits with a small sequence CRDT, and stores every update in an op log in PostgreSQL before acknowledging or relaying it. It is the companion project of [article 352, Design a Collaborative Document Editor, Part 1: Requirements and Architecture](/system-design/sd-collab-editor-requirements), and [article 353, Design a Collaborative Document Editor, Part 2: OT Versus CRDTs, Presence and Offline Editing](/system-design/sd-collab-editor-deep-dive). The merge algorithms are explained in [article 133, CRDTs](/system-design/sd-crdts), and [article 134, operational transformation](/system-design/sd-operational-transformation).

It shows three ideas and nothing else:

| Concept | Where in the code | Proved by |
|---|---|---|
| **One owner per open document.** A `DocumentSession` runs on its own thread: one order, no locks. Opening a document raises `owner_epoch`; every append claims its `seq` range only where the epoch still matches, so an old owner's append matches no row. On any failed append (stale epoch, database error, timeout) the owner drops the document and closes its sockets, so the copy it merged ahead of the commit is never served; clients rejoin and resend, and the document reopens from the log. | `DocumentSession`, `Sessions`, `UpdateLog.claimOwnership`, `UpdateLog.appendBatch` | `UpdateLogIT`, `DocumentSessionIT` |
| **Edits that merge by themselves.** Every character has an ID (counter, client ID) and is inserted after another character; deletes leave tombstones; concurrent inserts at the same place are ordered by ID. The server still checks every update: role, size, characters only under the client IDs this connection registered, known references. `Ot` is an OT transform kept for comparison. | `CrdtDoc`, `CharId`, `Op`, `Ot`, `Members` | `CrdtDocTest`, `CrdtConvergenceTest`, `OtTest`, `CollabSocketIT` |
| **Store first, then tell anyone; log plus snapshots.** Updates are appended in batches (one commit), then each sender gets its `ack` and everyone else the `update`, in `seq` order. A resend reuses its client update ID and gets its old `seq` back; the same ID with a different body is rejected (`bad_update`) and the owner reloads its copy from the log. A snapshot is written every N updates (1,000; 5 in the tests) and when the last participant leaves; opening is the newest snapshot plus the updates after it. | `DocumentSession.flush`, `UpdateLog` | `UpdateLogIT`, `DocumentSessionIT` |

```
 editor ─┐                       ┌─ DocumentSession d-runbook (one thread, epoch 3)
 editor ─┼─ ws /v1/socket ──────►├─ DocumentSession d-other   (one thread, epoch 1)
 viewer ─┘                       └─────────┬─────────────────────────────────────
                                           │ claim epoch · append batch (epoch-checked)
                                           ▼ snapshot every N and on last leave
                     PostgreSQL: documents, doc_updates, doc_snapshots, doc_members, client_ids
```

## Code map

- `DocumentSession`: `join`, `onUpdate` (role check, `validate`, integrate into the owner's copy, queue), `flush` (append, then ack and relay in `seq` order; `StaleEpochException` → `abandon`), snapshots.
- `Sessions`: this server's open documents; opening one = `claimOwnership`, then `load`.
- `UpdateLog`: `claimOwnership`, `appendBatch`, `tail`, `saveSnapshot`, `load` (snapshot + tail). Schema in `src/main/resources/db/migration/V1__schema.sql`; the demo runbook in `V2__demo_document.sql`.
- `CrdtDoc`: `validate`, `integrate`, `localInsert`/`localDelete` (what a client library does), `encode`/`decode` for snapshots. `Ot`: insert/delete transform with a site tie-break.
- `CollabSocketHandler`: the socket frames. `DocumentController`: `GET /v1/documents/{id}` reads snapshot + tail from the log without taking ownership.

Socket frames (as in article 352, plus `user` and `client_id` on `join`, since there are no tickets here):

```
→ {"type":"join","doc":"d-runbook","user":"priya","client_id":"priya-laptop","have_seq":0}
→ {"type":"update","doc":"d-runbook","cid":"p-1","body":{"ops":[{"insert":"TLS ","id":[52,"priya-laptop"],"after":[16,"priya-laptop"]}]}}
← joined {role, seq, state | updates}   ack {cid, seq}   update {seq, author, cid, body}   reject {cid, code}
```

An insert's characters get IDs (52, priya-laptop), (53, priya-laptop), … each after the previous one; `{"delete":[[13,"priya-laptop"]]}` hides characters by ID. Reject codes: `read_only`, `bad_update`, and on join `no_access`, `client_id_taken`. A socket closed with code 4001 means "the owner changed: rejoin with `have_seq` and resend your outbox".

## Run it

```bash
docker compose up --build -d        # the app on :8080, PostgreSQL
```

Tests (unit tests, then integration tests on a real PostgreSQL via Testcontainers), all inside Docker:

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

## Try this

The runbook starts with one stored update: "Request the new certificate two weeks before expiry", characters (1, priya-laptop) to (51, priya-laptop). Character 16 is the space after "new". The `client` service (`demo/client.mjs`) joins, sends its updates one at a time, prints every frame and stays 3 seconds (`-e LINGER=0` to leave at once).

1. **Two people type at the same place at the same moment.**

   ```bash
   docker compose run --rm client priya priya-laptop 0 p-1 \
     '{"ops":[{"insert":"TLS ","id":[52,"priya-laptop"],"after":[16,"priya-laptop"]}]}' &
   docker compose run --rm client lukas lukas-laptop 0 l-1 \
     '{"ops":[{"insert":"server ","id":[52,"lukas-laptop"],"after":[16,"priya-laptop"]}]}' &
   wait
   curl -s localhost:8080/v1/documents/d-runbook
   # {"doc":"d-runbook","text":"Request the new TLS server certificate two weeks before expiry","seq":3,
   #  "owner_epoch":1,"snapshot_seq":3,"replayed":0}
   ```

   Each client gets its `ack` and the other's `update`, in `seq` order; which one is `seq` 2 depends on who arrived first, but the text doesn't: the counters tie at 52 and the larger client ID, `priya-laptop`, goes first, as in article 353's runnable. When both left, a snapshot was written at `seq` 3, so opening replays nothing.

2. **A resend after a lost ack.** Run the first `priya` command again with `have_seq` 3 instead of 0: the `ack` for `p-1` carries the `seq` it got in step 1 (2 or 3). Nothing new is stored and nobody is sent it again.

3. **The server checks what clients send.** Lukas's app reusing Priya's client ID is refused at join, and characters under someone else's ID are refused per update:

   ```bash
   docker compose run --rm client lukas priya-laptop 3
   # lukas <- {"type":"reject","doc":"d-runbook","cid":null,"code":"client_id_taken"}
   docker compose run --rm -e LINGER=0 client lukas lukas-laptop 3 l-2 \
     '{"ops":[{"insert":"!","id":[70,"priya-laptop"],"after":[51,"priya-laptop"]}]}'
   # lukas <- {"type":"reject","doc":"d-runbook","cid":"l-2","code":"bad_update"}
   ```

   Make Lukas a commenter and send a real edit: `reject {"code":"read_only"}`, never stored or relayed.

   ```bash
   docker compose exec postgres psql -U collab -d collab -c "UPDATE doc_members SET role = 'commenter' WHERE user_id = 'lukas'"
   docker compose run --rm -e LINGER=0 client lukas lukas-laptop 3 l-3 \
     '{"ops":[{"insert":" (at least)","id":[60,"lukas-laptop"],"after":[39,"priya-laptop"]}]}'
   ```

4. **A stale owner is fenced.** Pretend another session server took the document by raising the epoch, then delete "new " (characters 13 to 16):

   ```bash
   docker compose exec postgres psql -U collab -d collab -c "UPDATE documents SET owner_epoch = owner_epoch + 1"
   DEL='{"ops":[{"delete":[[13,"priya-laptop"],[14,"priya-laptop"],[15,"priya-laptop"],[16,"priya-laptop"]]}]}'
   docker compose run --rm -e LINGER=0 client priya priya-laptop 3 p-2 "$DEL"
   # priya <- {"type":"joined",...,"seq":3,"updates":[]}
   # priya closed 4001 owner changed
   ```

   The append with epoch 1 matched no row: no ack, nothing stored. Run the same command again (the client resending its outbox): the server opens the document afresh (epoch 3), and `ack {"cid":"p-2","seq":4}`. The text is now "Request the TLS server certificate …": "TLS " and "server " still hang off the deleted space, a tombstone.

5. **A crash leaves a tail.** Keep a client connected, kill the app, start it again:

   ```bash
   docker compose run --rm -e LINGER=30 client priya priya-laptop 4 p-3 \
     '{"ops":[{"insert":" (90-day certs)","id":[60,"priya-laptop"],"after":[51,"priya-laptop"]}]}' &
   sleep 6; docker compose kill app; wait; docker compose start app
   curl -s localhost:8080/v1/documents/d-runbook
   # {..."text":"Request the TLS server certificate two weeks before expiry (90-day certs)","seq":5,
   #  "owner_epoch":3,"snapshot_seq":4,"replayed":1}
   ```

   `p-3` was acknowledged, so it is in the log; no last-leave snapshot happened, so opening loads snapshot 4 and replays one update. The next `join` raises the epoch to 4.

Clean up: `docker compose --profile demo down -v && docker rmi collab-editor:1.0.0`.

What the tests prove:

- `CrdtDocTest`: article 353's two cases ("TLS server" at the same spot, both edits kept at different spots); local edits behave like string edits (2,000 random steps); integrating an update twice changes nothing; `validate` refuses foreign client IDs, unknown characters, a counter not above the character it follows, and empty updates; snapshots keep tombstones, so a late insert after a deleted character lands the same on every copy.
- `CrdtConvergenceTest`: 500 seeded random histories, three copies editing concurrently and receiving each other's updates late and out of order, all end equal to a copy that applied every update in one log order.
- `OtTest`: TP1 on 20,000 random insert/delete pairs, and the article's cases (OT gives "server TLS" where the CRDT gives "TLS server": both converge, the tie rules differ).
- `UpdateLogIT`: gap-free `seq`s; a resend, even within one batch, gets its old `seq`, and a reused ID with a different body gets `MISMATCH`; an older epoch's append throws `StaleEpochException` and stores nothing; open = snapshot + tail.
- `DocumentSessionIT`: a viewer's update is rejected and never relayed; client IDs can't be reused by another user, live or later; a resend after a lost ack isn't stored or relayed twice; a second server opening the document fences the first, whose client resends to the new owner; offline edits are rejected after a demotion while the client still catches up; snapshots every 5 updates and on last leave, and a new owner opens from snapshot 7 plus the tail; an append that fails with a database error (a CHECK constraint added mid-test) closes every socket with nothing acked or relayed, the next join sees only stored text, and the resend succeeds once the database accepts it; a client update ID reused for a different edit is rejected, never relayed, and dropped from the owner's copy.
- `CollabSocketIT`: three WebSocket clients type 60 random edits each at once; all copies and the stored text end equal, at `seq` 180.

## What production adds

Articles 352 and 353 cover each of these; they are left out because they don't change the concepts above:

- **Gateways and a leased session directory** in front of many session servers, with sockets that survive an owner move. Here one app owns every document it opens, and a client finds a new owner by reconnecting.
- **Authentication and the authorization service**: tickets, role changes pushed to live sessions within 5 seconds. Here `join` names the user, and a role is read when someone joins.
- **A CRDT library** (Yjs, Automerge, Loro) with rich text, marks, run-length IDs and garbage collection of deleted content. Here: plain text, one ID per character, tombstones kept.
- **Presence and cursors**, coalesced and expiring after 30 seconds; **per-gateway batched fan-out** for hot documents.
- **Snapshots in object storage**, a commit in two zones, compaction of rows older than 30 days, named versions. Here the snapshot state is a column, and a joining client with `have_seq` 0 gets the whole state while others get the updates they missed.
- **Closing idle sessions** to free memory; here an open document stays open until the app stops or loses ownership.
