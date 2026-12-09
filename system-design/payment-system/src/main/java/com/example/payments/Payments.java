package com.example.payments;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The payment and payment_order tables. Every status change is a compare-and-set. */
@Repository
public class Payments {
    private final JdbcClient db;
    private final Clock clock;

    public Payments(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    /**
     * Inserts the payment and its orders unless (buyer, key) or the checkout already has one.
     * A concurrent request with the same key waits on the unique index, then finds it taken.
     */
    public boolean insert(Payment p, String idemKey) {
        int inserted = db.sql("""
                INSERT INTO payment (payment_id, buyer_id, checkout_id, idem_key, request_hash, amount_minor,
                                     currency, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING""")
                .params(p.paymentId(), p.buyerId(), p.checkoutId(), idemKey, p.requestHash(), p.amountMinor(),
                        p.currency(), now(), now())
                .update();
        if (inserted == 0) return false;
        for (PaymentOrder o : p.orders()) {
            db.sql("INSERT INTO payment_order VALUES (?, ?, ?, ?, ?, ?)")
                    .params(o.orderId(), p.paymentId(), p.currency(), o.sellerId(), o.amountMinor(), o.feeMinor())
                    .update();
        }
        return true;
    }

    public Optional<Payment> find(String paymentId) {
        return db.sql("SELECT * FROM payment WHERE payment_id = ?").param(paymentId)
                .query(this::row).optional().map(this::withOrders);
    }

    public Optional<Payment> findByKey(long buyerId, String idemKey) {
        return db.sql("SELECT * FROM payment WHERE buyer_id = ? AND idem_key = ?").params(buyerId, idemKey)
                .query(this::row).optional().map(this::withOrders);
    }

    public Optional<String> paymentIdForCheckout(String checkoutId) {
        return db.sql("SELECT payment_id FROM payment WHERE checkout_id = ?").param(checkoutId)
                .query(String.class).optional();
    }

    /**
     * Records the PSP's reference. Moves created -> requires_payment_method; if a webhook already moved the
     * payment on (it can arrive before our create call returns), only the reference is stored.
     */
    public void registered(String paymentId, String pspRef, String clientSecret) {
        db.sql("""
                UPDATE payment SET psp_ref = ?, client_secret = ?, updated_at = ?,
                       status = CASE WHEN status = 'created' THEN 'requires_payment_method' ELSE status END
                WHERE payment_id = ? AND psp_ref IS NULL""")
                .params(pspRef, clientSecret, now(), paymentId).update();
    }

    /**
     * Compare-and-set: moves the payment to {@code next} only from a status allowed to reach it.
     * Empty when nothing changed (a stale, repeated or out-of-order event, or an unknown payment).
     */
    public Optional<Payment> transition(String paymentId, PaymentStatus next) {
        Set<PaymentStatus> from = next.allowedFrom();
        if (from.isEmpty()) return Optional.empty();
        List<Object> params = new ArrayList<>(List.of(next.wire(), now(), paymentId));
        from.forEach(s -> params.add(s.wire()));
        int changed = db.sql("UPDATE payment SET status = ?, updated_at = ? WHERE payment_id = ? AND status IN ("
                        + String.join(", ", Collections.nCopies(from.size(), "?")) + ")")
                .params(params).update();
        return changed == 1 ? find(paymentId) : Optional.empty();
    }

    private Payment row(ResultSet rs, int i) throws SQLException {
        return new Payment(rs.getString("payment_id"), rs.getLong("buyer_id"), rs.getString("checkout_id"),
                rs.getString("request_hash"), rs.getLong("amount_minor"), rs.getString("currency"),
                PaymentStatus.fromWire(rs.getString("status")), rs.getString("psp_ref"),
                rs.getString("client_secret"), List.of());
    }

    private Payment withOrders(Payment p) {
        List<PaymentOrder> orders = db.sql("""
                SELECT order_id, seller_id, amount_minor, fee_minor FROM payment_order
                WHERE payment_id = ? ORDER BY order_id""")
                .param(p.paymentId()).query(PaymentOrder.class).list();
        return new Payment(p.paymentId(), p.buyerId(), p.checkoutId(), p.requestHash(), p.amountMinor(),
                p.currency(), p.status(), p.pspRef(), p.clientSecret(), orders);
    }

    private OffsetDateTime now() {
        return clock.instant().atOffset(ZoneOffset.UTC);
    }
}
