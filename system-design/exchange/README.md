# Exchange

The heart of a stock exchange in plain Java: a price-time matching engine behind a sequencer, an input log that replays to identical outputs, a hot standby that takes over without a gap or a duplicate, and a market data feed handler that repairs lost packets. A small Spring Boot app puts one book (VLQR) behind HTTP so you can trade on it with curl.

It is the companion project of:

- 349: [Design a Stock Exchange, Part 1: Orders, Order Books and Market Data](/system-design/sd-exchange-fundamentals)
- 350: [Design a Stock Exchange, Part 2: Trading, Market Data and Reporting Flows](/system-design/sd-exchange-design)
- 351: [Design a Stock Exchange, Part 3: Low Latency, Event Sourcing, High Availability and Fairness](/system-design/sd-exchange-deep-dive)

It shows four ideas and nothing else:

| Concept | Where in the code | Proved by |
|---|---|---|
| **Price-time priority.** Best price first, oldest order first within a price, trades at the resting order's price; DAY, IOC and FOK; a replace keeps its place only for a smaller quantity at the same price. The book is sorted price levels (`TreeMap`), a doubly linked FIFO queue per level, and an index by order ID. Prices are integer ticks. | `MatchingEngine`, `OrderBook`, `PriceLevel`, `Order` | `MatchingEngineTest`, `ExchangeApiIT` |
| **The sequencer and the input log.** One thread hands out gap-free sequence numbers and UTC time stamps, appends to the log, then hands the message to the engine. The engine never reads a clock: order IDs, trade IDs and output numbers are counters, times come from the input record. So replaying the log gives the same outputs, field for field, and moving one message changes who trades. | `Sequencer.onInbound`, `SequencedMessage`, `EventHash` | `ReplayTest`, `GET /replay` |
| **Hot standby and failover.** The input log has three copies (leader A, standby B, log-only C). The leader matches at once but holds outputs until their input is on 2 of 3 copies, and stamps each output with its term. Readers drop older terms and repeats. A standby that agrees with every output already sent takes over at the readers' next output number; one that stamped its own times is refused. | `EngineLoop.run`, `ReplicatedLog`, `Standby`, `Outputs`, `OutputReader` | `FailoverTest` |
| **A gap-repairing feed handler.** The engine's outputs become Level 3 messages, numbered gap-free, one packet per input, sent on two lines. The handler keeps the first copy, never applies past a gap, asks for small gaps again (retransmission) and reloads a snapshot when more than 500 are missing. A heartbeat reveals a lost last packet. | `feed/FeedPublisher`, `feed/FeedHandler.onPacket`, `feed/MarketBook` | `FeedHandlerTest` |

```
 curl ──► ExchangeController ──► Sequencer ──► ReplicatedLog (A, B, C copies)
          (checks one message)       │
                                     └──► MatchingEngine (one VLQR book) ──► outputs ──► response lines
 GET /replay: the log through a fresh engine, compared with the outputs that were sent

 tests only:  Sequencer ─► EngineLoop (spinning leader, term 7) ─► held until 2 of 3 ─► Outputs ─► OutputReader
              Standby (same committed inputs) ─► promote(term 8) ─► EngineLoop
              MatchingEngine ─► FeedPublisher ─► lines A and B (lossy) ─► FeedHandler ◄─ retransmission / snapshot
```

The engine core (everything except `Exchange`, `ExchangeController` and `ExchangeApplication`) has no Spring and no I/O.

## Run it

```bash
docker compose up --build -d        # the app on :8080
```

Tests (unit tests, then the HTTP test against the running app), all inside Docker; no database or broker is needed:

```bash
docker run --rm -v "$PWD":/w -w /w -v sd-m2:/root/.m2 \
  eclipse-temurin:25.0.5.1_2-jdk-noble ./mvnw -B verify
```

## Try this

Prices are integer ticks of €0.01: `4129` is 41.29. `tif` is `DAY` (the default), `IOC` or `FOK`. Each response lists the engine's outputs for that one input.

1. **Build the book from article 349.** Six resting orders:

   ```bash
   o() { curl -s -X POST localhost:8080/orders -H 'Content-Type: application/json' -d "$1"; echo; }
   o '{"member":"TIDE","side":"SELL","qty":300,"price":4128}'
   o '{"member":"TIDE","side":"BUY","qty":400,"price":4125}'
   o '{"member":"NGPF","side":"SELL","qty":200,"price":4130}'
   o '{"member":"LARK","side":"BUY","qty":150,"price":4126}'
   o '{"member":"MERI","side":"SELL","qty":100,"price":4128}'
   o '{"member":"TIDE","side":"SELL","qty":100,"price":4129}'
   curl -s localhost:8080/book
   ```

   MERI's order 5 queues behind TIDE's order 1 at 41.28 because it arrived later:

   ```
   {"asks":[{"price":4128,"qty":400,"orders":[1,5]},{"price":4129,"qty":100,"orders":[6]},{"price":4130,"qty":200,"orders":[3]}],
    "bids":[{"price":4126,"qty":150,"orders":[4]},{"price":4125,"qty":400,"orders":[2]}]}
   ```

2. **An aggressive order sweeps the book.** LARK buys 550 up to 41.29:

   ```bash
   o '{"member":"LARK","side":"BUY","qty":550,"price":4129}'
   # {"inputSeq":7,"events":["trade 1: 300 @ 41.28  buy #7 LARK  sell #1 TIDE",
   #   "trade 2: 100 @ 41.28  buy #7 LARK  sell #5 MERI","trade 3: 100 @ 41.29  buy #7 LARK  sell #6 TIDE",
   #   "order 7 rests: 50 @ 41.29"]}
   ```

   Oldest first at the best price, each trade at the resting order's price, the rest joins the bids.

3. **The replace rule decides who trades.** Shrink order 2 (keeps its place), let MERI queue behind it, grow order 2 (goes to the back), then sell into the bids:

   ```bash
   curl -s -X PUT localhost:8080/orders/2 -H 'Content-Type: application/json' -d '{"qty":250,"price":4125}'; echo
   o '{"member":"MERI","side":"BUY","qty":200,"price":4125}'
   curl -s -X PUT localhost:8080/orders/2 -H 'Content-Type: application/json' -d '{"qty":600,"price":4125}'; echo
   o '{"member":"NGPF","side":"SELL","qty":700,"price":4100,"tif":"IOC"}'
   # ... "trade 6: 200 @ 41.25  buy #8 MERI  sell #9 NGPF","trade 7: 300 @ 41.25  buy #2 TIDE  sell #9 NGPF"
   ```

   MERI trades before TIDE at 41.25. Then `FOK` and `IOC` and a late cancel:

   ```bash
   o '{"member":"LARK","side":"BUY","qty":300,"price":4130,"tif":"FOK"}'   # order 10 killed: FOK for 300, only 200 available
   o '{"member":"LARK","side":"BUY","qty":300,"price":4130,"tif":"IOC"}'   # trade 8: 200 @ 41.30 ..., order 11 remainder 100 cancelled (IOC)
   curl -s -X DELETE localhost:8080/orders/7; echo                          # cancel 7 rejected: not in the order book
   ```

   These are the outputs of article 349's Python runnable, line for line (`MatchingEngineTest` checks all 23 and their digest, `d43a79f41209`).

4. **Replay the input log.**

   ```bash
   curl -s localhost:8080/replay
   # {"inputs":14,"outputs":22,"liveHash":"af266d8083b8","replayHash":"af266d8083b8","identical":true}
   ```

   A fresh engine fed the logged inputs produces exactly the outputs that were sent. Your hashes will differ from these (they include the sequencer's time stamps), but the two always match.

5. **Bad input never gets a sequence number.** `{"member":"LARK","side":"BUY","qty":0,"price":4129}` gives `400` with a problem-details body (`"qty must be a positive integer"`), and the next accepted order still gets the next sequence number: TIDE's `{"member":"TIDE","side":"SELL","qty":400,"price":4131}` is `"inputSeq":15`, `order 12 rests: 400 @ 41.31`.

The failover and the feed need lost packets, a dying leader and a spinning thread, so the tests show them:

- `MatchingEngineTest`: the article's 15 messages give the article's 23 output lines and digest, and the book ends as asks 41.31 [12], bids 41.25 [2] (300); the article's try-it (order 9 as a DAY order for 1,200) empties the bids, rests 200 at 41.00, and the FOK order 10 then fills 200 at 41.00 and 100 at 41.30.
- `ReplayTest`: sequence numbers 1, 2, 3… with the clock's time stamps, and every output carries its input's time; 20,000 random messages (limit, IOC, FOK, cancels, replaces) replayed from another copy of the log give identical outputs and an identical book; moving MERI's order first makes MERI sell first and changes the hash.
- `FailoverTest`: with B and C down, the leader matches order 7 but sends nothing until B is back; the leader dies after sending the first of three outputs of one input (around input 3,000 of 5,000), the standby agrees with all that was sent, leads term 8 from the next output number, and the readers' stream equals a run without failure (no gap, no duplicate); the old leader's late output under term 7 is dropped; a standby that stamped its own times disagrees and `promote` refuses.
- `FeedHandlerTest`: a packet lost on both lines is requested once, and the cancel after it waits in the buffer until the answer arrives; a heartbeat reveals a lost last packet; 20,000 inputs over two lossy lines (1% each, a 400-packet outage on A with a 50-packet burst on B inside it) plus a 900-message stall end with the handler's book equal to the exchange's, after retransmissions and exactly one snapshot recovery.
- `ExchangeApiIT`: the same 15 messages over HTTP, the final book, and `/replay` identical.

Clean up: `docker compose down -v && docker rmi exchange:1.0.0`.

## What production adds

The articles cover each of these; they are left out because they don't change the concepts above:

- **Gateways with FIX or binary sessions**, session sequence numbers and client order IDs as idempotency keys; **risk engines** per member with credit limits and a kill switch (article 350). Here a REST controller checks one message and there is no risk step.
- **Market orders with price collars, self-trade prevention, halts, mass cancels and the sequenced close** (articles 349 and 350). The engine takes limit orders with DAY, IOC and FOK.
- **Many symbols per partition and eight partitions.** Here: one partition, one book.
- **A real Raft group** (for example Aeron Cluster) on three machines, a durable log on disk and in object storage, snapshots every 15 minutes, and engines that apply committed inputs continuously (article 351). Here the three copies live in one process, the log is in memory (a restart of the app starts an empty day), and the standby applies the log when it is promoted.
- **Microsecond plumbing:** shared-memory ring buffers, kernel bypass, pinned cores, no allocation on the hot path (article 351). The demo app runs the engine on the caller's thread instead of a spinning one, so it doesn't burn a core.
- **Multicast on two networks**, a retransmission server with request limits and timeouts, a snapshot channel that cycles, and Level 2 and 1 feeds (article 350). Here the lines are method calls, retransmission answers arrive on the next step, and the snapshot is the publisher's current book.
- **The reporter** loading trades into PostgreSQL for clearing and regulators (article 350's SQL runnable shows it).
