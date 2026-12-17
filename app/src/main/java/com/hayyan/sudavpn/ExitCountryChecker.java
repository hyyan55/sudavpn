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
 *
 * Privacy: the request carries no user data; the service only
 * sees the tunnel exit IP, which is the point of the check. This
 * is stated in the VPN Gate disclosure. Failure is silent.
 */
final class ExitCountryChecker {
    interface Callback {
        /** result is null on any failure (silent). Called off-main. */
        void onResult(Result result);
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

    private static Result checkBlocking() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("https://ipwho.is/")
                    .openConnection();
            conn.setConnectTimeout(5_000);
            conn.setReadTimeout(5_000);
            conn.setRequestProperty("User-Agent", "SudaVPN/0.3.6 (Android)");
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return null;
            StringBuilder body = new StringBuilder();
            try (InputStream in = conn.getInputStream();
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    body.append(line);
                    if (body.length() > 16_384) break;
                }
            }
            return parse(body.toString());
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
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
