# kv-store: a Dynamo-style key-value store

A small leaderless key-value store, built to show how the parts of a Dynamo-style design fit together and what each one does when something fails. Six identical nodes run in three availability zones; any node accepts any request.

What it demonstrates:

- **Consistent hashing with virtual nodes** (16 per node) and **zone-aware preference lists**: walking clockwise from a key's token, the first node of each zone becomes a home replica, so N = 3 means one copy per zone.
- **Any-node coordination with per-request W and R** (`?w=` on writes, `?r=` on reads; defaults W = 2, R = 2).
- **Two conflict modes**: last write wins (highest timestamp; the writer may supply its own) for most keys, and **dotted version vectors with siblings** for keys matching `.*:desired$`. Only a home replica mints a dot; a version-vector write that lands on another node is forwarded.
- **Sloppy quorum with hinted handoff**: when a home replica is judged down, its copy goes to the next live node on the ring in the same zone (or any zone if that zone is down), stored apart as a hint and replayed when the node returns.
- **Read path with digests and blocking read repair**: one full read plus R − 1 digests; a mismatch fetches the copies, merges them, writes the result back to stale replicas, then answers.
- **Merkle-tree anti-entropy** between pairs of replicas: compare 64-leaf trees top-down, exchange only keys under differing leaves.
- **Gossip membership with a phi accrual failure detector** (threshold 8). A node judged down is routed around, never removed. Nodes are identified by id, not address: every node-to-node request names its intended node, and a node refuses requests meant for another one (`web/TargetCheck`).
- **A log-structured storage engine**: an append-only log with a CRC32C per entry, an in-memory index of key to offset, recovery that cuts off a torn last entry, TTLs, and compaction that drops overwritten versions and, after a grace period, deletions and expired values. The log is synced every second (Cassandra's "periodic" mode) unless `KV_SYNC_EVERY_WRITE=true`.

## Course articles

- [154 Designing a Distributed Key-Value Store, Part 1: Requirements and the CAP Choice](/system-design/sd-kv-store-requirements-cap): why leaderless, N = 3 one per zone, W = R = 2, and per-dataset conflict handling.
- [155 Designing a Distributed Key-Value Store, Part 2: Architecture, Write Path and Read Path](/system-design/sd-kv-store-architecture): the design this project implements.

Each mechanism has its own article:

| Mechanism | Code | Article |
|---|---|---|
| Ring, virtual nodes, preference list | `ring/Ring` | [147](/system-design/sd-consistent-hashing), [148](/system-design/sd-virtual-nodes-rendezvous) |
| Any-node coordination, forwarding | `node/Coordinator` | [151](/system-design/sd-request-routing) |
| W, R, read repair, digests | `node/Coordinator`, `node/Quorum` | [135](/system-design/sd-leaderless-quorums), [136](/system-design/sd-quorum-limits) |
| Sloppy quorum, hints, replay | `cluster/Membership.healthyTargets`, `storage/HintStore`, `node/HintedHandoff` | [137](/system-design/sd-sloppy-quorums-hinted-handoff) |
| Merkle trees, gossip, phi detector | `node/MerkleTree`, `node/AntiEntropy`, `node/Gossip`, `cluster/PhiAccrualDetector` | [138](/system-design/sd-anti-entropy-merkle-gossip) |
| Last write wins | `model/StoredRecord.merge` | [132](/system-design/sd-conflict-avoidance-lww) |
| Dotted version vectors, siblings | `model/StoredRecord.merge`, `Coordinator.newVersion` | [141](/system-design/sd-version-vectors) |
| Log + index, compaction, TTL | `storage/LogStore`, `storage/ReplicaStore` | [84](/system-design/sd-log-hash-index), [86](/system-design/sd-lsm-compaction) |

## Architecture

```
            client (curl)  ──►  any node, e.g. n1:8081
                                    │
  ┌─────────────────────────────────▼─────────────────────────────────┐
  │ node (all six identical)                                          │
  │  request layer   KvController ─► Coordinator (put / get, W, R)    │
  │  cluster layer   Ring (16 vnodes/node) · Membership · Gossip      │
  │                  PhiAccrualDetector per peer                      │
  │  replication     HintStore + HintedHandoff · read repair ·        │
  │                  AntiEntropy (Merkle trees)                       │
  │  storage         ReplicaStore ─► LogStore (data.log, hints.log)   │
  └──────────────┬──────────────────────────────────────┬─────────────┘
                 │ JSON over HTTP, /internal/*           │
     zone-a: n1 n2          zone-b: n3 n4          zone-c: n5 n6
```

The core (`model`, `ring`, `storage`, `cluster`, `node`) is plain Java with no Spring in it; `KvNode` wires one node from it. The `web` package is the Spring Boot shell: the client API (`/kv`), the node-to-node API (`/internal`, `HttpTransport`), admin endpoints (`/admin`) and the timers (gossip every 500 ms, hint replay every 2 s, Merkle repair with the next peer every 30 s, log sync every 1 s, compaction every 60 s).

## Run it

Requires only Docker.

```bash
docker compose up --build -d      # six nodes on localhost:8081 ... 8086
docker compose ps                 # wait until all six are healthy (about 10 s)
docker compose down               # stop and delete everything, data included
```

### API

| Request | Meaning |
|---|---|
| `PUT /kv/{key}?w=2` with `{"value": "...", "context": "...", "ttlSeconds": 60, "timestamp": 1900}` | write (all body fields but `value` optional) |
| `DELETE /kv/{key}?w=2&context=...` | write a deletion marker |
| `GET /kv/{key}?r=2` | read: `values` (more than one = siblings), `context`, `askedReplicas`, `repairedReplicas`; 404 if absent |
| `GET /admin/status` | this node's membership view, hints pending per target, key count, log size |
| `GET /admin/preference-list/{key}` | the key's home replicas |
| `GET /admin/local/{key}` | this node's raw stored copy: siblings, dots, timestamps, context |
| `POST /admin/repair[?peer=n2]` | Merkle-tree repair with one or all live peers, now |
| `POST /admin/replay-hints`, `POST /admin/compact` | run those jobs now |

Errors: `503 Unavailable` when too few live nodes exist for W or R (nothing was written); `504 Timeout` when fewer than W replicas answered in time (the write may or may not have happened).

## Try this

Node ids, preference lists and timings below are from one run; the ring is the same on every run, timings vary a little.

**1. Placement.** Each key has one home replica per zone:

```bash
curl -s localhost:8081/admin/preference-list/shadow:m-4471:reported
# ["n4 (zone-b)","n6 (zone-c)","n1 (zone-a)"]
```

**2. Any node coordinates; last write wins.** Write through n2 (not a home replica), read through n5, then send a late write with an older timestamp:

```bash
H='Content-Type: application/json'
curl -s -X PUT localhost:8082/kv/shadow:m-4471:reported -H "$H" -d '{"value":"seq 42","timestamp":1900}'
# {"coordinator":"n2","sentTo":["n4","n6","n1"],"acks":2,"context":""}
curl -s -X PUT localhost:8083/kv/shadow:m-4471:reported -H "$H" -d '{"value":"seq 41","timestamp":1500}'
curl -s localhost:8085/kv/shadow:m-4471:reported
# {"coordinator":"n5","values":["seq 42"],...,"askedReplicas":["n4","n6"],"repairedReplicas":[]}
```

The late write was accepted (`acks: 2`) and lost: timestamp 1500 is older than 1900.

**3. Siblings.** `desired` keys use version vectors. Two writes that both start from "nothing seen" are concurrent, so both survive:

```bash
D=shadow:m-4471:desired
curl -s -X PUT localhost:8081/kv/$D -H "$H" -d '{"value":"cmd-17 set-tariff"}'
curl -s -X PUT localhost:8082/kv/$D -H "$H" -d '{"value":"cmd-18 reboot"}'
# {"coordinator":"n1",...}   n2 isn't a home replica of this key, so it forwarded the write to n1
curl -s localhost:8084/kv/$D
# {"values":["cmd-17 set-tariff","cmd-18 reboot"],"context":"bjE6Mg",...}
curl -s -X PUT localhost:8083/kv/$D -H "$H" -d '{"value":"cmd-17+18","context":"bjE6Mg"}'
curl -s localhost:8085/kv/$D
# {"values":["cmd-17+18"],...}
curl -s localhost:8086/admin/local/$D
# {"siblings":[{"value":"cmd-17+18","dot":{"node":"n3","counter":1},...}],"context":{"counters":{"n1":2,"n3":1}}}
```

The merging write carried the context it read, which covers both siblings, so it replaced them.

**4. A node goes down: sloppy quorum and hinted handoff.**

```bash
docker compose stop n4
curl -s localhost:8081/admin/status    # repeat until "n4":"down" (about 13 s)
curl -s -X PUT localhost:8081/kv/shadow:m-4471:reported -H "$H" -d '{"value":"seq 43","timestamp":2800}'
# {"coordinator":"n1","sentTo":["n3 (hint for n4)","n6","n1"],"acks":2,"context":""}
curl -s localhost:8083/admin/status    # "hintsPending":{"n4":1}
curl -s localhost:8082/kv/shadow:m-4471:reported        # R=2 works: "values":["seq 43"]
curl -s "localhost:8082/kv/shadow:m-4471:reported?r=3"  # {"error":"Unavailable","message":"only 2 live home replicas for R=3"}
docker compose start n4                # within about 10 s n3 replays the hint and "hintsPending" is {}
curl -s localhost:8084/admin/local/shadow:m-4471:reported   # "value":"seq 43"
```

n3 took the copy because it's the next live node in n4's zone. Reads count only home replicas, so R = 3 is refused while n4 is down.

**5. A whole zone goes down.** Wait until the node you write through sees both down:

```bash
docker compose stop n5 n6
curl -s localhost:8082/admin/status    # until "n5":"down","n6":"down"
for i in $(seq 1 20); do curl -s -o /dev/null -w "%{http_code} " -X PUT localhost:8082/kv/receipt:u-$i -H "$H" -d "{\"value\":\"upload $i\",\"ttlSeconds\":172800}"; done
# 200 200 200 ... (all 20)
curl -s localhost:8084/kv/receipt:u-7  # read through zone b: "values":["upload 7"]
docker compose start n5 n6             # hints for zone c are replayed within about 10 s
```

With zone c gone, its copies are hinted to nodes in zones a and b (`/admin/status` on n1 to n4 shows them under `hintsPending`). After the restart, every key has its three copies again.

**6. Writes the hints missed: Merkle-tree repair.** Writes made while a node is unreachable but not yet judged down (the first 10 to 15 s) get no hint. Cut n3 off the network, write, reconnect, repair:

```bash
docker network disconnect kv-store_default kv-store-n3-1
for i in $(seq 1 30); do curl -s -o /dev/null -X PUT localhost:8081/kv/meter:m-$i -H "$H" -d "{\"value\":\"reading $i\"}"; done
curl -s localhost:8081/admin/status    # n3 still "up", "hintsPending":{}: nobody kept a hint
docker network connect --alias n3 kv-store_default kv-store-n3-1
curl -s -X POST localhost:8083/admin/repair
# [{"peer":"n1","leaves":64,"differingLeaves":6,"keysCompared":9,"keysRepaired":9},
#  {"peer":"n2","leaves":64,"differingLeaves":5,"keysCompared":8,"keysRepaired":8}, ... zeros for n4, n5, n6]
curl -s -X POST localhost:8083/admin/repair   # every peer: "keysRepaired":0
```

n3 is a home replica of 17 of the 30 keys and missed all of them; comparing trees with n1 and n2 found them in 11 of the 64 leaves. Every key also has a zone-a replica, so nothing was left to find against n4, n5 and n6. (Pausing the container with `docker compose pause` doesn't work for this: the kernel keeps accepting connections, and n3 applies the buffered writes when it resumes, after the coordinator has already timed out on them.)

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v kv-m2:/root/.m2 eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

Unit tests and `ClusterTest` run six real nodes (each with its own log files) in one JVM, joined by an in-memory network that can stop a node (connections refused) or cut a link (calls never answer). The tests advance a manual clock and run gossip rounds themselves, so failure detection takes the same number of rounds on every run. `HttpClusterIT` starts six complete Spring Boot nodes over real HTTP and runs a short version of the walkthrough (quorum read, siblings, a stopped node with hint replay after restart, Merkle repair), and checks that a node refuses a node-to-node request addressed to another node.

| Test | What it proves |
|---|---|
| `quorumReadReturnsTheLatestWriteBecauseReadAndWriteSetsOverlap` | for 20 keys, one replica misses a W = 2 write; R = 1 on that replica returns the old value, R = 2 through every node returns the new one |
| `readRepairFixesAStaleReplicaBeforeAnswering` | the stale replica is rewritten before the read answers; the next read's digests match |
| `lastWriteWinsKeepsOnlyTheHighestTimestamp` | a late write with an older timestamp is silently lost |
| `concurrentWritesToAVersionVectorKeyBecomeSiblings...` | three concurrent writes (two through the same node) give three siblings; a write with the read context leaves one value on every replica |
| `aVersionVectorWriteSentToANonHomeNodeIsForwarded...` | the dot is minted by a home replica, not the receiving node |
| `writesToADownReplicaGoToAFallbackInItsZone...` | the hint lands in the down node's zone, is kept apart from the fallback's data, the restarted node recovers its log, and replay delivers and deletes the hint |
| `merkleTreeRepairBringsAReplicaThatMissedWritesBackInSync` | a node cut off without hints misses writes; repair with its peers restores every key, after which no leaf differs |
| `theClusterKeepsAcceptingReadsAndWritesWithAWholeZoneDown` | 100 writes and reads at W = R = 2 with zone c stopped; 100 hints replayed afterwards |
| `tooFewLiveNodesIsUnavailable...ButMissingAcksIsATimeout...` | W = 3 with a dropped link times out though the write landed on two replicas; with four nodes down W = 3 is refused and nothing is written |
| `gossipAndThePhiDetectorMarkAStoppedNodeDown...` | detection takes many rounds, recovery after restart a few |
| `ttlValuesDisappearFromReads...` | an expired value reads as absent but stays on disk until compaction after the grace period |
| `RingTest` | one replica per zone, same ring on every node, more vnodes give more even ownership, adding a node moves only the keys it takes |
| `StoredRecordTest` | merges are order-independent; deletion wins timestamp ties; a late sibling covered by a context is dropped |
| `MerkleTreeTest`, `LogStoreTest`, `PhiAccrualDetectorTest` | one changed or missing key shows up in exactly its leaf; torn and corrupted log tails are cut off; compaction; phi crosses 8 after about 18.4 mean intervals of silence |

## Simplified compared with production

- **Fixed membership.** The node list comes from configuration, and gossip spreads only liveness. Adding or removing nodes (token allocation, streaming ranges, pending-range writes) isn't implemented; article 155 describes it.
- **Random vnode tokens.** Each node's 16 tokens come from hashing its id, so ownership is only roughly even (`RingTest` shows the spread); real stores use a token allocator.
- **One log file per node, index in memory.** The storage engine is a log plus hash index (as in [article 84](/system-design/sd-log-hash-index)), not an LSM tree with SSTables and Bloom filters; article 155's runnable shows that read path, and its lab runs it on Cassandra. Every key must fit in memory.
- **No speculative retry, no replica latency ranking.** Reads ask the first R live home replicas (this node first if it is one).
- **No hint window, no throttling.** Hints are kept until delivered and replayed as fast as the target accepts them. Hints are created only for nodes already judged down, as described in the articles; Cassandra additionally stores a hint on the coordinator for any replica that fails to acknowledge.
- **Whole-tree repair.** Each repair session builds a tree over all keys two nodes share, rather than per token range, and nothing tracks what was already repaired (Cassandra's incremental repair does).
- **Plain HTTP and JSON** between nodes, no authentication or TLS.

## A bug the cluster found

The first Compose run of step 5 lost 11 of the replayed hints: the fallbacks reported them delivered, yet zone c lacked those copies. n5 and n6 had been stopped and started together and came back with each other's IP addresses, so with DNS answers still cached, hints addressed to n5 reached n6, which stored them as its own data. That is why real stores identify nodes by a host id rather than an address. The fix has two parts: every node-to-node request carries the id of the node it is meant for, and a node answers any request meant for another node with 421 Misdirected Request, so the sender keeps the hint. The JVM's DNS cache is also limited to 5 seconds (`KvStoreApplication`).
