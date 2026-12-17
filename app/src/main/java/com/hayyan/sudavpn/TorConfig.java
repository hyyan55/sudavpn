package com.hayyan.sudavpn;

import java.util.Locale;

/**
 * Pure configuration for the embedded free Tor path (v0.5.0).
 *
 * Tor is a volunteer relay network: access is free and is never sold.
 * The exit country is pinned with ExitNodes {cc} + StrictNodes 1, so
 * Tor either builds a circuit exiting in the chosen country or fails;
 * it never silently exits somewhere else. The app additionally verifies
 * the real exit IP country after connecting and disconnects with an
 * explicit error on any mismatch.
 *
 * UDP: Tor carries TCP only. All device traffic is routed into the
 * TUN; UDP packets are handed to the SOCKS5 layer, which Tor rejects,
 * so UDP (voice/video calls, most games) is dropped inside the tunnel
 * and never leaks onto the real network. DNS is intercepted by
 * hev-socks5-tunnel's mapdns and resolved through Tor.
 */
final class TorConfig {
    /** Exit countries offered, chosen for having real Tor exit relays. */
    static final String[][] COUNTRIES = {
            {"RO", "رومانيا"},
            {"DE", "ألمانيا"},
            {"NL", "هولندا"},
            {"FR", "فرنسا"},
            {"CH", "سويسرا"},
            {"SE", "السويد"},
            {"AT", "النمسا"},
            {"CZ", "التشيك"},
            {"PL", "بولندا"},
            {"GB", "بريطانيا"},
            {"US", "الولايات المتحدة"},
            {"CA", "كندا"},
    };

    static final String DEFAULT_CODE = "RO";

    private TorConfig() {}

    static boolean isOffered(String code) {
        if (code == null) return false;
        for (String[] c : COUNTRIES) {
            if (c[0].equalsIgnoreCase(code)) return true;
        }
        return false;
    }

    static String arabicName(String code) {
        if (code != null) {
            for (String[] c : COUNTRIES) {
                if (c[0].equalsIgnoreCase(code)) return c[1];
            }
        }
        return code == null ? "" : code;
    }

    /**
     * torrc content. GeoIP files are required for country selection;
     * paths point at the bundled Tor geoip assets. StrictNodes makes the
     * exit-country pin hard: no circuit, explicit failure, no silent
     * switch to another country.
     */
    static String torrc(String exitCode, String geoIpPath, String geoIp6Path) {
        String cc = exitCode == null ? "" : exitCode.trim().toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        sb.append("ClientOnly 1\n");
        sb.append("AvoidDiskWrites 1\n");
        if (geoIpPath != null && !geoIpPath.isEmpty()) {
            sb.append("GeoIPFile ").append(geoIpPath).append('\n');
        }
        if (geoIp6Path != null && !geoIp6Path.isEmpty()) {
            sb.append("GeoIPv6File ").append(geoIp6Path).append('\n');
        }
        if (cc.length() == 2) {
            sb.append("ExitNodes {").append(cc).append("}\n");
            sb.append("StrictNodes 1\n");
        }
        return sb.toString();
    }

    /**
     * hev-socks5-tunnel config: TUN -> local Tor SOCKS5.
     * mapdns intercepts DNS at 198.18.0.2 and resolves through the
     * SOCKS5 proxy (Tor), so DNS never leaks. UDP relay mode stays
     * 'udp': Tor's SOCKS5 rejects UDP ASSOCIATE, so UDP is dropped
     * inside the tunnel instead of escaping directly.
     */
    static String hevConfig(int socksPort) {
        return "tunnel:\n"
                + "  name: tun0\n"
                + "  mtu: 1500\n"
                + "  ipv4: 198.18.0.1\n"
                + "  ipv6: 'fc00::1'\n"
                + "  icmp: 'off'\n"
                + "socks5:\n"
                + "  port: " + socksPort + "\n"
                + "  address: 127.0.0.1\n"
                + "  udp: 'udp'\n"
                + "mapdns:\n"
                + "  address: 198.18.0.2\n"
                + "  port: 53\n"
                + "  network: 100.64.0.0\n"
                + "  netmask: 255.192.0.0\n"
                + "  cache-size: 10000\n"
                + "misc:\n"
                + "  log-level: warn\n";
    }

    enum ExitVerdict { MATCH, MISMATCH, UNKNOWN }

    /** Classify the verified exit country against the chosen one. */
    static ExitVerdict verdict(String chosenCode, String actualCode) {
        if (actualCode == null || actualCode.trim().isEmpty()) return ExitVerdict.UNKNOWN;
        if (chosenCode != null && chosenCode.equalsIgnoreCase(actualCode.trim())) {
            return ExitVerdict.MATCH;
        }
        return ExitVerdict.MISMATCH;
    }
}
