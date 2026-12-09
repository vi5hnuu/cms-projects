package com.example.video;

/** A packaged rung: what the master playlist lists. {@code version} is the folder that holds its files. */
public record Rendition(String rung, int width, int height, int kbit, int bandwidth, String codecs, int version) {}
