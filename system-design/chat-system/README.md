# Chat system

The core of the chat design: WebSocket gateways and a message service on PostgreSQL and Redis that give every message one place in its conversation, turn a retried send into the same message, and never lose a message while a device is connecting, reconnecting or sitting on a crashed gateway. It's small on purpose. Every class serves one of the concepts below, and the tests prove them.

Articles:

- 298: [Design a Chat System, Part 1: Requirements and Client Connections](/system-design/sd-chat-requirements)
- 299: [Design a Chat System, Part 2: Services, Storage and Message IDs](/system-design/sd-chat-design)
- 300: [Design a Chat System, Part 3: Message Flows, Multiple Devices, Groups and Presence](/system-design/sd-chat-deep-dive)

## The concepts and where they live

```text
device ──WebSocket──► gateway (ChatSocketHandler, one Connection per device)
  hello                 1. registry.register     Redis devices:{user} -> "gw|epoch"
                        2. sync.changesSince     member rows changed after the device's version
                        3. send "changes", then the messages held back meanwhile
  send                  SendService.send         one transaction: lock conversation, member check,
                                                 dedupe, last_seq + 1, insert, outbox.append
OutboxRelay (50 ms) ──► FanOutWorker.onMessageStored, per member:
                        memberState.advance      replay-safe, committed first
                        registry.devices         skips gateways whose lease gw:{id} expired
                        gateways.deliver         PUBLISH deliver:{gw} -> that gateway's connection
                        no live device?          notifications.request (push stub: a log line)
```

| Concept (article) | Code | Proved by |
|---|---|---|
| Gapless per-conversation seq in commit order, under the conversation's row lock (299) | `SendService.send`, `Conversations` | `SendIT`: 60 concurrent sends from 6 devices get exactly 1..60 |
| The client names the message, the server places it: a retry gets the same seq (298) | `Messages.findSeq`, `UNIQUE (conversation_id, sender_device, client_msg_id)` | `SendIT`: a retry and 20 concurrent retries store one row; `FanOutIT`: resend after reconnecting gets the same seq and the recipient sees it once |
| Store first, then tell anyone: an outbox written in the send transaction drives everything else (299) | `Outbox`, `OutboxRelay` | `FanOutIT`: a replayed event changes member state once |
| Register first, then sync; messages arriving during the sync are held and sent after it (298) | `ChatSocketHandler.hello`, `Connection`, order in `FanOutWorker` | `SyncIT`: a message stored after the sync read still arrives, after the `changes` frame, once (swap the two lines in `hello` and this test fails) |
| Sync by version: only the conversations that changed (298) | `MemberState.advance`, `SyncService` | `SyncIT` |
| Every member's other devices, including the sender's laptop; push only with no live device (298, 300) | `FanOutWorker`, `PushPolicy` | `FanOutIT` |
| Registry as soft state: epochs and a conditional delete for the reconnect race, per-gateway leases (299) | `DeviceRegistry` | `RegistryIT`; `FanOutIT`: a device on a crashed gateway gets a push once the lease expires |
| Non-members are rejected without using up a seq (298) | `Members.requireMember` | `SendIT`, `FanOutIT` |

## Run it

```bash
docker compose up --build    # gateways gw-1 on :8081 and gw-2 on :8082, PostgreSQL 18.7, Redis 8.12
```

The database starts with article 298's cast: Amara (phone `d-a1`, laptop `d-a2`), Bao (`d-b1`), Chidi (`d-c1`), Dana (`d-d1`), the direct chat `c-4471` (Amara and Bao) and the group "Saturday hike" `c-5120` (all four). The `client` service is a 20-line device app (`demo/chat.mjs`, Node 24): `client <gateway> <device> <seconds> [<conv> <client_msg_id> <text>]...` prints every frame it receives.

**1. One message, two gateways, a retry.** In two terminals, connect Amara's laptop to gw-1 and Bao to gw-2:

```bash
docker compose run --rm client gw1 d-a2 60
docker compose run --rm client gw2 d-b1 60
```

Each prints `{"type":"changes","items":[],"version":0}`. In a third, Amara's phone sends through gw-2, then sends the same message again with the same ID (a retry after a lost answer):

```bash
docker compose run --rm client gw2 d-a1 3 c-5120 k9 "Running late" c-5120 k9 "Running late"
```

The phone gets `accepted ... "seq":1` twice. The laptop (on the other gateway) and Bao each print one `{"type":"message","conv":"c-5120","seq":1,"sender":"u-2001",...}`; the phone gets no copy of its own message. `docker compose logs gw1 gw2 | grep push` shows one push each for `u-2003` and `u-2004`, who have no connected device.

**2. A non-member.** `docker compose run --rm client gw1 d-c1 2 c-4471 k3 "Meet at 8"` prints `{"type":"rejected","client_msg_id":"k3","code":"not_a_member"}`. Its `changes` frame shows Chidi's sync: `[{"conv":"c-5120","last_seq":1}]`.

**3. A crashed gateway.** Connect Bao to gw-2 again (`docker compose run --rm client gw2 d-b1 60`), then `docker compose kill gw2`. Bao's registry entry is still there (`docker compose exec redis redis-cli HGETALL devices:u-2002`), so a message sent right away through gw-1 (`client gw1 d-a1 2 c-4471 k20 "You there?"`) goes to a dead gateway and nobody is pushed. After 10 seconds the lease `gw:gw-2` has expired, and the next one (`k21`) logs `push requested: user=u-2002 conv=c-4471 seq=2`. Neither message is lost; both are in storage for Bao's next sync:

```bash
docker compose run --rm --entrypoint wget client -qO- "http://gw1:8080/v1/conversations/c-4471/messages?after_seq=0"
```

`docker compose --profile demo down -v` cleans up.

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

13 integration tests against real PostgreSQL and Redis (Testcontainers), most through real WebSocket connections. No sleeps: they poll with Awaitility.

## What production adds

- **Tickets, resume tokens and admission control** at connect, heartbeat timeouts (60 s) and re-registering every connection every 60 s (298, 299). The gateway answers `ping` but doesn't close idle sockets.
- **Change data capture into Kafka** instead of a polling relay, many fan-out workers, and delivery that notices a dead gateway at once instead of after its lease (299). Redis pub/sub here is fire-and-forget: a message published to a crashed gateway is simply dropped, and the device gets it at its next sync.
- **Shards:** conversations and messages by `conversation_id`, member state by `user_id` (299); one PostgreSQL plays both here.
- **Batched and coalesced member updates, large groups that pull a shared head, the full push policy** (muted, already read, stale, large groups), **receipts, read state across devices, typing, presence and end-to-end encryption** (300).
