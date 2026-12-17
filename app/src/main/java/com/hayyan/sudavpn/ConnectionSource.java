package com.hayyan.sudavpn;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The single saved connection source. Exactly one of VPN Gate, the
 * embedded free Tor, or the user's own WireGuard config is current at
 * any time; every screen reads
 * and writes it here so the power button always acts on the source the
 * user actually selected (v0.3.0 loop fix).
 */
final class ConnectionSource {
    static final String VPN_GATE = "vpngate";
    static final String TOR = "tor";
    static final String OWN = "own";
    private static final String PREFS = "sudavpn_source";
    private static final String KEY = "source";

    private ConnectionSource() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String current(Context c) {
        String saved = prefs(c).getString(KEY, null);
        if (VPN_GATE.equals(saved) || TOR.equals(saved)
                || OWN.equals(saved)) return saved;
        // Migration from v0.2.0, which had no saved source: a user who
        // already picked a VPN Gate server meant that source.
        return VpnGateClient.hasSelected(c) ? VPN_GATE : OWN;
    }

    static boolean isVpnGate(Context c) {
        return VPN_GATE.equals(current(c));
    }

    static boolean isTor(Context c) {
        return TOR.equals(current(c));
    }

    static boolean isOwn(Context c) {
        return OWN.equals(current(c));
    }

    static void set(Context c, String source) {
        prefs(c).edit().putString(KEY, source).apply();
    }
}
