package com.example.collab;

import tools.jackson.databind.node.ObjectNode;

/** Where a participant's frames go: their WebSocket, or a list in the tests. */
public interface Transport {
    void deliver(ObjectNode frame);

    /** Closes the connection; the client reconnects, joins with have_seq and resends its outbox. */
    void close(String reason);
}
