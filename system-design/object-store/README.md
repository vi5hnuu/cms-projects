# Object store

The core of the S3-like object store design: a Spring Boot front end that keeps keys in PostgreSQL and erasure-codes the bytes across six data nodes. It shows three ideas and nothing else:

1. **Bytes first, metadata last.** An object becomes visible at one atomic metadata commit, after its bytes are durable. Conditions (`If-None-Match`, `If-Match`) are checked inside that commit.
2. **Reed–Solomon 4 + 2 across nodes.** Any two of the six nodes can be lost and every byte still comes back. A segment is acknowledged once 5 chunks are durable, and every chunk carries a CRC32C that's checked on every read.
3. **Orphan sweep with a commit deadline.** Bytes that no key points to are deleted. Bytes that a commit will still reference are never deleted.

Articles:

- 338: [Design S3-Like Object Storage, Part 1: Requirements, Buckets and the Data Path](/system-design/sd-object-storage-design)
- 339: [Design S3-Like Object Storage, Part 2: Data Placement, Replication, Erasure Coding and Checksums](/system-design/sd-object-storage-durability)
- 340: [Design S3-Like Object Storage, Part 3: Metadata, Listing, Versioning, Multipart Upload and Garbage Collection](/system-design/sd-object-storage-metadata)

## How it fits together

```text
                 PUT/GET/DELETE /{bucket}/{key}
                              │
                 ┌────────────▼─────────────┐   commit / find / referencedObjectIds
                 │ front end (Spring Boot)  ├──────────────────► PostgreSQL: objects(bucket, key → object_id, ...)
                 │ ObjectStore, DataPath,   │
                 │ MetadataService,         │
                 │ OrphanSweeper            │
                 └──┬────┬────┬────┬────┬───┘
     chunk i of every segment goes to node i   (d1 d2 d3 d4 = the data itself, p1 p2 = parity)
        ┌───────┘    │    │    │    │   └────────┐
      dn-a1  dn-a2  dn-b1  dn-b2  dn-c1  dn-c2       data nodes: same image, ROLE=datanode,
       d1     d2     d3     d4     p1     p2         a plain JDK HTTP server, files + CRC32C
      zone a        zone b        zone c
```

An object is cut into 8 MiB segments. Each segment becomes 4 data chunks of 2 MiB plus 2 parity chunks, and the chunks are stored as files named `{objectId}.{segment}.{chunk}`. The object ID is a UUIDv7-style value that carries its birth time and is never reused, so the bytes behind an ID never change.

| Concept (article) | Code | Proved by |
|---|---|---|
| Bytes first, one atomic commit makes the object visible; overwrites are all-or-nothing (338) | `ObjectStore.put`, `MetadataService.commit` | `CommitLastIT`: during a paused upload the chunks are already on all six nodes and GET is 404; an overwrite in flight still serves the whole old version |
| A bad checksum commits nothing (338) | `ObjectStore.put` (`BadDigestException`) | `CommitLastIT`: 400 BadDigest, key absent, the written chunks are left as orphans |
| Conditions are checked inside the commit (338) | `MetadataService.commit`: `ON CONFLICT DO NOTHING` / `UPDATE … WHERE etag =` | `CommitLastIT`: 10 racing `If-None-Match: *` uploads give one 200 and nine 412; a stale `If-Match` gets 412 |
| Systematic RS(4,2) over GF(256): any 4 of 6 chunks rebuild a segment (339) | `ReedSolomon` (the same construction as 339's program) | `ReedSolomonTest`: same parity bytes as the article's output, all 15 two-loss patterns, 3 losses fail; `ErasureCodingIT`: GET is byte-exact with every pair of nodes stopped, 503 with three |
| Acknowledge at k + 1 = 5 durable chunks, wait for slow nodes only until a deadline (339) | `DataPath.writeSegment`, `Acks.await` | `ErasureCodingIT`: one node down → 200, two down → 503 and nothing committed; a hung node costs the 500 ms deadline, not the 2 s timeout; an object written with 5 chunks survives one more loss, not two |
| CRC32C per chunk, checked on every read; a corrupt chunk counts as lost (339) | `DataNode.read` | `DataNodeTest`, `ErasureCodingIT`: a flipped byte is refused by its node and the GET is still exact |
| Commit deadline (6 h) + sweep minimum age (24 h): the sweeper never deletes bytes a commit will reference (340) | `MetadataService.commit`, `OrphanSweeper.sweep` | `OrphanSweepIT`: failed-upload bytes kept at 23 h and gone at 25 h; an upload paused for 5 h still commits; one taking 7 h gets 400 RequestTimeout and its bytes are swept; overwritten and deleted objects' bytes are swept while the current version stays |

## Run it

```bash
docker compose up --build          # front end on http://localhost:8080, PostgreSQL 18.7, six data nodes
```

Compose shortens the clock so you can watch it: the commit deadline is 20 s and the sweep age 60 s, with a sweep every 10 s. The articles use 6 h and 24 h, and so do the tests and the default config.

**1. Store a 20 MB video.** It becomes three segments, so each node holds three chunk files.

```bash
head -c 20000000 /dev/urandom > trail.mp4 && shasum -a 256 trail.mp4
curl -i -X PUT --data-binary @trail.mp4 localhost:8080/trailpix/2026/0306-trail.mp4   # 200, ETag, x-amz-checksum-crc32c
docker compose exec dn-a1 ls -l /data     # <id>.0.0 and <id>.1.0 (2,097,156 bytes: 4-byte CRC + 2 MiB), <id>.2.0 (805,700)
```

**2. Lose two nodes, then three.**

```bash
docker compose stop dn-a1 dn-b2
curl -s localhost:8080/trailpix/2026/0306-trail.mp4 | shasum -a 256    # the same hash as trail.mp4
docker compose stop dn-c1
curl -s localhost:8080/trailpix/2026/0306-trail.mp4                    # 503 ... only 3 of 6 chunks readable
docker compose up -d --wait
```

With the same two nodes stopped, a PUT gets `503 ... 4 chunks durable`: four chunks could rebuild the data, but with no margin left. With one node stopped, a PUT succeeds with 5 chunks.

**3. A conditional PUT loses inside the commit.**

```bash
curl -X PUT -H 'If-None-Match: *' --data-binary 'other' localhost:8080/trailpix/2026/0306-trail.mp4   # 412 PreconditionFailed
```

**4. Orphans and the commit deadline.**

```bash
curl -X PUT -H 'x-amz-checksum-crc32c: AAAAAA==' --data-binary @trail.mp4 localhost:8080/trailpix/2026/bad.mp4   # 400 BadDigest
head -c 3000000 /dev/urandom > slow.bin
curl -X PUT --limit-rate 100k --data-binary @slow.bin localhost:8080/trailpix/2026/slow.bin   # ~30 s, then 400 RequestTimeout
docker compose exec dn-a1 ls /data | cut -d. -f1 | sort -u    # four object IDs
```

The four IDs are the video and three failed uploads: the 412 from step 3, `bad.mp4` and `slow.bin`. Each failed upload left its chunks on the nodes, but no key points to them. About a minute after each was born, the sweeper removes them. `docker compose logs app | grep swept` shows lines like `swept 2 orphaned object IDs from dn-a1:9000`, and after that `ls` lists only the video's ID. Overwriting or deleting a key frees its old bytes the same way.

`docker compose down -v` removes everything.

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

There are 6 unit tests and 15 integration tests. The integration tests run on a real PostgreSQL (Testcontainers) with six real `DataNode` servers in the test JVM, so stopping, hanging or corrupting a node is one line. Segments are 64 KiB there, so small objects still have several segments. A `TestClock` moves the 6 h and 24 h deadlines instantly.

## What production adds

These are left out on purpose. The articles cover them, and here they would hide the three ideas:

- **Repair and scrubbing** (339). A missing chunk is only logged here, so an object written with a node down keeps a margin of one until it's rewritten. `ErasureCodingIT` shows why that matters. Production queues missing chunks for repair and scrubs every disk periodically.
- **Placement** (339). There's one fixed group of six nodes and no cluster map, so a PUT can't move to another group. With two chunks per zone, any 5 acknowledged chunks always span all three zones, so the zone check from 339 is implied. RS 9 + 6 with five chunks per zone is the article's choice for real zones.
- **Small objects** (339). There are no packed volumes or compaction: a 5-byte object is still six tiny chunk files.
- **The rest of the API** (338, 340). Not implemented: signing and pre-signed URLs, bucket management, LIST, ranged GET, HEAD, versioning and delete markers, multipart upload, lifecycle.
- **A GC queue** (340). Overwritten bytes wait for the sweep age instead of being queued in the commit. A real sweep also merges sorted streams from a snapshot instead of holding a set in memory, and a range-sharded metadata store replaces one PostgreSQL.
- **Mid-stream failure on GET.** The first segment is read before the status is sent, so too few nodes gives a clean 503. If nodes die halfway through a large GET, the connection is cut.
