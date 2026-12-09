package com.example.video;

import java.util.Comparator;
import java.util.List;

/**
 * The HLS master playlist of one media version. Rungs published by an earlier version are referenced in
 * place with a relative URL (../1/h264_240/index.m3u8): a new version copies nothing.
 */
final class MasterPlaylist {
    static String build(int version, List<Rendition> renditions) {
        StringBuilder m = new StringBuilder("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-INDEPENDENT-SEGMENTS\n");
        for (Rendition r : renditions.stream().sorted(Comparator.comparingInt(Rendition::height)).toList()) {
            m.append("#EXT-X-STREAM-INF:BANDWIDTH=").append(r.bandwidth())
                    .append(",RESOLUTION=").append(r.width()).append('x').append(r.height())
                    .append(",CODECS=\"").append(r.codecs()).append("\"\n")
                    .append(r.version() == version ? "" : "../" + r.version() + "/")
                    .append(r.rung()).append("/index.m3u8\n");
        }
        return m.toString();
    }

    private MasterPlaylist() {}
}
