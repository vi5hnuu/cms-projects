package com.example.exchange;

/** One record of a partition's input log: the message plus its gap-free sequence number and the sequencer's time stamp. */
public record SequencedMessage(int partition, long sequence, long timestampNanos, InboundMessage body) {}
