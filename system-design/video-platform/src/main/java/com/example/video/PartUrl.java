package com.example.video;

/** A pre-signed PUT for one part: whoever holds it can upload exactly that part, for an hour. */
public record PartUrl(int part, String url) {}
