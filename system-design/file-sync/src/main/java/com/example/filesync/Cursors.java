package com.example.filesync;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Parses "7001:2,7002:15" (namespace:cursor pairs) into a map. */
public final class Cursors {
    private Cursors() {
    }

    public static Map<Long, Long> parse(String cursors) {
        Map<Long, Long> wanted = new LinkedHashMap<>();
        try {
            for (String pair : cursors.split(",")) {
                String[] parts = pair.trim().split(":");
                if (parts.length != 2) throw new NumberFormatException(pair);
                wanted.put(Long.parseLong(parts[0]), Long.parseLong(parts[1]));
            }
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "cursors must look like 7001:2,7002:15");
        }
        return wanted;
    }
}
