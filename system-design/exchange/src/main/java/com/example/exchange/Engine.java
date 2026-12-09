package com.example.exchange;

/** Whatever consumes the sequencer's output: the matching engine itself, or the loop that runs it on its own thread. */
public interface Engine {
    void onMessage(SequencedMessage m);
}
