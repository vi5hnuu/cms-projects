package com.example.mq;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.WritableByteChannel;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The broker's API over HTTP (Kafka uses its own binary protocol over TCP):
 * POST /produce (JSON, so curl can play the producer), GET /fetch (raw batches, used by followers),
 * GET /records (the same fetch decoded to JSON for people) and GET /partition (replication state).
 */
@RestController
class BrokerApi {
    static final int MAX_BATCH_BYTES = 1_048_576;

    record ProduceRequest(long producerId, short producerEpoch, int baseSequence, List<String> records, String acks) {}
    record ProduceResponse(long baseOffset) {}
    record Record(long offset, String value) {}
    record RecordsResponse(long highWatermark, List<Record> records) {}
    record ErrorResponse(String error, String detail) {}

    private final Partition partition;
    private final Clock clock;

    BrokerApi(Partition partition, Clock clock) {
        this.partition = partition;
        this.clock = clock;
    }

    /** The client builds the batch (here the broker does it for curl); the leader stores those bytes as they are. */
    @PostMapping("/produce")
    CompletableFuture<ProduceResponse> produce(@RequestBody ProduceRequest req) {
        String acks = req.acks() == null ? "all" : req.acks();
        if (!acks.equals("all") && !acks.equals("1"))
            throw new MqException(ErrorCode.INVALID_REQUEST, "acks must be \"all\" or \"1\"");
        if (req.records() == null || req.records().isEmpty())
            throw new MqException(ErrorCode.INVALID_REQUEST, "records must not be empty");
        List<byte[]> values = req.records().stream().map(s -> s.getBytes(StandardCharsets.UTF_8)).toList();
        RecordBatch batch = RecordBatch.of(req.producerId(), req.producerEpoch(), req.baseSequence(), clock.millis(), values);
        if (batch.sizeInBytes() > MAX_BATCH_BYTES)
            throw new MqException(ErrorCode.INVALID_REQUEST, "batch larger than " + MAX_BATCH_BYTES + " bytes");
        return partition.produce(batch, acks.equals("all")).thenApply(ProduceResponse::new);
    }

    /** With replicaId: a follower's fetch, up to the leader's log end. Without: a consumer's, up to the high watermark. */
    @GetMapping("/fetch")
    void fetch(@RequestParam long offset, @RequestParam(required = false) Integer replicaId,
               @RequestParam(defaultValue = "1048576") int maxBytes, @RequestParam(defaultValue = "0") long maxWaitMs,
               HttpServletResponse response) throws IOException, InterruptedException {
        long upTo;
        if (replicaId != null) {
            partition.fetchForFollower(replicaId, offset, maxWaitMs);
            upTo = partition.log().endOffset();
        } else {
            upTo = waitForCommitted(offset, maxWaitMs);
        }
        response.setContentType("application/octet-stream");
        response.setHeader("X-High-Watermark", Long.toString(partition.highWatermark()));
        WritableByteChannel out = Channels.newChannel(response.getOutputStream());
        partition.log().read(offset, maxBytes, upTo, out);
    }

    /** A consumer's fetch as JSON: what the client library does after receiving the batches. */
    @GetMapping("/records")
    RecordsResponse records(@RequestParam(defaultValue = "0") long offset,
                            @RequestParam(defaultValue = "1048576") int maxBytes,
                            @RequestParam(defaultValue = "0") long maxWaitMs) throws InterruptedException {
        long hw = waitForCommitted(offset, maxWaitMs);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        partition.log().read(offset, maxBytes, hw, Channels.newChannel(bytes));
        List<Record> records = new ArrayList<>();
        for (RecordBatch b : RecordBatch.readAll(ByteBuffer.wrap(bytes.toByteArray()))) {
            long o = b.baseOffset();
            for (byte[] v : b.values()) {
                if (o >= offset) records.add(new Record(o, new String(v, StandardCharsets.UTF_8)));  // skip earlier records of the first batch
                o++;
            }
        }
        return new RecordsResponse(hw, records);
    }

    private long waitForCommitted(long offset, long maxWaitMs) throws InterruptedException {
        if (!partition.isLeader())
            throw new MqException(ErrorCode.NOT_LEADER_OR_FOLLOWER, "consumers read from the leader in this project");
        partition.awaitData(offset, false, maxWaitMs);
        return partition.highWatermark();
    }

    @GetMapping("/partition")
    Partition.Status status() {
        return partition.status();
    }

    @ExceptionHandler(MqException.class)
    ResponseEntity<ErrorResponse> error(MqException e) {
        return ResponseEntity.status(e.code().httpStatus).body(new ErrorResponse(e.code().name(), e.getMessage()));
    }
}
