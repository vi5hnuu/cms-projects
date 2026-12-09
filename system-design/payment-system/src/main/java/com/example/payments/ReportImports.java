package com.example.payments;

import java.time.Clock;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Stores the PSP's reports as received, keyed by the PSP's report ID: the same report twice is a no-op. */
@Repository
public class ReportImports {
    private final JdbcClient db;
    private final Clock clock;

    public ReportImports(JdbcClient db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    @Transactional
    public boolean store(SettlementReport report) {
        int inserted = db.sql("INSERT INTO psp_report VALUES (?, ?, ?) ON CONFLICT DO NOTHING")
                .params(report.reportId(), report.day(), clock.instant().atOffset(ZoneOffset.UTC)).update();
        if (inserted == 0) return false;
        int lineNo = 0;
        for (SettlementReport.Line l : report.lines()) {
            db.sql("INSERT INTO psp_report_line VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(report.reportId(), ++lineNo, l.reference(), l.pspRef(), l.type(), l.gross(), l.fee(),
                            l.currency(), l.createdAt().atOffset(ZoneOffset.UTC)).update();
        }
        return true;
    }
}
