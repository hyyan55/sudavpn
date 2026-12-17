package com.hayyan.sudavpn;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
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

    static void fetch(Callback callback) {
        fetch(callback, 20_000, 60_000);
    }

    /**
     * Fresh list at connect time (v0.3.5): volunteer servers churn
     * fast — the user's three US servers had left the list within
     * the hour — so connecting from a cached list tries dead
     * servers. Shorter timeouts bound the wait before the tap.
     */
    static void fetchFresh(Callback callback) {
        fetch(callback, 8_000, 15_000);
    }

    private static void fetch(Callback callback, int connectMs, int readMs) {
        EXECUTOR.execute(() -> {
            try {
                List<Server> servers = fetchBlocking(connectMs, readMs);
                cache = servers;
                MAIN.post(() -> callback.onServers(servers));
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : "خطأ غير معروف";
                MAIN.post(() -> callback.onError(msg));
            }
        });
    }

    private static List<Server> fetchBlocking(int connectMs, int readMs)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(LIST_URL).openConnection();
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setRequestProperty("User-Agent", "SudaVPN/0.3.5 (Android; VPN Gate client)");
        conn.setRequestProperty("Accept", "text/csv, text/plain");
        int code = conn.getResponseCode();
        if (code != 200) throw new Exception("رد الخادم برمز " + code);
        List<Server> servers = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                Server s = parseLine(line);
                if (s != null) servers.add(s);
            }
        } finally {
            conn.disconnect();
        }
        if (servers.isEmpty()) throw new Exception("القائمة فارغة أو تغيّر شكلها");
        Collections.sort(servers, (x, y) -> Long.compare(y.score, x.score));
        return servers;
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
