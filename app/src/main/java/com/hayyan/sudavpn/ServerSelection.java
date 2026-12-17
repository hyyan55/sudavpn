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
 * Within the country (v0.4.0): UDP first, then 443/tcp, then
 * other TCP ports. Until v0.3.9 443/tcp went first, but on the
 * user's network Japan 443/tcp tunnels kept dying after ~20-38s
 * («بيقطع ويتصل», three servers, pull-filter already applied) —
 * consistent with carrier filtering/reset of long-lived TCP to
 * volunteer relays. UDP has no connection to reset and is what
 * VPN Gate's own SoftEther relays serve natively; 443/tcp stays
 * as the same-country fallback when no UDP server exists or UDP
 * is blocked. Within each rank, highest VPN Gate score, then
 * lowest ping (unknown ping sorts last).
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

        /** 0 = UDP, 1 = 443/tcp, 2 = other TCP (v0.4.0). */
        int transportRank() {
            if (isUdp()) return 0;
            if (is443Tcp()) return 1;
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

    /**
     * Full same-country attempt order including the selected host
     * (v0.4.0): transport rank first (UDP before 443/tcp), the
     * user's selected host first within its rank, then score/ping.
     * Other countries are excluded unconditionally; at most max.
     */
    static java.util.List<Entry> ordered(String targetCode,
                                         String selectedHost,
                                         java.util.List<Entry> pool,
                                         int max) {
        java.util.List<Entry> same = new ArrayList<>();
        if (targetCode == null || pool == null || max <= 0) return same;
        for (Entry e : pool) {
            if (e == null || e.countryCode == null) continue;
            if (!targetCode.equalsIgnoreCase(e.countryCode)) continue;
            same.add(e);
        }
        same.sort((a, b) -> {
            if (a.transportRank() != b.transportRank()) {
                return Integer.compare(a.transportRank(),
                        b.transportRank());
            }
            boolean aSel = selectedHost != null
                    && selectedHost.equals(a.host);
            boolean bSel = selectedHost != null
                    && selectedHost.equals(b.host);
            if (aSel != bSel) return aSel ? -1 : 1;
            if (a.score != b.score) return Long.compare(b.score, a.score);
            int pa = a.pingMs > 0 ? a.pingMs : Integer.MAX_VALUE;
            int pb = b.pingMs > 0 ? b.pingMs : Integer.MAX_VALUE;
            return Integer.compare(pa, pb);
        });
        if (same.size() > max) {
            return new ArrayList<>(same.subList(0, max));
        }
        return same;
    }
}
