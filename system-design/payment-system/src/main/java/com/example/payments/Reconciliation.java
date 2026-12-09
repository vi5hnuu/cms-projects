package com.example.payments;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The daily reconciliation job (article 345): our ledger against the PSP's settlement report.
 * The article's other two comparisons (PSP payouts and our bank account against the bank statement)
 * are left out: this project has no payouts and no bank.
 */
@Component
public class Reconciliation {
    private final Clock clock;
    private final PspAdapter psp;
    private final ReportImports imports;
    private final Matcher matcher;
    private final BreakResolver resolver;
    private final ReconRuns runs;

    public Reconciliation(Clock clock, PspAdapter psp, ReportImports imports, Matcher matcher,
                          BreakResolver resolver, ReconRuns runs) {
        this.clock = clock;
        this.psp = psp;
        this.imports = imports;
        this.matcher = matcher;
        this.resolver = resolver;
        this.runs = runs;
    }

    @Scheduled(cron = "0 0 6 * * *", zone = "UTC")              // reports for day D are ready early on D+1
    void reconcile() {
        LocalDate day = LocalDate.now(clock).minusDays(1);        // the clock is UTC
        imports.store(psp.downloadSettlementReport(day));         // kept as received; same report twice = no-op
        List<Break> breaks = matcher.match(day);                  // the ledger-vs-PSP join, one break per row
        breaks.forEach(resolver::resolve);                        // auto-fix with a new posting, or leave it queued
        runs.complete(day, breaks);                               // the 09:00 report reads this
    }
}
