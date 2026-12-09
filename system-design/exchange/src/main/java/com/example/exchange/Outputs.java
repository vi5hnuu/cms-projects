package com.example.exchange;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** The output stream: every published record goes to every reader (gateways, market data, reporter). */
public class Outputs {
    private final List<OutputReader> readers = new CopyOnWriteArrayList<>();

    public void subscribe(OutputReader reader) {
        readers.add(reader);
    }

    public void publish(Event e, long term) {
        for (OutputReader r : readers) r.onOutput(e, term);
    }
}
