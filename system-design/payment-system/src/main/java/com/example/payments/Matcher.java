package com.example.payments;

import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Compares our ledger's psp_balance entries with the PSP's report lines, joined on our payment ID
 * (article 345). Rows are kept when EITHER side falls on the day, so a payment captured at 23:59:58
 * and posted at 00:00:03 is one timing break, not a "missing" break today and its opposite tomorrow.
 */
@Component
public class Matcher {
    private final JdbcClient db;

    public Matcher(JdbcClient db) {
        this.db = db;
    }

    public List<Break> match(LocalDate day) {
        return db.sql("""
                WITH ours AS (
                  SELECT t.ref, e.currency,
                         sum(e.amount) FILTER (WHERE t.kind = 'capture')::bigint AS gross,
                         -coalesce(sum(e.amount) FILTER (WHERE t.kind IN ('psp_fee', 'fee_adjustment')), 0)::bigint AS fee,
                         min(t.posted_at) FILTER (WHERE t.kind = 'capture') AS at
                  FROM ledger_txn t JOIN ledger_entry e USING (txn_id)
                  WHERE e.account_id = 'psp_balance' AND t.kind IN ('capture', 'psp_fee', 'fee_adjustment')
                  GROUP BY t.ref, e.currency),
                theirs AS (SELECT reference AS ref, psp_ref, currency, gross, fee, created_at AS at
                           FROM psp_report_line WHERE type = 'charge')
                SELECT coalesce(t.ref, o.ref) AS reference, t.psp_ref, coalesce(t.currency, o.currency) AS currency,
                       o.gross AS our_gross, t.gross AS psp_gross, o.fee AS our_fee, t.fee AS psp_fee,
                       CASE WHEN o.ref IS NULL THEN 'MISSING_IN_LEDGER'
                            WHEN t.ref IS NULL THEN 'MISSING_AT_PSP'
                            WHEN t.gross <> o.gross THEN 'AMOUNT_DIFFERS'
                            WHEN t.fee <> o.fee THEN 'FEE_DIFFERS'
                            WHEN (t.at AT TIME ZONE 'UTC')::date <> (o.at AT TIME ZONE 'UTC')::date THEN 'TIMING'
                       END AS kind
                FROM theirs t FULL JOIN ours o ON t.ref = o.ref
                WHERE CAST(? AS date) IN ((t.at AT TIME ZONE 'UTC')::date, (o.at AT TIME ZONE 'UTC')::date)
                ORDER BY reference""")
                .param(day)
                .query((rs, i) -> rs.getString("kind") == null ? null : new Break(
                        Break.Kind.valueOf(rs.getString("kind")), rs.getString("reference"), rs.getString("psp_ref"),
                        rs.getString("currency"), rs.getObject("our_gross", Long.class),
                        rs.getObject("psp_gross", Long.class), rs.getObject("our_fee", Long.class),
                        rs.getObject("psp_fee", Long.class)))
                .list().stream().filter(b -> b != null).toList();        // matched rows are not breaks
    }
}
