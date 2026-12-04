package com.example.shortener.clicks;

import com.example.shortener.AppProperties;
import com.example.shortener.support.ClientIp;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** Builds a ClickEvent where the IP address is known, so the address goes no further. */
@Component
public class ClickEvents {
    /** Preview fetchers and crawlers name themselves in User-Agent (Slack: "Slackbot-LinkExpanding"). */
    private static final List<String> BOT_MARKERS = List.of(
            "bot", "crawler", "spider", "facebookexternalhit", "preview");
    private static final Pattern COUNTRY = Pattern.compile("[A-Z]{2}");

    private final Clock clock;
    private final boolean trustForwardedFor;
    private LocalDate secretDay;
    private byte[] secret;

    public ClickEvents(Clock clock, AppProperties props) {
        this.clock = clock;
        this.trustForwardedFor = props.trustForwardedFor();
    }

    public ClickEvent from(String code, HttpServletRequest request) {
        String ua = request.getHeader("User-Agent") == null ? "" : request.getHeader("User-Agent");
        String ip = ClientIp.of(request, trustForwardedFor);
        return new ClickEvent(code, clock.instant(), country(request), isBot(ua), visitorHash(ip, ua));
    }

    /**
     * Production reads a GeoIP database file held in memory. This project takes the country from
     * an X-Country header that the edge proxy would set (and curl sets in the README walkthrough).
     */
    private static String country(HttpServletRequest request) {
        String c = request.getHeader("X-Country");
        return c != null && COUNTRY.matcher(c).matches() ? c : "ZZ";   // ZZ: unknown
    }

    static boolean isBot(String userAgent) {
        String ua = userAgent.toLowerCase(Locale.ROOT);
        return BOT_MARKERS.stream().anyMatch(ua::contains);
    }

    /** HMAC of IP + user agent under today's secret; yesterday's secret is thrown away. */
    private synchronized String visitorHash(String ip, String ua) {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        if (!today.equals(secretDay)) {
            secret = new byte[32];
            new SecureRandom().nextBytes(secret);
            secretDay = today;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] h = mac.doFinal((ip + "\n" + ua).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h, 0, 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
