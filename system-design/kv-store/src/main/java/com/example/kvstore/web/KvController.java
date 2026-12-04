package com.example.kvstore.web;

import com.example.kvstore.node.KvNode;
import com.example.kvstore.node.PutCommand;
import com.example.kvstore.node.PutResult;
import com.example.kvstore.node.ReadResult;
import com.example.kvstore.node.ReadTimeout;
import com.example.kvstore.node.Unavailable;
import com.example.kvstore.node.WriteTimeout;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/** The client API: any node accepts any request and coordinates it. */
@RestController
class KvController {

    record PutBody(String value, String context, Long ttlSeconds, Long timestamp) {
    }

    private final KvNode node;
    private final KvProperties props;

    KvController(KvNode node, KvProperties props) {
        this.node = node;
        this.props = props;
    }

    @PutMapping("/kv/{key}")
    PutResult put(@PathVariable String key, @RequestBody PutBody body, @RequestParam(required = false) Integer w) {
        return node.coordinator().put(new PutCommand(key, body.value(), body.context(), w == null ? props.defaultW() : w,
                body.ttlSeconds(), body.timestamp()));
    }

    @DeleteMapping("/kv/{key}")
    PutResult delete(@PathVariable String key, @RequestParam(required = false) String context,
                     @RequestParam(required = false) Integer w) {
        return node.coordinator().put(new PutCommand(key, null, context, w == null ? props.defaultW() : w, null, null));
    }

    @GetMapping("/kv/{key}")
    ResponseEntity<ReadResult> get(@PathVariable String key, @RequestParam(required = false) Integer r) {
        ReadResult result = node.coordinator().get(key, r == null ? props.defaultR() : r);
        return ResponseEntity.status(result.values().isEmpty() ? HttpStatus.NOT_FOUND : HttpStatus.OK).body(result);
    }

    @RestControllerAdvice
    static class Errors {

        @ExceptionHandler(Unavailable.class)
        ResponseEntity<Map<String, String>> unavailable(Unavailable e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "Unavailable", "message", e.getMessage()));
        }

        @ExceptionHandler({WriteTimeout.class, ReadTimeout.class})
        ResponseEntity<Map<String, String>> timeout(RuntimeException e) {
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(Map.of("error", "Timeout", "message", e.getMessage()));
        }
    }
}
