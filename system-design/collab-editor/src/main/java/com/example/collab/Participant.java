package com.example.collab;

import java.util.Set;

/** One connection's membership in one document. Its role and client IDs are fixed when it joins. */
public final class Participant {
    private final String doc;
    private final String user;      // production: from the socket ticket; here the join frame names it
    private final String clientId;  // the CRDT client ID this connection creates characters under
    private final Transport transport;
    private volatile DocumentSession session;
    private Role role;

    public Participant(String doc, String user, String clientId, Transport transport) {
        this.doc = doc;
        this.user = user;
        this.clientId = clientId;
        this.transport = transport;
    }

    public String doc() { return doc; }
    public String user() { return user; }
    public Role role() { return role; }
    public Set<String> clientIds() { return Set.of(clientId); }
    DocumentSession session() { return session; }

    void attach(DocumentSession session) { this.session = session; }
    void joined(Role role) { this.role = role; }

    public void send(Frame frame) {
        transport.deliver(frame.toJson(doc));
    }

    void close(String reason) {
        transport.close(reason);
    }
}
