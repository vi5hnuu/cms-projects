package com.example.video;

/**
 * One rung of the H.264 ladder. {@code version} is the media version that first publishes it: low rungs
 * go into version 1 (watchable soon), higher ones into version 2.
 */
public record Rung(String name, int height, int kbit, int version) {}
