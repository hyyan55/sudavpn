package com.hayyan.sudavpn;

import android.content.Context;
import android.content.pm.PackageInfo;

/**
 * Single source for the displayed version (v0.4.0 root fix): the
 * Settings «عن التطبيق» card still said 0.3.1 on the user's phone
 * while the app was 0.3.9, and the diagnostics header and three
 * User-Agent strings each hardcoded a different old version. Every
 * surface now reads versionName from PackageManager; nothing in the
 * UI or diagnostics may hardcode a version string again.
 */
final class AppVersion {
    private static volatile String cached;

    private AppVersion() {}

    static String name(Context context) {
        String value = cached;
        if (value != null) return value;
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            value = info.versionName != null ? info.versionName : "?";
        } catch (Exception e) {
            value = "?";
        }
        cached = value;
        return value;
    }

    /** For callers without a Context (exit check thread). */
    static String cachedOrUnknown() {
        String value = cached;
        return value != null ? value : "?";
    }

    static String userAgent(Context context, String suffix) {
        return "SudaVPN/" + name(context) + " (Android"
                + (suffix != null && !suffix.isEmpty()
                        ? "; " + suffix : "")
                + ")";
    }
}
