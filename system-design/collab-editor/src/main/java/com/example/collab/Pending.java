package com.example.collab;

/** An accepted update waiting for the next append: who sent it, its client update ID, the update. */
public record Pending(Participant sender, String cid, CrdtUpdate update) {}
