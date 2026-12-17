package com.hayyan.sudavpn;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Client for the public VPN Gate server list.
 * VPN Gate (University of Tsukuba academic project) explicitly invites
 * building your own client app from its CSV list:
 * https://www.vpngate.net/api/iphone/
 * Servers are volunteer-run relays; see the in-app disclosure for logging.
 */
final class VpnGateClient {
    static final String LIST_URL = "https://www.vpngate.net/api/iphone/";
    private static final String PREFS = "sudavpn_vpngate";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static volatile List<Server> cache;
    private static volatile long cacheAtMs;
    /** v0.3.7: total fetch attempts before falling back to saved. */
    static final int MAX_FETCH_ATTEMPTS = 3;
    private static final long[] RETRY_DELAY_MS = {1_000, 2_500};
    private static final String SAVED_LIST_FILE = "vpngate_list.csv";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private VpnGateClient() {}

    static final class Server {
        String host;
        String ip;
        long score;
        int pingMs;
        long speedBps;
        String country;
        String countryCode;
        int sessions;
        String logType;
        String operator;
        String configBase64;

        String speedLabel() {
            double mbps = speedBps / 1_000_000.0;
            if (mbps >= 100) return String.format(java.util.Locale.US, "%.0f Mbps", mbps);
            return String.format(java.util.Locale.US, "%.1f Mbps", mbps);
        }

        String pingLabel() {
            return pingMs > 0 ? pingMs + " ms" : "—";
        }
    }

    interface Callback {
        void onServers(List<Server> servers);
        void onError(String message);
    }

    static void fetch(Context context, Callback callback) {
        fetch(context, callback, 20_000, 60_000);
    }

    /**
     * Fresh list at connect time (v0.3.5): volunteer servers churn
     * fast — the user's three US servers had left the list within
     * the hour — so connecting from a cached list tries dead
     * servers. Shorter timeouts bound the wait before the tap.
     */
    static void fetchFresh(Context context, Callback callback) {
        fetch(context, callback, 8_000, 15_000);
    }

    /**
     * v0.3.7: the phone hit "Connection reset" on the single fetch
     * attempt, fell back to the saved server alone, and that
     * volunteer had died — total failure. Now the fetch retries up
     * to 3 attempts on reset/timeout/5xx with a short pause, every
     * successful list is persisted in full (configs included), and
     * callers fall back to that saved list (same country only)
     * instead of one saved server.
     */
    private static void fetch(Context context, Callback callback,
                              int connectMs, int readMs) {
        Context app = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            Exception last = null;
            for (int attempt = 1; attempt <= MAX_FETCH_ATTEMPTS; attempt++) {
                try {
                    String raw = fetchRawBlocking(connectMs, readMs);
                    List<Server> servers = parseList(raw);
                    if (servers.isEmpty()) {
                        throw new IOException("القائمة فارغة أو تغيّر شكلها");
                    }
                    long now = System.currentTimeMillis();
                    cache = servers;
                    cacheAtMs = now;
                    saveList(app, raw, now);
                    MAIN.post(() -> callback.onServers(servers));
                    return;
                } catch (Exception e) {
                    last = e;
                    if (attempt == MAX_FETCH_ATTEMPTS || !isRetryable(e)) {
                        break;
                    }
                    try {
                        Thread.sleep(RETRY_DELAY_MS[attempt - 1]);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
            String msg = last != null && last.getMessage() != null
                    ? last.getMessage() : "خطأ غير معروف";
            MAIN.post(() -> callback.onError(msg));
        });
    }

    /** Reset/timeout/network and 5xx are worth another attempt. */
    static boolean isRetryable(Exception e) {
        if (e instanceof HttpStatusException) {
            return ((HttpStatusException) e).code >= 500;
        }
        return e instanceof IOException;
    }

    static final class HttpStatusException extends IOException {
        final int code;
        HttpStatusException(int code) {
            super("رد الخادم برمز " + code);
            this.code = code;
        }
    }

    private static String fetchRawBlocking(int connectMs, int readMs)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(LIST_URL).openConnection();
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setRequestProperty("User-Agent",
                    "SudaVPN/" + AppVersion.cachedOrUnknown()
                            + " (Android; VPN Gate client)");
        conn.setRequestProperty("Accept", "text/csv, text/plain");
        int code = conn.getResponseCode();
        if (code != 200) {
            conn.disconnect();
            throw new HttpStatusException(code);
        }
        StringBuilder raw = new StringBuilder(1 << 20);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                conn.getInputStream(), StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = reader.read(buf)) != -1) raw.append(buf, 0, n);
        } finally {
            conn.disconnect();
        }
        return raw.toString();
    }

    /** Parse + score-sort a raw CSV list body. */
    static List<Server> parseList(String raw) {
        List<Server> servers = new ArrayList<>();
        if (raw != null) {
            for (String line : raw.split("\\R")) {
                Server srv = parseLine(line);
                if (srv != null) servers.add(srv);
            }
        }
        Collections.sort(servers, (x, y) -> Long.compare(y.score, x.score));
        return servers;
    }

    // ---- Persisted last-good list (v0.3.7 fallback) ----

    static final class SavedList {
        final List<Server> servers;
        final long savedAtMs;
        SavedList(List<Server> servers, long savedAtMs) {
            this.servers = servers;
            this.savedAtMs = savedAtMs;
        }
    }

    private static void saveList(Context app, String raw, long nowMs) {
        try {
            File tmp = new File(app.getFilesDir(), SAVED_LIST_FILE + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(raw.getBytes(StandardCharsets.UTF_8));
            }
            File dest = new File(app.getFilesDir(), SAVED_LIST_FILE);
            if (!tmp.renameTo(dest)) {
                try (FileOutputStream out = new FileOutputStream(dest)) {
                    out.write(raw.getBytes(StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
            prefs(app).edit().putLong("list_saved_at", nowMs).apply();
        } catch (Exception ignored) {
            // Fallback persistence must never break a good fetch.
        }
    }

    /**
     * Last successfully fetched full list with its save time, or
     * null if none was ever saved. In-memory copy wins when newer.
     */
    static SavedList savedList(Context context) {
        Context app = context.getApplicationContext();
        long savedAt = prefs(app).getLong("list_saved_at", 0);
        if (cache != null && cacheAtMs >= savedAt && cacheAtMs > 0) {
            return new SavedList(cache, cacheAtMs);
        }
        try {
            File f = new File(app.getFilesDir(), SAVED_LIST_FILE);
            if (!f.isFile() || savedAt <= 0) return null;
            StringBuilder raw = new StringBuilder((int) Math.min(f.length(), 1 << 21));
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8))) {
                char[] buf = new char[8192];
                int n;
                while ((n = reader.read(buf)) != -1) raw.append(buf, 0, n);
            }
            List<Server> servers = parseList(raw.toString());
            if (servers.isEmpty()) return null;
            cache = servers;
            cacheAtMs = savedAt;
            return new SavedList(servers, savedAt);
        } catch (Exception e) {
            return null;
        }
    }

    /** Arabic age of a saved list: "قبل ٥ دقائق" style, plain digits. */
    static String ageLabel(long savedAtMs, long nowMs) {
        long mins = Math.max(0, (nowMs - savedAtMs) / 60_000);
        if (mins < 1) return "قبل أقل من دقيقة";
        if (mins == 1) return "قبل دقيقة";
        if (mins == 2) return "قبل دقيقتين";
        if (mins < 60) return "قبل " + mins + " دقيقة";
        long hours = mins / 60;
        if (hours == 1) return "قبل ساعة";
        if (hours == 2) return "قبل ساعتين";
        if (hours < 24) return "قبل " + hours + " ساعة";
        long days = hours / 24;
        if (days == 1) return "قبل يوم";
        if (days == 2) return "قبل يومين";
        return "قبل " + days + " يوم";
    }

    /** CSV: 15 columns, Message may contain commas, so split with limit 15. */
    static Server parseLine(String line) {
        if (line == null) return null;
        String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("*") || trimmed.startsWith("#")) {
            return null;
        }
        String[] f = trimmed.split(",", 15);
        if (f.length < 15) return null;
        Server s = new Server();
        s.host = f[0].trim();
        s.ip = f[1].trim();
        s.score = parseLong(f[2]);
        s.pingMs = (int) parseLong(f[3]);
        s.speedBps = parseLong(f[4]);
        s.country = f[5].trim();
        s.countryCode = f[6].trim();
        s.sessions = (int) parseLong(f[7]);
        s.logType = f[11].trim();
        s.operator = f[12].trim();
        s.configBase64 = f[14].trim();
        if (s.host.isEmpty() || s.configBase64.isEmpty()) return null;
        return s;
    }

    private static long parseLong(String v) {
        try {
            return Long.parseLong(v.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /** Last fetched list (score-sorted), or null if never fetched. */
    static List<Server> cached() {
        return cache;
    }

    /** Decoded .ovpn text of a list server, or null. */
    static String configText(Server s) {
        if (s == null || s.configBase64 == null || s.configBase64.isEmpty()) {
            return null;
        }
        try {
            byte[] bytes = android.util.Base64.decode(
                    s.configBase64, android.util.Base64.DEFAULT);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    static String label(Server s) {
        return s.country + " (" + s.countryCode + ") • " + s.host;
    }

    // ---- Selected server + disclosure consent (local only) ----

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean disclosureAccepted(Context c) {
        return prefs(c).getBoolean("disclosure_accepted", false);
    }

    static void setDisclosureAccepted(Context c, boolean accepted) {
        prefs(c).edit().putBoolean("disclosure_accepted", accepted).apply();
    }

    static void saveSelected(Context c, Server s) {
        prefs(c).edit()
                .putString("sel_host", s.host)
                .putString("sel_ip", s.ip)
                .putString("sel_country", s.country)
                .putString("sel_code", s.countryCode)
                .putInt("sel_ping", s.pingMs)
                .putLong("sel_speed", s.speedBps)
                .putString("sel_config", s.configBase64)
                .apply();
    }

    static String selectedCountry(Context c) {
        return prefs(c).getString("sel_country", null);
    }

    static String selectedCode(Context c) {
        return prefs(c).getString("sel_code", null);
    }

    static String selectedHost(Context c) {
        return prefs(c).getString("sel_host", null);
    }

    /** Server IP of the selection (v0.4.2 exit check), or null
     *  for selections saved before the IP was stored. */
    static String selectedIp(Context c) {
        return prefs(c).getString("sel_ip", null);
    }

    /** Decoded .ovpn text of the selected server, or null. */
    static String selectedConfigText(Context c) {
        String b64 = prefs(c).getString("sel_config", null);
        if (b64 == null || b64.isEmpty()) return null;
        try {
            byte[] bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    static boolean hasSelected(Context c) {
        return selectedHost(c) != null;
    }

    static String selectedLabel(Context c) {
        String host = prefs(c).getString("sel_host", null);
        if (host == null) return null;
        String country = prefs(c).getString("sel_country", "");
        String code = prefs(c).getString("sel_code", "");
        return country + " (" + code + ") • " + host;
    }
}
