package com.example.chat;

import java.util.List;
import org.springframework.stereotype.Component;

/** Does, for every member of a stored message's conversation, what article 300's deep dive 3 lists. */
@Component
public class FanOutWorker {
    private final Members members;
    private final MemberState memberState;
    private final DeviceRegistry registry;
    private final Gateways gateways;
    private final PushPolicy pushPolicy;
    private final Notifications notifications;

    FanOutWorker(Members members, MemberState memberState, DeviceRegistry registry, Gateways gateways,
                 PushPolicy pushPolicy, Notifications notifications) {
        this.members = members;
        this.memberState = memberState;
        this.registry = registry;
        this.gateways = gateways;
        this.pushPolicy = pushPolicy;
        this.notifications = notifications;
    }

    public void onMessageStored(MessageStored e) {
        for (Member m : members.of(e.conversationId())) {
            // Member state first, registry second: a device that registers after the lookup below
            // syncs after this commit, so its sync sees the message (register-then-sync, article 298).
            memberState.advance(m.userId(), e.conversationId(), e.seq());
            List<DeviceRoute> live = registry.devices(m.userId());            // gateway + connection epoch
            live.stream().filter(d -> !d.deviceId().equals(e.senderDevice()))  // the sender has its accepted
                .forEach(d -> gateways.deliver(d, e));                         // its other devices get an echo
            if (live.isEmpty() && pushPolicy.shouldPush(m, e)) notifications.request(PushRequest.of(m, e));
        }
    }
}
