package com.example.objectstore;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** A small S3-style subset: PUT, GET and DELETE /{bucket}/{key}. Buckets exist implicitly. */
@RestController
class ObjectController {
    private static final String CHECKSUM = "x-amz-checksum-crc32c";

    private final ObjectStore store;

    ObjectController(ObjectStore store) {
        this.store = store;
    }

    @PutMapping("/{bucket}/{*key}")
    ResponseEntity<Void> put(@PathVariable String bucket, @PathVariable("key") String path, HttpServletRequest request,
                             @RequestHeader(value = "If-None-Match", required = false) String ifNoneMatch,
                             @RequestHeader(value = "If-Match", required = false) String ifMatch,
                             @RequestHeader(value = CHECKSUM, required = false) String crc32c) throws IOException {
        PutResult r = store.put(bucket, key(path), request.getInputStream(), Precondition.fromHeaders(ifNoneMatch, ifMatch), crc32c);
        return ResponseEntity.ok().eTag(r.etag()).header(CHECKSUM, r.crc32c()).build();
    }

    @GetMapping("/{bucket}/{*key}")
    void get(@PathVariable String bucket, @PathVariable("key") String path, HttpServletResponse response) throws IOException {
        ObjectVersion v = store.find(bucket, key(path));
        // Read the first segment before sending anything, so "too many nodes down" is still a clean 503.
        byte[] first = v.segments() == 0 ? new byte[0] : store.readSegment(v, 0);
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setContentLengthLong(v.size());
        response.setHeader("ETag", "\"" + v.etag() + "\"");
        response.setHeader(CHECKSUM, v.crc32c());
        OutputStream out = response.getOutputStream();
        out.write(first);
        for (int seq = 1; seq < v.segments(); seq++) out.write(store.readSegment(v, seq));
    }

    @DeleteMapping("/{bucket}/{*key}")
    ResponseEntity<Void> delete(@PathVariable String bucket, @PathVariable("key") String path) {
        store.delete(bucket, key(path));
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(StoreException.class)
    ResponseEntity<String> error(StoreException e) {
        return ResponseEntity.status(e.status()).contentType(MediaType.APPLICATION_XML)
                .body("<Error><Code>" + e.code() + "</Code><Message>" + e.getMessage() + "</Message></Error>\n");
    }

    private static String key(String path) {
        return path.substring(1);   // {*key} captures the leading slash
    }
}
