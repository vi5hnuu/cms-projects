package com.example.exchange;

/** The leader's election term (Raft's number). Every output carries it, so readers can ignore a deposed leader. */
public record Role(long term) {}
