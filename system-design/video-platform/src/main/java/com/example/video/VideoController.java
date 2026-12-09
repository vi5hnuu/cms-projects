package com.example.video;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** GET /v1/videos/{id}: status, and once ready, a playback URL that names the current media version. */
@RestController
class VideoController {
    private final JdbcClient db;
    private final Storage storage;

    VideoController(JdbcClient db, Storage storage) {
        this.db = db;
        this.storage = storage;
    }

    record Video(String videoId, String title, String status, String failureReason, BigDecimal durationS,
                 int mediaVersion, Map<String, String> playback, List<Map<String, Object>> renditions) {}

    @GetMapping("/v1/videos/{id}")
    Video get(@PathVariable String id) {
        return db.sql("SELECT id, title, status, failure_reason, duration_s, media_version FROM videos WHERE id = ?")
                .param(id)
                .query((rs, n) -> {
                    int version = rs.getInt("media_version");
                    boolean playable = rs.getString("status").equals("ready") && version > 0;
                    return new Video(rs.getString("id"), rs.getString("title"), rs.getString("status"),
                            rs.getString("failure_reason"), rs.getBigDecimal("duration_s"), version,
                            playable ? Map.of("hls", storage.publicUrl(Storage.MEDIA, id + "/" + version + "/master.m3u8")) : null,
                            playable ? renditions(id, version) : null);
                })
                .optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not-found", "no video " + id));
    }

    private List<Map<String, Object>> renditions(String id, int version) {
        return db.sql("""
                SELECT height, width, kbit FROM renditions WHERE video_id = ? AND media_version <= ? ORDER BY height""")
                .params(id, version)
                .query((rs, n) -> Map.<String, Object>of("height", rs.getInt(1), "width", rs.getInt(2), "kbit", rs.getInt(3)))
                .list();
    }
}
