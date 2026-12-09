package com.example.adclicks;

import com.example.adclicks.Click.Outcome;
import java.util.function.Consumer;
import org.apache.kafka.streams.processor.api.FixedKeyProcessor;
import org.apache.kafka.streams.processor.api.FixedKeyProcessorContext;
import org.apache.kafka.streams.processor.api.FixedKeyRecord;
import org.apache.kafka.streams.state.KeyValueStore;

/**
 * The classify step, keyed by impression ID: drops resent copies (same click ID) and allows one billable
 * click per impression, the one with the earliest (event time, click ID). The daily recount runs the
 * same {@link #classify} code over the archive.
 */
public class Classifier implements FixedKeyProcessor<String, Click, Click> {
    public static final String STORE = "billed-impressions";

    private FixedKeyProcessorContext<String, Click> context;
    private KeyValueStore<String, Seen> billedImpressions;

    static Decision decide(Seen seen, Click c) {
        if (seen.has(c.clickId())) return Decision.DROP;          // the same click again: resent copy
        if (!c.valid()) return Decision.KEEP_INVALID;             // bad token, expired, GIVT
        Click billed = seen.billed();
        if (billed == null) return Decision.BILL;                 // first valid click of the impression
        if (c.orderKey().compareTo(billed.orderKey()) < 0)        // (event time, click ID)
            return Decision.SWAP;                                 // earlier click arrived late:
                                                                  // bill it, the old one becomes a duplicate
        return Decision.DUPLICATE;
    }

    /** Applies {@link #decide} to one click: emits the classified click(s) and returns the impression's new state. */
    static Seen classify(Seen seen, Click c, Consumer<Click> out) {
        return switch (decide(seen, c)) {
            case DROP -> seen;
            case KEEP_INVALID -> {
                out.accept(c.as(Outcome.INVALID, c.invalidReason()));
                yield seen.with(c, seen.billed());
            }
            case BILL -> {
                out.accept(c.as(Outcome.BILLED, null));
                yield seen.with(c, c);
            }
            case SWAP -> {
                out.accept(c.as(Outcome.BILLED, null));
                out.accept(seen.billed().as(Outcome.MOVED_TO_INVALID, "duplicate"));  // corrects the old click's minute
                yield seen.with(c, c);
            }
            case DUPLICATE -> {
                out.accept(c.as(Outcome.INVALID, "duplicate"));
                yield seen.with(c, seen.billed());
            }
        };
    }

    @Override
    public void init(FixedKeyProcessorContext<String, Click> context) {
        this.context = context;
        this.billedImpressions = context.getStateStore(STORE);
    }

    @Override
    public void process(FixedKeyRecord<String, Click> record) {
        Seen seen = billedImpressions.get(record.key());
        if (seen == null) seen = Seen.NONE;
        // Each output carries its own click's event time, so a swap's correction lands in the old click's minute.
        Seen next = classify(seen, record.value(),
                c -> context.forward(record.withValue(c).withTimestamp(c.eventTime().toEpochMilli())));
        if (next != seen) billedImpressions.put(record.key(), next);
    }
}
