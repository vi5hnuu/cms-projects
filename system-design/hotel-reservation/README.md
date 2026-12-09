# Hotel reservation

The booking core of the hotel design: a Spring Boot service on PostgreSQL that can't sell a room twice, turns a double click into one booking, and never gives rooms back while a payment might still take money. It's small on purpose. Every class serves one of the concepts below, and the tests prove them.

Articles:

- 331: [Design a Hotel Reservation System, Part 1: Requirements, APIs and Data Model](/system-design/sd-hotel-requirements)
- 332: [Design a Hotel Reservation System, Part 2: Preventing Double Booking](/system-design/sd-hotel-concurrency)
- 333: [Design a Hotel Reservation System, Part 3: Scaling, Caching and Consistency Between Services](/system-design/sd-hotel-scaling)
- 375: [Exercises: Full Design Problems with Model Answers](/system-design/sd-exercises-full-designs) (the parking exercise reuses the same pattern)

## The concepts and where they live

```text
POST /v1/reservations ──► BookingService.hold          one transaction (read committed):
                            keys.claim                    idempotency_key row (waits on a concurrent twin)
                            inventory.reserve             lock nights in order, conditional +rooms
                            nights updated == nights?     else SoldOutException -> rollback, 409
                            reservations.insertHeld       status held, expires in 15 min
                            outbox.append                 ReservationHeld, same transaction
POST /v1/reservations/{id}:confirm ──► ConfirmService.confirm
                            attempts.begin                txn: held -> confirming (only while live)
                            provider.pay (4 s timeout)    outside any transaction
                            settle                        APPROVED -> confirmed | DECLINED -> held | else 202
HoldExpiryJob (5 s)        reservations.releaseExpired    held -> released, SKIP LOCKED, rooms back
PaymentReconciler (30 s)   provider.lookup / cancel       resolves "unknown"; at the deadline cancels first
POST /v1/reservations/{id}:cancel      confirmed -> cancelled, rooms back once
```

| Concept (article) | Code | Proved by |
|---|---|---|
| No overbooking under concurrent holds: conditional update on rows locked in night order, `within_limit` CHECK as a backstop (332) | `Inventory.reserve`, `V1__schema.sql` | `HoldConcurrencyIT`: 200 concurrent holds with 5 rooms left, exactly 5 succeed; 100 overlapping multi-night stays, no deadlock, counters equal the reservations |
| A stay takes every night or none (332) | row count check in `BookingService.hold` | `HoldConcurrencyIT`: full, stopped or missing night changes nothing, and the key isn't kept |
| Idempotent hold (331, 332) | `IdempotencyKeys` | `IdempotentHoldIT`: the same key 20 times at once gives one reservation; another body gives 422; keys are scoped per customer |
| Holds expire; expiry and confirm are compare-and-set (332) | `Reservations.releaseExpired`, `PaymentAttempts.begin` | `HoldExpiryIT`: released once by two job instances; confirm racing expiry, one winner per hold |
| Never release rooms while money might be taken (333) | `ConfirmService`, `PaymentReconciler` | `PaymentIT`: timeout leaves `confirming` past the hold time until the reconciler confirms; decline keeps the hold; an outcome delivered 10 times is applied once; abandoned 3-D Secure is cancelled at the provider, then released; money taken before the deadline confirms |
| Every transition writes its event in the same transaction (175) | `Outbox` | asserted throughout (one `ReservationHeld`, `ReservationConfirmed`, ... per change) |

## Run it

```bash
docker compose up --build          # app on http://localhost:8080, PostgreSQL 18.7
```

The database starts with article 331's hotel 7301: KING-VIEW has 3 rooms left from 11 to 13 March 2027, STD-QUEEN is full on the 13th (the concert night), and SUITE is stopped on the 14th.

**1. Twenty guests, three rooms.** All at once, each with its own key:

```bash
seq 1 20 | xargs -P 20 -I{} curl -s -o /dev/null -w '%{http_code}\n' -X POST localhost:8080/v1/reservations \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: kv-guest-{}' -H 'X-Customer-Id: {}' \
  -d '{"hotel_id":7301,"room_type":"KING-VIEW","check_in":"2027-03-11","check_out":"2027-03-14","rooms":1}' | sort | uniq -c
```

Expected: `3 201` and `17 409`. The counters stop exactly at the limit:

```bash
docker compose exec postgres psql -U hotel -d hotel -c \
  "SELECT night, reserved, rooms + overbook AS lim FROM inventory WHERE hotel_id = 7301 AND room_type = 'KING-VIEW' ORDER BY night LIMIT 5"
```

The 11th, 12th and 13th show `42 | 42`; the 10th and 14th stay at 39.

**2. A stay through a full night** (`STD-QUEEN`, 11 to 14 March) gets `409` with type `sold-out`, and no counter changes.

**3. A double click.** Send this twice:

```bash
curl -i -X POST localhost:8080/v1/reservations -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: 6f1c0f4e-3b9a-4d1e-9c55-2a7e3d0b9f11' \
  -d '{"hotel_id":7301,"room_type":"SUITE","check_in":"2027-03-11","check_out":"2027-03-14","rooms":1}'
```

Both answers are `201` with the same `reservation_id` and a total of 152000 (1,520.00 EUR, as in article 331); SUITE's `reserved` goes from 2 to 3 once. The same key with `"rooms":2` gets `422`.

**4. Paying.** The token picks how the fake bank behaves: `tok_ok`, `tok_decline`, `tok_slow` (approves after 5 s, longer than the 4 s timeout) or `tok_3ds` (waits forever for the guest). Take a `reservation_id` from step 1 as `$ID`:

```bash
confirm() { curl -s -w ' -> %{http_code}\n' -X POST "localhost:8080/v1/reservations/${ID}:confirm" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: ${1}" -d "{\"payment_method\":\"${2}\"}"; }
confirm k1 tok_decline      # 402 payment-declined, the reservation is still held
confirm k2 tok_ok           # 200 confirmed, with a confirmation code like 7301-HM0JZ
confirm k2 tok_ok           # 200 again, the same code: the stored answer, no second charge
```

With a second reservation, `confirm k3 tok_slow` answers `202 confirming` after 4 seconds, and a repeat with the same key gets `409 confirm-in-progress`. Within about a minute, `GET /v1/reservations/$ID` shows `confirmed`: the reconciler asked the provider and learned the money was taken. The rooms were held the whole time. A `tok_3ds` payment stays `confirming` (also past the 15-minute hold) until its 30-minute deadline. Then the reconciler cancels it at the provider and releases the rooms.

**5. Cancel**: `curl -X POST "localhost:8080/v1/reservations/${ID}:cancel"` returns the reservation as `cancelled`, gives its rooms back, and returns the same answer if repeated.

`docker compose down -v` removes everything.

## Tests

```bash
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

6 unit tests and 19 integration tests on a real PostgreSQL (Testcontainers). The tests move a `TestClock` instead of sleeping. The only real waits are the fake bank's 5-second slow approval in two `PaymentIT` tests and the 4-second provider timeout.

## What production adds

Left out on purpose, because the articles cover them and they'd hide the core:

- **Search, offers and prices**: availability cache, signed `offer_id` with `valid_until`, rate plans (331, 333). Here a hold names the stay directly and is priced from `nightly_rate`.
- **Partners and staff**: `UNIQUE (partner_id, partner_ref)` one-step bookings, inventory edits with version checks (331, 332).
- **Login**: the `X-Customer-Id` header stands in for the authenticated customer that scopes idempotency keys.
- **Event publishing**: the outbox table is written but not relayed to Kafka (article 175).
- **A real provider**: webhooks with signature checks and an inbox, retry backoff, refunds after cancellation (333, 343–345). The fake lives in the app.
- **Retries on 40001/40P01**: the ordered locks make deadlocks between holds impossible here, so there's no retry wrapper.
- **The 10-minute hold on hot nights, key pruning after 24 hours, sharding by hotel** (332, 333).
