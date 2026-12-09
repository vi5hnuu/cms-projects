package com.example.payments;

import java.util.Locale;

/** One difference between our ledger and the PSP's report for a payment (article 345). */
public record Break(Kind kind, String reference, String pspRef, String currency, Long ourGross, Long pspGross,
                   Long ourFee, Long pspFee) {

    /** What went wrong, and which of the four bins it lands in. */
    public enum Kind {
        MISSING_IN_LEDGER("auto"),    // the PSP charged, we have nothing: ask the PSP, apply its answer
        MISSING_AT_PSP("unknown"),    // we posted a capture the PSP never made: investigate
        AMOUNT_DIFFERS("person"),     // same payment, different gross: finance decides
        FEE_DIFFERS("auto"),          // our fee estimate was off: post a fee_adjustment
        TIMING("timing");             // both sides have it, on different days: clears itself

        public final String bin;

        Kind(String bin) {
            this.bin = bin;
        }

        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
}
