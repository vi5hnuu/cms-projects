package com.example.chat;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Catch-up after a sync: GET /v1/conversations/{id}/messages?after_seq=41&limit=100 (keyset by seq). */
@RestController
class MessageController {
    private final Messages messages;

    MessageController(Messages messages) {
        this.messages = messages;
    }

    @GetMapping("/v1/conversations/{id}/messages")
    List<MessageStored> after(@PathVariable String id, @RequestParam(name = "after_seq", defaultValue = "0") long afterSeq,
                              @RequestParam(defaultValue = "100") int limit) {
        return messages.after(id, afterSeq, Math.clamp(limit, 1, 100));
    }
}
