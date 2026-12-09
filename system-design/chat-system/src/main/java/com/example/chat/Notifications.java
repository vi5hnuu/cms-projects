package com.example.chat;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Stand-in for the notification system (articles 292-294): records and logs each push request. */
@Component
public class Notifications {
    private static final Logger log = LoggerFactory.getLogger(Notifications.class);
    private final List<PushRequest> requested = new CopyOnWriteArrayList<>();

    public void request(PushRequest push) {
        requested.add(push);
        log.info("push requested: user={} conv={} seq={}", push.userId(), push.conversationId(), push.seq());
    }

    public List<PushRequest> requested() {
        return List.copyOf(requested);
    }
}
