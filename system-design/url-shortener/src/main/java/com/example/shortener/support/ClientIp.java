package com.example.shortener.support;

import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HexFormat;

/** The client address used for per-client limits: IPv4 as is, IPv6 cut to its /64 network (article 288). */
public final class ClientIp {
    private ClientIp() {}

    public static String of(HttpServletRequest request, boolean trustForwardedFor) {
        String ip = request.getRemoteAddr();
        String forwarded = request.getHeader("X-Forwarded-For");
        if (trustForwardedFor && forwarded != null && !forwarded.isBlank()) {
            ip = forwarded.split(",")[0].trim();  // set by our own load balancer, never trusted from the internet
        }
        if (!ip.contains(":")) return ip;
        try {   // an IPv6 literal is parsed, never looked up in DNS
            if (InetAddress.getByName(ip) instanceof Inet6Address v6) {
                byte[] network = java.util.Arrays.copyOf(v6.getAddress(), 8);  // one subscriber usually owns a whole /64
                return HexFormat.of().formatHex(network) + "/64";
            }
        } catch (UnknownHostException ignored) {
            // not an address: fall through and use the raw value
        }
        return ip;
    }
}
