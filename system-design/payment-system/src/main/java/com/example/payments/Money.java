package com.example.payments;

/** Money is a {@code long} count of the currency's minor unit (article 344); no floats anywhere. */
public final class Money {
    private Money() {
    }

    /** A percentage in basis points (1,000 = 10%), rounded half up, in integer arithmetic. */
    public static long pct(long amountMinor, long basisPoints) {
        return (amountMinor * basisPoints + 5_000) / 10_000;
    }

    /** The marketplace's commission: 10% of each order. */
    public static long commission(long amountMinor) {
        return pct(amountMinor, 1_000);
    }

    /** The PSP fee we expect from the price list, 1.4% + 0.25; the PSP's report has the final one (345). */
    public static long estimatedPspFee(long amountMinor) {
        return pct(amountMinor, 140) + 25;
    }
}
