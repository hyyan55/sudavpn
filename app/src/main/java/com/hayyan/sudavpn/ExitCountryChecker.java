package com.hayyan.sudavpn;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Actual exit-country check (v0.3.6). User report 2026-12-17:
 * connected to a VPN Gate server classified Romania (opengw
 * 217.138.212.62:443) yet an IP-check site showed Tokyo/Japan.
 * Live verification: that IP block itself geolocates to Tokyo
 * (M247, AS9009) — VPN Gate classifies by operator, the IP block
 * is registered/routed elsewhere, and the app had connected to
 * exactly the chosen server. So after a successful connect we ask
 * a free no-key service (ipwho.is) which country the exit IP
 * appears in, through the tunnel, and show it on the home screen
 * with a calm note when it differs from the server country.
 * v0.3.8: on the user's phone the ipwho.is check failed while
 * connected (Japan public-vpn-196), so a second free no-key
 * service (ip-api.com/json) is tried before giving up. Both are
 * named in the disclosure; failure stays silent.
 *
 * Privacy: the request carries no user data; the service only
 * sees the tunnel exit IP, which is the point of the check. This
 * is stated in the VPN Gate disclosure. Failure is silent.
 */
final class ExitCountryChecker {
    interface Callback {
        /** outcome.result is null on failure; outcome.error says why. */
        void onResult(Outcome outcome);
    }

    /** Result plus the technical failure reason for diagnostics. */
    static final class Outcome {
        final Result result;
        final String error;

        Outcome(Result result, String error) {
            this.result = result;
            this.error = error;
        }
    }

    static final class Result {
        final String countryCode;
        final String countryName;
        final String ip;

        Result(String countryCode, String countryName, String ip) {
            this.countryCode = countryCode;
            this.countryName = countryName;
            this.ip = ip;
        }
    }

    private ExitCountryChecker() {}

    static void checkAsync(Callback callback) {
        new Thread(() -> callback.onResult(checkBlocking()),
                "exit-country-check").start();
    }

    /**
     * v0.3.9: the check failed on every connect on the user's
     * phone (Japan, twice) with no reason recorded. Now: try
     * Cloudflare trace by literal IP first (https://1.1.1.1/
     * cdn-cgi/trace — no DNS needed, so a DNS failure inside the
     * tunnel cannot break it, and its success/failure separates
     * DNS faults from tunnel faults), then ipwho.is, then
     * ip-api.com; one full retry after 3s (routes/DNS may still
     * be settling); every failure keeps its technical reason
     * (exception / HTTP code) for the diagnostics log.
     */
    private static Outcome checkBlocking() {
        StringBuilder errors = new StringBuilder();
        for (int round = 0; round < 2; round++) {
            if (round > 0) {
                try {
                    Thread.sleep(3_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            Result r = parseTrace(fetch("https://1.1.1.1/cdn-cgi/trace",
                    errors, "trace"));
            if (r != null) return new Outcome(r, null);
            r = parse(fetch("https://ipwho.is/", errors, "ipwho"));
            if (r != null) return new Outcome(r, null);
            r = parseIpApi(fetch(
                    "http://ip-api.com/json/?fields=status,country,countryCode,query",
                    errors, "ip-api"));
            if (r != null) return new Outcome(r, null);
        }
        return new Outcome(null, errors.toString().trim());
    }

    /** GET with short timeouts; null + recorded reason on failure. */
    private static String fetch(String url, StringBuilder errors,
                                String tag) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(5_000);
            conn.setReadTimeout(5_000);
            conn.setRequestProperty("User-Agent",
                    "SudaVPN/" + AppVersion.cachedOrUnknown()
                            + " (Android)");
            conn.setRequestProperty("Accept", "application/json,text/plain");
            int code = conn.getResponseCode();
            if (code != 200) {
                errors.append(tag).append(":HTTP ").append(code).append(' ');
                return null;
            }
            StringBuilder body = new StringBuilder();
            try (InputStream in = conn.getInputStream();
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    body.append(line).append('\n');
                    if (body.length() > 16_384) break;
                }
            }
            return body.toString();
        } catch (Exception e) {
            errors.append(tag).append(':')
                    .append(e.getClass().getSimpleName());
            if (e.getMessage() != null) {
                errors.append('(').append(e.getMessage()).append(')');
            }
            errors.append(' ');
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Cloudflare trace shape: key=value lines, loc=JP, ip=1.2.3.4. */
    static Result parseTrace(String text) {
        if (text == null) return null;
        String loc = null;
        String ip = "";
        for (String line : text.split("\\R")) {
            if (line.startsWith("loc=")) loc = line.substring(4).trim();
            if (line.startsWith("ip=")) ip = line.substring(3).trim();
        }
        if (loc == null || loc.length() != 2) return null;
        return new Result(loc.toUpperCase(Locale.ROOT), loc, ip);
    }

    /** ip-api.com shape: status/country/countryCode/query. */
    static Result parseIpApi(String json) {
        if (json == null || (!json.contains("\"status\":\"success\"")
                && !json.contains("\"status\": \"success\""))) {
            return null;
        }
        String code = field(json, "countryCode");
        String name = field(json, "country");
        String ip = field(json, "query");
        if (code == null || code.length() != 2) return null;
        return new Result(code.toUpperCase(Locale.ROOT),
                name != null ? name : code, ip != null ? ip : "");
    }

    /** Minimal field extraction; no JSON dependency. Null if unusable. */
    static Result parse(String json) {
        if (json == null || !json.contains("\"success\":true")
                && !json.contains("\"success\": true")) {
            return null;
        }
        String code = field(json, "country_code");
        String name = field(json, "country");
        String ip = field(json, "ip");
        if (code == null || code.length() != 2) return null;
        return new Result(code.toUpperCase(Locale.ROOT),
                name != null ? name : code, ip != null ? ip : "");
    }

    private static String field(String json, String key) {
        String needle = "\"" + key + "\"";
        int at = json.indexOf(needle);
        if (at < 0) return null;
        int colon = json.indexOf(':', at + needle.length());
        if (colon < 0) return null;
        int open = json.indexOf('"', colon);
        if (open < 0) return null;
        int close = json.indexOf('"', open + 1);
        if (close < 0) return null;
        return json.substring(open + 1, close);
    }

    static boolean isMismatch(String serverCountryCode, Result result) {
        return result != null && serverCountryCode != null
                && !serverCountryCode.equalsIgnoreCase(result.countryCode);
    }

    /** Home-screen line, e.g. «المخرج الفعلي: اليابان». */
    static String displayLine(Result result) {
        return "المخرج الفعلي: "
                + arabicName(result.countryCode, result.countryName);
    }

    static String arabicName(String code, String fallback) {
        if (code == null) return fallback != null ? fallback : "";
        switch (code.toUpperCase(Locale.ROOT)) {
            case "US": return "الولايات المتحدة";
            case "JP": return "اليابان";
            case "KR": return "كوريا الجنوبية";
            case "RO": return "رومانيا";
            case "RU": return "روسيا";
            case "TH": return "تايلاند";
            case "VN": return "فيتنام";
            case "AU": return "أستراليا";
            case "ID": return "إندونيسيا";
            case "TW": return "تايوان";
            case "EG": return "مصر";
            case "DE": return "ألمانيا";
            case "GB": return "بريطانيا";
            case "FR": return "فرنسا";
            case "NL": return "هولندا";
            case "CA": return "كندا";
            case "SG": return "سنغافورة";
            case "IN": return "الهند";
            case "BR": return "البرازيل";
            case "TR": return "تركيا";
            case "AE": return "الإمارات";
            case "SA": return "السعودية";
            case "SD": return "السودان";
            default: return fallback != null ? fallback : code;
        }
    }
}
