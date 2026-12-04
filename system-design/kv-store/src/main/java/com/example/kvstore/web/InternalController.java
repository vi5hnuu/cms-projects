package com.example.kvstore.web;

import com.example.kvstore.cluster.Heartbeat;
import com.example.kvstore.model.StoredRecord;
import com.example.kvstore.node.KvNode;
import com.example.kvstore.node.PutCommand;
import com.example.kvstore.node.PutResult;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Node-to-node endpoints, the HTTP face of {@link com.example.kvstore.node.Replica}. */
@RestController
@RequestMapping("/internal")
class InternalController {

    private final KvNode node;

    InternalController(KvNode node) {
        this.node = node;
    }

    @PostMapping("/write")
    ResponseEntity<Void> write(@RequestBody HttpTransport.WriteRequest r) {
        node.replica().write(r.key(), r.record(), r.hintFor());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/read")
    ResponseEntity<StoredRecord> read(@RequestBody HttpTransport.KeyRequest r) {
        StoredRecord rec = node.replica().read(r.key());
        return rec == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(rec);
    }

    @PostMapping("/digest")
    long digest(@RequestBody HttpTransport.KeyRequest r) {
        return node.replica().digest(r.key());
    }

    @PostMapping("/gossip")
    Map<String, Heartbeat> gossip(@RequestBody HttpTransport.GossipRequest r) {
        return node.replica().gossip(r.from(), r.heartbeats());
    }

    @PostMapping("/coordinate-put")
    PutResult coordinatePut(@RequestBody PutCommand command) {
        return node.replica().coordinatePut(command);
    }

    @PostMapping("/merkle")
    long[] merkle(@RequestBody HttpTransport.KeyRequest r) {
        return node.replica().merkleTree(r.key());
    }

    @PostMapping("/leaf-digests")
    Map<String, Long> leafDigests(@RequestBody HttpTransport.LeafRequest r) {
        return node.replica().leafDigests(r.peerId(), r.leaves());
    }
}
