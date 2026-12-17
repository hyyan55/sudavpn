package com.hayyan.sudavpn;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Last VPN Gate connection attempt log, kept locally so the user can
 * open Settings and screenshot exactly which servers were tried, what
 * stage each reached, and why it ended. The engine library exposes no
 * error text to the app (its log is debug-gated and its state API only
 * reports CONNECTING/CONNECTED/DISCONNECTED/IDLE), so this records the
 * real observable stages and timings instead of inventing a cause.
 */
final class DiagnosticsStore {
    private static final String PREFS = "sudavpn_diag";
    private static final String KEY_LAST = "last_attempt";

    private DiagnosticsStore() {}

    static void save(Context c, String text) {
        prefs(c).edit().putString(KEY_LAST, text).apply();
    }

    static String load(Context c) {
        return prefs(c).getString(KEY_LAST, null);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
