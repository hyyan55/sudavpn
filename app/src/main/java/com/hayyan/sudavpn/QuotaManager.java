package com.hayyan.sudavpn;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Local free-tier quota engine for v0.1.0 (test build).
 *
 * 100MB per day + 30MB per completed house ad, max 10 ads/day.
 * Usage is fed from real WireGuard tunnel statistics (rx+tx) by
 * VpnSessionManager. This is a local, testable implementation only:
 * final enforcement will move to the SudaVPN server, which will count
 * per-peer WireGuard bytes and cut the peer off server-side.
 */
final class QuotaManager {
    static final long BASE_BYTES = 100L * 1024L * 1024L;
    static final long AD_BONUS_BYTES = 30L * 1024L * 1024L;
    static final int MAX_ADS_PER_DAY = 10;

    private static final String PREFS = "sudavpn_quota";
    private static final String KEY_DATE = "quota_date";
    private static final String KEY_USED = "quota_used_bytes";
    private static final String KEY_BONUS = "quota_bonus_bytes";
    private static final String KEY_ADS = "ads_today";

    private QuotaManager() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }

    /** Resets the daily allowance when the device date changes. */
    static synchronized void ensureToday(Context c) {
        SharedPreferences p = prefs(c);
        if (!today().equals(p.getString(KEY_DATE, ""))) {
            p.edit()
                    .putString(KEY_DATE, today())
                    .putLong(KEY_USED, 0L)
                    .putLong(KEY_BONUS, 0L)
                    .putInt(KEY_ADS, 0)
                    .apply();
        }
    }

    static synchronized long usedBytes(Context c) {
        ensureToday(c);
        return prefs(c).getLong(KEY_USED, 0L);
    }

    static synchronized long totalBytes(Context c) {
        ensureToday(c);
        return BASE_BYTES + prefs(c).getLong(KEY_BONUS, 0L);
    }

    static synchronized long remainingBytes(Context c) {
        return Math.max(0L, totalBytes(c) - usedBytes(c));
    }

    static synchronized int adsToday(Context c) {
        ensureToday(c);
        return prefs(c).getInt(KEY_ADS, 0);
    }

    static synchronized boolean canWatchAd(Context c) {
        return adsToday(c) < MAX_ADS_PER_DAY;
    }

    /** Adds real tunnel usage (rx+tx delta). Returns remaining bytes. */
    static synchronized long addUsage(Context c, long deltaBytes) {
        ensureToday(c);
        if (deltaBytes <= 0) return remainingBytes(c);
        SharedPreferences p = prefs(c);
        long used = p.getLong(KEY_USED, 0L) + deltaBytes;
        p.edit().putLong(KEY_USED, used).apply();
        return Math.max(0L, totalBytes(c) - used);
    }

    /**
     * Grants the +30MB reward for one completed ad.
     * Returns false when the daily ad cap is already reached.
     */
    static synchronized boolean grantAdReward(Context c) {
        ensureToday(c);
        SharedPreferences p = prefs(c);
        int ads = p.getInt(KEY_ADS, 0);
        if (ads >= MAX_ADS_PER_DAY) return false;
        p.edit()
                .putInt(KEY_ADS, ads + 1)
                .putLong(KEY_BONUS, p.getLong(KEY_BONUS, 0L) + AD_BONUS_BYTES)
                .apply();
        return true;
    }

    static String formatMb(long bytes) {
        double mb = bytes / (1024.0 * 1024.0);
        if (mb >= 100) return String.format(Locale.US, "%.0f", mb);
        if (mb >= 10) return String.format(Locale.US, "%.1f", mb);
        return String.format(Locale.US, "%.2f", mb);
    }
}
