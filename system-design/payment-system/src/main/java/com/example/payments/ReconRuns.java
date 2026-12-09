package com.example.payments;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Records each day's run and its breaks; re-running a day replaces that day's list (the 09:00 report reads it). */
@Repository
public class ReconRuns {
    private final JdbcClient db;
    private final Clock clock;

    public ReconRuns(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    @Transactional
    public void complete(LocalDate day, List<Break> breaks) {
        db.sql("""
                INSERT INTO recon_run VALUES (?, ?, ?)
                ON CONFLICT (day) DO UPDATE SET completed_at = excluded.completed_at, breaks = excluded.breaks""")
                .params(day, clock.instant().atOffset(ZoneOffset.UTC), breaks.size()).update();
        db.sql("DELETE FROM recon_break WHERE day = ?").param(day).update();
        for (Break b : breaks) {
            db.sql("INSERT INTO recon_break VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(day, b.reference(), b.kind().wire(), b.kind().bin, b.ourGross(), b.pspGross(),
                            b.ourFee(), b.pspFee()).update();
        }
    }
}
