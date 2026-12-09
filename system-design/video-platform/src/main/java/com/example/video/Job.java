package com.example.video;

/** A claimed job. {@code attempt} is the fencing token: only the holder of the latest attempt can finish it. */
public record Job(long id, String videoId, String name, int attempt) {}
