package com.example.payments;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** The PSP's itemized report for one day, one line per charge with the fee the PSP actually took. */
public record SettlementReport(String reportId, LocalDate day, List<Line> lines) {
    public record Line(String reference, String pspRef, String type, long gross, long fee, String currency,
                       Instant createdAt) { }

    static final String HEADER = "report_id,reference,psp_ref,type,gross,fee,currency,created_at";

    /** Parses the CSV the PSP serves: a header line, then one line per balance movement. */
    public static SettlementReport parse(LocalDate day, String csv) {
        List<String[]> rows = csv.lines().skip(1).filter(l -> !l.isBlank()).map(l -> l.split(",")).toList();
        String reportId = "rpt_" + day;                       // the PSP's name for an empty day's report
        if (!rows.isEmpty()) reportId = rows.getFirst()[0];
        List<Line> lines = rows.stream().map(r -> new Line(r[1], r[2], r[3], Long.parseLong(r[4]),
                Long.parseLong(r[5]), r[6], Instant.parse(r[7]))).toList();
        return new SettlementReport(reportId, day, lines);
    }
}
