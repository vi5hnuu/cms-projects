# Notification system

A small, runnable version of the notification platform from the System Design course:

- 292: [Design a Notification System, Part 1: Requirements and Notification Types](/system-design/sd-notifications-requirements)
- 293: [Design a Notification System, Part 2: High-Level Design](/system-design/sd-notifications-design)
- 294: [Design a Notification System, Part 3: Reliability, Templates, Settings, Rate Limits and Tracking](/system-design/sd-notifications-deep-dive)
- 375: [Exercises: Full Design Problems with Model Answers](/system-design/sd-exercises-full-designs) (the webhook delivery exercise)

One Spring Boot service (Java 25, Spring Boot 4.2), PostgreSQL and Kafka. The providers (APNs, FCM, an SMS
provider, an email service) are fakes inside the app.

```
POST /v1/notifications ──► notifications + outbox (one transaction) ──► 202 Accepted
                                     │ OutboxRelay
                                     ▼
                           notify.requests (Kafka, keyed by user)
                                     │ Planner: type catalog, contacts, settings, fallback, quiet hours
                                     ▼
          deliveries (PostgreSQL) ──► lanes: push.high push.normal push.bulk sms.high sms.normal
          'scheduled' rows wait;            email.high email.normal email.bulk (one consumer each)
          Scheduler releases them           │ DeliveryWorker: claim, expiry, settings, render,
                                            ▼ limiter, send, record
                                   FakeProvider (apns, fcm, sms, email)
          Sweeper: 'sending' too long ─► 'unknown' ─► reconcile per channel and category
          our bugs ─► push.dlq / sms.dlq / email.dlq
```

## The four ideas, and where they live

| Idea (article) | Code | Proved by |
|---|---|---|
| **Accepted means never lost, never doubled.** The notification and its outbox row commit together; the `(caller, idempotency_key)` unique index turns a retry into the same ID; the relay publishes at least once, and planning (`ON CONFLICT DO NOTHING` on `(notification_id, contact_id)`) and the worker's claim absorb the copies (293, deep dive 1) | `Notifications.accept`, `OutboxRelay`, `Planner.plan`, `Deliveries.claim`, `Scheduler` (republishes queued rows nobody claimed within a minute) | `AcceptIT`, `OutboxIT`, `SendPathIT` |
| **Lanes by channel and priority.** One Kafka topic and one consumer per lane, so a campaign backlog doesn't hold up a courier alert, even through the same provider limiter (293, deep dive 2) | `Topics`, `LaneConsumers`, `Limiters`, `TokenBucket` | `LanesIT`, `TokenBucketTest` |
| **The worker re-checks before it sends.** Claim, then expiry, then the customer's settings (an opt-out wins over a delivery planned hours earlier), then render in the customer's locale (293, deep dive 3; 294, deep dives 7–8) | `DeliveryWorker.handle`, `Settings`, `Templates`, `QuietHours`, `Planner` | `SendPathIT`, `QuietHoursTest`, `TemplatesTest` |
| **Every provider answer has a place.** A sealed `SendResult`: sent, retry later (`retrying` row with `not_before`, at most 6 attempts), no answer (`unknown`, reconciled by the sweeper: push resent with the same collapse ID, SMS and email looked up after a minute, then resent for security and order updates only), dead address (contact invalidated), opted out at the provider (preference recorded), our bug (dead-letter topic) (294, deep dive 6) | `Deliveries.record`, `Retries`, `Contacts`, `Preferences`, `DeadLetters`, `Sweeper`, `FakeProvider` | `OutcomesIT` |

The fake providers misbehave according to the address, so every outcome can be produced on demand:
`gone` → dead address, `stop` → opted out, `bad` → `400` (our bug), and on the first attempt only
`flaky` → `429` with `Retry-After: 5`, `timeout` → accepted but no answer, `lost` → no answer and not accepted.

## Run it

```sh
docker compose up --build -d          # app on http://localhost:8080 + PostgreSQL 18 + Kafka 4.4
```

The database starts with the two customers of article 292 (`c-7302` in Berlin with quiet hours 21:00–07:00,
`c-8150` in Chicago) and demo customers `c-flaky`, `c-gone`, `c-stop`, `c-bad`, `c-timeout`, `c-lost`.

Tests (unit + integration with a real PostgreSQL and Kafka through Testcontainers), all in Docker:

```sh
docker run --rm -v "$PWD":/w -w /w -v /var/run/docker.sock:/var/run/docker.sock \
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

29 tests: 10 unit tests, 19 integration tests. The integration tests move an injected clock instead of
sleeping through quiet hours, `Retry-After` waits and the sweeper's minute.

## Try this

A helper for the walkthrough:

```sh
send() { curl -s -X POST localhost:8080/v1/notifications -H 'Content-Type: application/json' \
  -H 'X-Caller: demo' -H "Idempotency-Key: $1" -d "$2"; echo; }
```

**1. Accept, retry, plan.** The same key twice gives the same ID; the courier push goes to c-7302's iPhone
only (the iPad's token is invalid), in German, at any hour (this type ignores quiet hours):

```sh
send L-20931/courier_near '{"type":"order.courier_near","user_id":"c-7302","data":{"courier":"Sam","eta_minutes":4}}'
# {"id":1,"status":"accepted"}
send L-20931/courier_near '{"type":"order.courier_near","user_id":"c-7302","data":{"courier":"Sam","eta_minutes":4}}'
# {"id":1,"status":"accepted"}
curl -s localhost:8080/v1/notifications/1
# {"id":1,"type":"order.courier_near","user_id":"c-7302","deliveries":[{"id":1,"channel":"push",
#  "address":"apns:7f3a","lane":"push.high","state":"sent","attempts":1,...}]}
docker compose logs app | grep FAKE
# FAKE apns accepted delivery 1 to apns:7f3a (collapse-id n-1): Sam ist gleich bei dir (noch 4 Min.)
```

**2. Fallback and missing data.** c-8150 has no push token, so the courier alert goes by SMS; a request
without a declared variable is refused before anything is stored:

```sh
send L-31877/courier_near '{"type":"order.courier_near","user_id":"c-8150","data":{"courier":"Ivy","eta_minutes":6}}'
# {"id":3,"status":"accepted"}   (the retry in step 1 used up ID 2: ON CONFLICT still draws from the sequence)
curl -s localhost:8080/v1/notifications/3        # channel sms, address +13125550148, lane sms.high, state sent
send x1 '{"type":"order.courier_near","user_id":"c-8150","data":{"courier":"Ivy"}}'
# {"detail":"type order.courier_near needs data.eta_minutes","status":400,...}
```

**3. Quiet hours.** An offer to c-7302: push is off for offers, email is on. Sent between 21:00 and 07:00
Berlin time, the email is `scheduled` with `not_before` at the next 07:00 Berlin (05:00 or 06:00 UTC,
depending on daylight saving); sent during the day, it goes out at once:

```sh
send wk50/c-7302 '{"type":"offer.weekly","user_id":"c-7302","data":{"week":50}}'
curl -s localhost:8080/v1/notifications/4        # one email delivery, lane email.bulk: scheduled or sent
docker compose logs app | grep "FAKE email"   # once sent: "Woche 50: unsere Angebote für dich." (de-DE falls back to de)
```

**4. The outcomes.** Each demo customer triggers one branch of `Deliveries.record`:

```sh
send f1 '{"type":"security.sign_in_code","user_id":"c-flaky","data":{"code":"424242"}}'      # retrying, then sent after 5 s, attempts 2
send g1 '{"type":"order.courier_near","user_id":"c-gone","data":{"courier":"Sam","eta_minutes":4}}'  # push failed: unregistered
send g2 '{"type":"order.courier_near","user_id":"c-gone","data":{"courier":"Sam","eta_minutes":2}}'  # now via SMS: the token is invalid
send s1 '{"type":"order.courier_near","user_id":"c-stop","data":{"courier":"Sam","eta_minutes":4}}' # SMS fallback, suppressed: opted_out
send b1 '{"type":"order.courier_near","user_id":"c-bad","data":{"courier":"Sam","eta_minutes":4}}'   # failed: dead_letter: 400 bad request
send t1 '{"type":"security.sign_in_code","user_id":"c-timeout","data":{"code":"777000"}}'   # unknown, then sent (found_by_lookup) after ~1 min
send l1 '{"type":"offer.weekly","user_id":"c-lost","data":{"week":50}}'                      # unknown, then failed (unknown_outcome) after ~1 min
docker compose logs app | grep ALERT       # the dead-lettered delivery
```

Read each with `curl -s localhost:8080/v1/notifications/<id>` (IDs 5 to 11 on a fresh stack). The `reason`
keeps the last notable event, so the flaky code reads `sent` with `retry_after_5s` and `attempts: 2`.
The STOP reply is now a preference (`c-stop | order_updates | sms | f | provider`), so a further courier
alert to c-stop plans no delivery:
`docker compose exec postgres psql -U notify -c "select * from preferences where source = 'provider'"`.

**5. An opt-out wins over a planned delivery.** `PUT /v1/users/{user}/preferences/{category}/{channel}`
with `{"enabled": false}`, for example on c-7302's offer email while the offer from step 3 is still
`scheduled`; at 07:00 Berlin the worker marks it `suppressed` (`opted_out`) instead of sending it.
`SendPathIT` does this with a moved clock.

```sh
docker compose down -v
```

## What is simplified, and why

The project keeps the four ideas above and leaves out the rest of the design, which the articles cover:

- **No status ingest, receipts, inbox, device registration, campaigns, cancel or one-click unsubscribe.**
  They are more endpoints on the same tables, not new mechanisms. The app API is reduced to one
  preferences cell, without sign-in (`X-Caller` stands in for the caller's identity, and type ownership,
  caller quotas and the `cancelled` and `delivered` states are left out).
- **Retries wait in the database only.** Article 294 sends short waits through retry topics
  (`push.retry.10s`, …) and a forwarder; here every wait is a `retrying` row that the scheduler requeues,
  the path the article uses for waits longer than ten minutes. No jitter: the fake's `Retry-After` sets the wait.
- **No redrive tool, circuit breaker, retry budget or second SMS provider.** The dead-letter topic and
  the alert log line are there; what happens after the fix is design only.
- **No frequency caps, deduplication keys, digests or template versions.** Templates render at send time
  from `application.yml` with the locale fallback; versions aren't pinned. `silent` quiet hours and the
  random spread after the window ends are left out.
- **The limiter is in-process** (one token bucket per provider) and doesn't lower its rate on `429`;
  production shares it between workers (articles 268, 271). Workers handle one message at a time per lane,
  not hundreds in flight.
- **Settings are read from PostgreSQL on every check**, not from a cache invalidated by `settings.changed`
  events. One app instance; IDs are `bigserial`, not UUIDv7; deliveries aren't partitioned by day.
