package com.example.filesync;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

/** The long poll: one waiting request per device, for all its namespaces. It says "go and look", nothing more. */
@RestController
class WaitController {
    private final NamespaceHeads heads;

    WaitController(NamespaceHeads heads) {
        this.heads = heads;
    }

    @GetMapping("/v1/changes:wait")
    DeferredResult<WaitResponse> await(@RequestParam String cursors, @RequestParam(defaultValue = "90") int timeout) {
        Map<Long, Long> wanted = Cursors.parse(cursors);                         // "7001:2,7002:15"
        var result = new DeferredResult<WaitResponse>(jittered(timeout), WaitResponse.NOTHING);
        var sub = heads.subscribe(wanted, ns -> result.setResult(WaitResponse.changed(ns)));  // register first...
        List<Long> behind = heads.behind(wanted);                                // ...then check, so nothing slips between
        if (!behind.isEmpty()) result.setResult(WaitResponse.changed(behind));
        result.onCompletion(sub::cancel);                                        // answered or timed out: unregister
        return result;
    }

    /** The timeout in milliseconds plus up to a third more, so devices that started together don't return together. */
    static long jittered(int timeoutSeconds) {
        long ms = Math.clamp(timeoutSeconds, 1, 480) * 1000L;
        return ms + ThreadLocalRandom.current().nextLong(ms / 3 + 1);
    }
}
