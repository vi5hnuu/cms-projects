package com.example.notify;

import java.util.Optional;

/** One outside service: APNs, FCM, the SMS provider, the email service. */
public interface Provider {
    SendResult send(Delivery d, Rendered msg);

    /** Did a message with this delivery ID reach you? SMS and email APIs can answer; APNs and FCM can't. */
    Optional<String> lookup(long deliveryId);
}
