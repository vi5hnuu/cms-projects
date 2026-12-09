package com.example.payments;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Reads the checkouts the order service owns (here: two tables seeded by V4 and by the tests). */
@Repository
public class Checkouts {
    public record Item(String orderId, long sellerId, long amountMinor) { }

    public record Checkout(String checkoutId, long buyerId, String currency, List<Item> items) {
        long total() {
            return items.stream().mapToLong(Item::amountMinor).sum();
        }
    }

    private final JdbcClient db;

    public Checkouts(JdbcClient db) {
        this.db = db;
    }

    public Optional<Checkout> find(String checkoutId) {
        record Head(long buyerId, String currency) { }
        return db.sql("SELECT buyer_id, currency FROM checkout WHERE checkout_id = ?").param(checkoutId)
                .query(Head.class).optional()
                .map(h -> new Checkout(checkoutId, h.buyerId(), h.currency(), db.sql("""
                        SELECT order_id, seller_id, amount_minor FROM checkout_item
                        WHERE checkout_id = ? ORDER BY order_id""").param(checkoutId).query(Item.class).list()));
    }
}
