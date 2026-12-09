package com.example.video;

/** A piece of the original, encoded as its own task. Starts on the 4-second segment grid. */
public record Chunk(int index, double start, double length) {}
