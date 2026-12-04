package com.example.kvstore.web;

import com.example.kvstore.model.NodeInfo;
import com.example.kvstore.model.StoredRecord;
import com.example.kvstore.node.AntiEntropy;
import com.example.kvstore.node.KvNode;
import com.example.kvstore.storage.LogStore;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Endpoints for looking inside one node and for running the background jobs on demand. */
@RestController
@RequestMapping("/admin")
class AdminController {

    private final KvNode node;
    private final KvProperties props;

    AdminController(KvNode node, KvProperties props) {
        this.node = node;
        this.props = props;
    }

    @GetMapping("/health")
    String health() {
        return "ok";
    }

    @GetMapping("/status")
    Map<String, Object> status() {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("node", node.self().id());
        s.put("zone", node.self().zone());
        s.put("membership", node.membership().view());
        s.put("hintsPending", node.handoff().pending());
        s.put("keys", node.store().log().keyCount());
        s.put("logBytes", node.store().log().fileSize());
        return s;
    }

    @GetMapping("/preference-list/{key}")
    List<String> preferenceList(@PathVariable String key) {
        return node.ring().preferenceList(key, props.replicas()).stream().map(n -> n.id() + " (" + n.zone() + ")").toList();
    }

    /** This node's own stored copy, raw: siblings, dots, timestamps, context. */
    @GetMapping("/local/{key}")
    ResponseEntity<StoredRecord> local(@PathVariable String key) {
        StoredRecord rec = node.store().get(key);
        return rec == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(rec);
    }

    @PostMapping("/replay-hints")
    Map<String, Object> replayHints() {
        int delivered = node.handoff().replay();
        return Map.of("delivered", delivered, "stillPending", node.handoff().pending());
    }

    /** Merkle-tree repair with one peer, or with every live peer when none is given. */
    @PostMapping("/repair")
    List<AntiEntropy.RepairStats> repair(@RequestParam(required = false) String peer) throws Exception {
        List<AntiEntropy.RepairStats> out = new ArrayList<>();
        for (NodeInfo n : node.ring().nodes()) {
            if (!n.equals(node.self()) && (peer == null || peer.equals(n.id())) && node.membership().isAlive(n)) {
                out.add(node.antiEntropy().syncWith(n));
            }
        }
        return out;
    }

    @PostMapping("/compact")
    LogStore.CompactionResult compact() {
        return node.compact();
    }
}
