package com.hayyan.sudavpn;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Pre-connection exit-country verification (v0.4.2, user order
 * 2026-12-17: «عايز رومانيا ما عايز اليابان» — the only
 * Romania-classified VPN Gate server, opengw 217.138.212.62,
 * exits in Japan, and the app presented it as Romania until after
 * connecting). VPN Gate classifies by operator; the IP block may
 * be registered/routed in another country. So BEFORE connecting
 * we geolocate every same-country candidate's server IP and only
 * offer servers whose exit country actually matches the chosen
 * country. A mismatch is never presented as the chosen country:
 * it needs an explicit warning and the user's own choice, and
 * when no true-exit server exists the app says so and does not
 * switch country.
 *
 * Service: ipwho.is free endpoint (HTTPS, no key, commercial use
 * allowed on the free plan, 1,000 requests/day per client IP —
 * checked 2026-12-17). Only the volunteer server IPs are sent;
 * no user data. Results are cached per IP for 24h in
 * SharedPreferences, lookups run 8-way parallel with a short
 * timeout, and failure yields UNKNOWN (never a guessed match).
 */
final class ServerExitGeo {
    private ServerExitGeo() {}

    enum Status { MATCH, MISMATCH, UNKNOWN }

    static final class Result {
        final String ip;
        final String countryCode;
        final String countryName;

        Result(String ip, String countryCode, String countryName) {
            this.ip = ip;
            this.countryCode = countryCode;
            this.countryName = countryName;
        }
    }

    interface Callback {
        /** Map ip -> result; missing ip means UNKNOWN. Main thread. */
        void onResults(Map<String, Result> results);
    }

    private static final String PREFS = "sudavpn_exit_geo";
    static final long CACHE_TTL_MS = 24L * 60 * 60 * 1000;
    private static final int TIMEOUT_MS = 3_500;
    private static final int PARALLEL = 8;
    // Lazy so pure logic stays unit-testable off-device.
    private static Handler mainHandler() {
        return new Handler(Looper.getMainLooper());
    }

    /** Pure classification; unit-testable off-device. */
    static Status classify(String targetCode, Result result) {
        if (result == null || result.countryCode == null
                || targetCode == null) {
            return Status.UNKNOWN;
        }
        return targetCode.equalsIgnoreCase(result.countryCode)
                ? Status.MATCH : Status.MISMATCH;
    }

    /**
     * Pure decision over ordered candidates (unit-testable):
     * returns the indexes to connect to without asking, or an
     * empty list when the user must be warned/asked first.
     * Matches only; unknown and mismatch are both excluded while
     * any true match exists.
     */
    static List<Integer> autoConnectIndexes(String targetCode,
                                            List<Result> orderedResults,
                                            int max) {
        List<Integer> out = new ArrayList<>();
        if (orderedResults == null || max <= 0) return out;
        for (int i = 0; i < orderedResults.size() && out.size() < max; i++) {
            if (classify(targetCode, orderedResults.get(i)) == Status.MATCH) {
                out.add(i);
            }
        }
        return out;
    }

    static boolean cacheFresh(long checkedAtMs, long nowMs) {
        return checkedAtMs > 0 && nowMs - checkedAtMs < CACHE_TTL_MS
                && nowMs >= checkedAtMs;
    }

    /** Cached result for one IP, or null if absent/stale. */
    static Result cached(Context context, String ip) {
        if (ip == null || ip.isEmpty()) return null;
        String raw = prefs(context).getString(ip, null);
        return parseCache(ip, raw, System.currentTimeMillis());
    }

    /** Pure cache-entry parse: "CODE|name|checkedAtMs". */
    static Result parseCache(String ip, String raw, long nowMs) {
        if (raw == null) return null;
        String[] parts = raw.split("\\|", 3);
        if (parts.length < 3 || parts[0].length() != 2) return null;
        long at;
        try {
            at = Long.parseLong(parts[2]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (!cacheFresh(at, nowMs)) return null;
        return new Result(ip, parts[0].toUpperCase(Locale.ROOT), parts[1]);
    }

    static String cacheEntry(Result r, long nowMs) {
        String name = r.countryName == null ? ""
                : r.countryName.replace('|', ' ');
        return r.countryCode.toUpperCase(Locale.ROOT) + "|" + name
                + "|" + nowMs;
    }

    /**
     * Resolve exit countries for the given server IPs (deduped,
     * cache first). Callback always fires on the main thread,
     * with whatever could be resolved; unresolved IPs are absent.
     */
    static void lookupAsync(Context context, List<String> ips,
                            Callback callback) {
        Context app = context.getApplicationContext();
        Set<String> wanted = new LinkedHashSet<>();
        if (ips != null) {
            for (String ip : ips) {
                if (ip != null && !ip.trim().isEmpty()) {
                    wanted.add(ip.trim());
                }
            }
        }
        Map<String, Result> results = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        for (String ip : wanted) {
            Result hit = cached(app, ip);
            if (hit != null) {
                results.put(ip, hit);
            } else {
                missing.add(ip);
            }
        }
        if (missing.isEmpty()) {
            mainHandler().post(() -> callback.onResults(results));
            return;
        }
        new Thread(() -> {
            ExecutorService pool =
                    Executors.newFixedThreadPool(PARALLEL);
            try {
                List<Future<Result>> futures = new ArrayList<>();
                for (String ip : missing) {
                    futures.add(pool.submit(() -> fetchOne(ip)));
                }
                SharedPreferences.Editor editor = prefs(app).edit();
                long now = System.currentTimeMillis();
                for (int i = 0; i < missing.size(); i++) {
                    Result r = null;
                    try {
                        r = futures.get(i).get(TIMEOUT_MS + 2_000L,
                                TimeUnit.MILLISECONDS);
                    } catch (Exception ignored) {
                        // UNKNOWN for this IP; never guessed.
                    }
                    if (r != null) {
                        results.put(missing.get(i), r);
                        editor.putString(missing.get(i),
                                cacheEntry(r, now));
                    }
                }
                editor.apply();
            } finally {
                pool.shutdownNow();
            }
            Map<String, Result> done =
                    Collections.unmodifiableMap(results);
            mainHandler().post(() -> callback.onResults(done));
        }, "exit-geo-lookup").start();
    }

    private static Result fetchOne(String ip) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(
                    "https://ipwho.is/" + ip).openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(TIMEOUT_MS);
            conn.setRequestProperty("User-Agent",
                    "SudaVPN/" + AppVersion.cachedOrUnknown()
                            + " (Android)");
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return null;
            StringBuilder body = new StringBuilder();
            try (InputStream in = conn.getInputStream();
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(in,
                                 StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    body.append(line).append('\n');
                    if (body.length() > 16_384) break;
                }
            }
            return parseIpWho(ip, body.toString());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Pure ipwho.is response parse; unit-testable off-device. */
    static Result parseIpWho(String ip, String json) {
        ExitCountryChecker.Result r = ExitCountryChecker.parse(json);
        if (r == null) return null;
        return new Result(ip, r.countryCode, r.countryName);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
