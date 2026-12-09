package com.example.collab;

import tools.jackson.databind.JsonNode;

/** An update frame from a client: its client update ID (reused on every resend) and the CRDT update. */
public record ClientUpdate(String cid, JsonNode body) {}
