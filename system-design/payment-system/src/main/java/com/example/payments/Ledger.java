package com.example.payments;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Posts to the double-entry ledger through the database's {@code post()} function (V2__ledger.sql).
 * Call it inside a transaction: the balance check runs at that transaction's COMMIT.
 */
@Repository
public class Ledger {
    private final JdbcClient db;
    private final Clock clock;
    private final JsonMapper json;

    public Ledger(JdbcClient db, Clock clock, JsonMapper json) {
        this.db = db;
        this.clock = clock;
        this.json = json;
    }

    public void post(List<Posting> postings) {
        postings.forEach(this::post);
    }

    /** The new transaction's ID, or empty if (kind, ref) was already posted. */
    public Optional<Long> post(Posting p) {
        for (Posting.Entry e : p.entries()) {
            db.sql("INSERT INTO account VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                    .params(e.accountId(), kindOf(e.accountId()), p.currency()).update();
        }
        String entries = json.writeValueAsString(p.entries().stream()
                .map(e -> List.of(e.accountId(), e.amount())).toList());
        List<Long> txn = db.sql("SELECT post(?, ?, ?, ?::jsonb, ?)")
                .params(p.kind(), p.ref(), p.currency(), entries, clock.instant().atOffset(ZoneOffset.UTC))
                .query((rs, i) -> rs.getObject(1, Long.class)).list();
        return Optional.ofNullable(txn.getFirst());
    }

    static String kindOf(String accountId) {
        return switch (accountId) {
            case "psp_balance" -> "asset";
            case "commission" -> "revenue";
            case "psp_fees" -> "expense";
            default -> {
                if (accountId.startsWith("seller:")) yield "liability";
                throw new IllegalArgumentException("unknown account " + accountId);
            }
        };
    }
}
