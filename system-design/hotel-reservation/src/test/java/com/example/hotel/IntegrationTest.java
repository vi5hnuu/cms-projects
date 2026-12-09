package com.example.hotel;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

/**
 * Base of every integration test: identical annotations, so Spring caches one context and one PostgreSQL
 * container for all of them. Each test creates its own hotel, so tests never share inventory rows.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(Containers.class)
@ActiveProfiles("test")
abstract class IntegrationTest {
    static final Instant START = Instant.parse("2027-02-02T10:16:10Z");
    static final LocalDate MAR_12 = LocalDate.parse("2027-03-12");
    static final LocalDate MAR_13 = LocalDate.parse("2027-03-13");
    static final LocalDate MAR_14 = LocalDate.parse("2027-03-14");
    static final LocalDate MAR_15 = LocalDate.parse("2027-03-15");
    static final LocalDate MAR_16 = LocalDate.parse("2027-03-16");
    private static final AtomicLong HOTELS = new AtomicLong(9000);

    @Autowired TestClock clock;
    @Autowired JdbcClient db;
    @Autowired BookingService booking;
    @Autowired ConfirmService confirm;
    @Autowired Reservations reservations;
    @Autowired PaymentReconciler reconciler;
    @Autowired FakePaymentProvider provider;

    @BeforeEach
    void resetClock() {
        clock.set(START);
    }

    /** A new hotel with one room type for nights [from, to), each at the given counters, priced 100.00 a night. */
    long newHotel(LocalDate from, LocalDate to, int rooms, int overbook, int reserved) {
        long hotel = HOTELS.incrementAndGet();
        db.sql("""
                INSERT INTO inventory (hotel_id, room_type, night, rooms, overbook, reserved)
                SELECT ?, 'STD-QUEEN', d::date, ?, ?, ? FROM generate_series(?::date, ?::date - 1, interval '1 day') d""")
                .params(hotel, rooms, overbook, reserved, from, to).update();
        db.sql("""
                INSERT INTO nightly_rate (hotel_id, room_type, night, amount_minor, currency)
                SELECT hotel_id, room_type, night, 10000, 'EUR' FROM inventory WHERE hotel_id = ?""")
                .param(hotel).update();
        return hotel;
    }

    void setReserved(long hotel, LocalDate night, int reserved) {
        db.sql("UPDATE inventory SET reserved = ? WHERE hotel_id = ? AND night = ?")
                .params(reserved, hotel, night).update();
    }

    int reserved(long hotel, LocalDate night) {
        return db.sql("SELECT reserved FROM inventory WHERE hotel_id = ? AND night = ?")
                .params(hotel, night).query(Integer.class).single();
    }

    String status(String reservationId) {
        return reservations.find(reservationId).orElseThrow().status();
    }

    int outboxEvents(String reservationId, String type) {
        return db.sql("SELECT count(*) FROM outbox WHERE aggregate_id = ? AND event_type = ?")
                .params(reservationId, type).query(Integer.class).single();
    }

    static HoldRequest stay(long hotel, LocalDate checkIn, LocalDate checkOut) {
        return new HoldRequest(hotel, "STD-QUEEN", checkIn, checkOut, 1);
    }

    static String newKey() {
        return UUID.randomUUID().toString();
    }

    Hold hold(long hotel, LocalDate checkIn, LocalDate checkOut) {
        return booking.hold("customer:1", newKey(), stay(hotel, checkIn, checkOut));
    }

    /** Runs the tasks on virtual threads released at the same instant; returns each task's result or error. */
    static <T> List<Result<T>> concurrently(List<Callable<T>> tasks) throws InterruptedException {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) futures.add(pool.submit(() -> {
                start.await();
                return task.call();
            }));
            start.countDown();
            List<Result<T>> results = new ArrayList<>();
            for (Future<T> f : futures) {
                try {
                    results.add(new Result<>(f.get(), null));
                } catch (ExecutionException e) {
                    results.add(new Result<>(null, e.getCause()));
                }
            }
            return results;
        }
    }

    record Result<T>(T value, Throwable error) {
        boolean ok() {
            return error == null;
        }
    }
}
