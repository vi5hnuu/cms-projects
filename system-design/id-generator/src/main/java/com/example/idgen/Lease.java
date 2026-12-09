package com.example.idgen;

/**
 * A node number this process holds, as the lease store last confirmed it.
 *
 * @param notBeforeMs       first millisecond (since the ID epoch) this holder may put in an ID:
 *                          every earlier holder's last-used or deadline millisecond + 1
 * @param wallDeadlineMs    the deadline the store confirmed: our clock when we sent the request + 50 s
 * @param monoDeadlineNanos the same 50 s counted on the monotonic clock (System.nanoTime)
 */
public record Lease(int region, int node, long generation, long notBeforeMs,
                    long wallDeadlineMs, long monoDeadlineNanos) {

    /** "No lease": its deadline has always passed, so the generator refuses. */
    public static final Lease NONE = new Lease(0, 0, 0, 0, -1, 0);

    public int worker() {
        return IdLayout.worker(region, node);
    }

    /** Last millisecond this holder may use; -1 (always passed) once the monotonic count runs out. */
    public long deadlineMs() {
        return System.nanoTime() - monoDeadlineNanos < 0 ? wallDeadlineMs : -1;
    }

    Lease renewed(long wallDeadlineMs, long monoDeadlineNanos) {
        return new Lease(region, node, generation, notBeforeMs, wallDeadlineMs, monoDeadlineNanos);
    }
}
