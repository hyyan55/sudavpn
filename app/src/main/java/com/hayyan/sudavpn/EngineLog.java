package com.hayyan.sudavpn;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Ring buffer of the last 100 OpenVPN engine log/event/tun-builder
 * lines (v0.4.0). The tim06 library silences every engine log in its
 * release AAR (OpenVPNLogger is BuildConfig.DEBUG-gated and the
 * published AAR is a release build; verified in the 1.1.3 bytecode
 * 2026-12-17), and its AIDL trafficUpdate is never invoked by the
 * library service, so tx/rx always read 0. That left the
 * 24-38s disconnects («بيقطع ويتصل») with no literal cause visible:
 * reset, TLS failure, inactivity and server exit all looked the
 * same. SudaVpnService therefore runs the engine itself and
 * captures log()/event()/tun_builder_* here; the buffer is appended
 * to the diagnostics the user can copy from Settings.
 */
final class EngineLog {
    static final int MAX_LINES = 100;

    private static final ArrayDeque<String> LINES = new ArrayDeque<>();

    private EngineLog() {}

    static synchronized void clear() {
        LINES.clear();
    }

    static synchronized void add(String line) {
        if (line == null) return;
        String trimmed = line.trim();
        if (trimmed.isEmpty()) return;
        // Engine log text can carry embedded newlines; keep each
        // physical line as its own ring entry so the last-100 bound
        // is honest.
        for (String part : trimmed.split("\\R")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            LINES.addLast(new SimpleDateFormat("HH:mm:ss", Locale.US)
                    .format(new Date()) + " " + p);
            while (LINES.size() > MAX_LINES) LINES.removeFirst();
        }
    }

    static synchronized String snapshot() {
        if (LINES.isEmpty()) return "(لا سطور محرك بعد)";
        StringBuilder out = new StringBuilder();
        for (String line : LINES) out.append(line).append('\n');
        return out.toString().trim();
    }

    /** Last captured line, for the short failure dialog (v0.4.1). */
    static synchronized String lastLine() {
        return LINES.isEmpty() ? "" : LINES.peekLast();
    }

    static synchronized int size() {
        return LINES.size();
    }
}
