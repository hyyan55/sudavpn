package com.hayyan.sudavpn;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure failover-candidate ordering (no Android types, unit-testable
 * off-device).
 *
 * Rule (user report 2026-12-17: "I chose the United States and it
 * brought me Japan"): alternatives come from the SAME country as the
 * user's selection only. Never silently switch country — if every
 * server in the chosen country fails, the app says so and stops.
 *
 * Within the country: port 443/tcp first (looks like HTTPS, least
 * likely to be blocked or throttled by the carrier), then UDP
 * (v0.3.5: US volunteers on odd TCP ports proved dead or filtered
 * while UDP configs existed untried), then other TCP ports; within
 * each rank, highest VPN Gate score, then lowest ping (unknown
 * ping sorts last).
 */
final class ServerSelection {
    private ServerSelection() {}

    static final class Entry {
        final String host;
        final String countryCode;
        final long score;
        final int pingMs;
        final int port;
        final String proto;
        /** Index into the caller's server list, for mapping back. */
        final int index;

        Entry(String host, String countryCode, long score, int pingMs,
              int port, String proto, int index) {
            this.host = host;
            this.countryCode = countryCode;
            this.score = score;
            this.pingMs = pingMs;
            this.port = port;
            this.proto = proto;
            this.index = index;
        }

        boolean is443Tcp() {
            return port == 443 && proto != null
                    && proto.toLowerCase(java.util.Locale.ROOT).startsWith("tcp");
        }

        boolean isUdp() {
            return proto != null
                    && proto.toLowerCase(java.util.Locale.ROOT).startsWith("udp");
        }

        /** 0 = 443/tcp, 1 = UDP, 2 = other TCP. */
        int transportRank() {
            if (is443Tcp()) return 0;
            if (isUdp()) return 1;
            return 2;
        }
    }

    /**
     * Same-country alternatives for {@code targetCode}, best first,
     * at most {@code max}. Entries from any other country, and the
     * already-selected host, are excluded unconditionally.
     */
    static List<Entry> alternatives(String targetCode, String excludeHost,
                                    List<Entry> pool, int max) {
        List<Entry> same = new ArrayList<>();
        if (targetCode == null || pool == null || max <= 0) return same;
        for (Entry e : pool) {
            if (e == null || e.countryCode == null) continue;
            if (!targetCode.equalsIgnoreCase(e.countryCode)) continue;
            if (excludeHost != null && excludeHost.equals(e.host)) continue;
            same.add(e);
        }
        same.sort((a, b) -> {
            if (a.transportRank() != b.transportRank()) {
                return Integer.compare(a.transportRank(), b.transportRank());
            }
            if (a.score != b.score) return Long.compare(b.score, a.score);
            int pa = a.pingMs > 0 ? a.pingMs : Integer.MAX_VALUE;
            int pb = b.pingMs > 0 ? b.pingMs : Integer.MAX_VALUE;
            return Integer.compare(pa, pb);
        });
        if (same.size() > max) return new ArrayList<>(same.subList(0, max));
        return same;
    }
}
