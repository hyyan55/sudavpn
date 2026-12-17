package com.hayyan.sudavpn;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;

import com.tim.basevpn.state.ConnectionState;
import com.tim.openvpn.configuration.OpenVPNConfig;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * VPN Gate connection through the bundled OpenVPN engine
 * (io.github.tim06:openvpn, carrying ics-openvpn GPLv2 code and the
 * OpenVPN3 AGPLv3 core; SudaVPN is published under AGPLv3 — see
 * LICENSE and NOTICE). No data cap on VPN Gate servers.
 *
 * Root cause of the v0.3.0 failure (library sources, 2026-12-17):
 * VpnServiceConnection.start(config, ...) ignores the config entirely
 * and only calls the binder's startVPN(), so the service started with
 * a null config and the engine never ran. The config only reaches the
 * service through OpenVPNService.startService(context, config), which
 * puts it in the START intent. We use that entry point and keep the
 * binder connection only as a state listener.
 *
 * Failover: volunteer servers die often, so one tap tries the selected
 * server then same-country alternatives only (never a silent country
 * switch — user report 2026-12-17: chose USA, got Japan), updating
 * the saved selection to whichever same-country server connects.
 *
 * Duplicate-start fight (v0.3.4 root cause, phone diagnostics
 * 2026-12-17): every log line appeared twice and the tunnel dropped
 * seconds after connecting. failAttempt had no once-only guard, so
 * the engine's DISCONNECTED+IDLE pair for one dead attempt (or the
 * timeout racing the engine end) scheduled TWO startAttempt calls
 * for the next server; each startService tore down the other's
 * engine. Now every attempt carries a token, fails/connects exactly
 * once, duplicate engine events are ignored, and pending runnables
 * are cancelled by reference instead of removeCallbacksAndMessages.
 * The network callback also stopped the tunnel on any "changed"
 * underlying network — with dual-SIM/Wi-Fi, onAvailable for a second
 * network looked like a change and killed a healthy tunnel; it now
 * tracks the set of underlying networks and only reacts when none
 * remain.
 *
 * Auto-reconnect (v0.3.2): v0.3.1 connected then dropped suddenly and
 * stayed down — nothing watched for an unexpected DISCONNECTED after
 * CONNECTED. Now, while the user wants the tunnel up, any unexpected
 * drop (engine end, core pause on connection timeout, underlying
 * network change/loss) schedules a reconnect: same server first, then
 * the failover list, short growing backoff, capped rounds, waiting
 * for the network instead of burning attempts when offline. A manual
 * disconnect cancels everything and never auto-reconnects.
 *
 * Flap detection (v0.3.8): on the user's phone Japan
 * public-vpn-196 connected, dropped after 24s, and reconnect
 * returned to the same flapping server («يفصل ويتصل»). A server
 * that drops twice in a row within 90s of connecting is skipped
 * on reconnect in favour of the next same-country alternative
 * (moved to the end of the list, last resort only); a stable
 * 5-minute session resets its counter.
 *
 * v0.4.0 root overhaul («حل المشاكل من جذورها»): the library
 * OpenVPNService is gone. Bytecode inspection proved it discarded
 * every engine log line (debug-gated logger in a release AAR),
 * never invoked trafficUpdate (diagnostics tx/rx always 0), and
 * ran in a separate ":openvpn" process where our +1.5s callback
 * re-registration and failover stop/start intents could race the
 * next attempt's engine. SudaVpnService now runs the engine
 * in-process, captures the last 100 engine log/event/tun-builder
 * lines into diagnostics, forces 0.0.0.0/0 (+ ::/0 with IPv6) and
 * DNS in the tun builder after the exit check returned SD (real
 * IP) while "connected", and reports real core transport stats
 * 10s after connecting with a zero-traffic warning.
 */
final class OpenVpnSessionManager {
    interface Listener {
        void onStateChanged();
        void onFailure(String arabicReason, String technicalDetail);
    }

    static final class Candidate {
        final String label;
        final String configText;
        /** Non-null when this candidate came from the live list. */
        final VpnGateClient.Server server;
        /** Country code of the user's selection; all candidates share it. */
        final String countryCode;

        Candidate(String label, String configText, VpnGateClient.Server server,
                  String countryCode) {
            this.label = label;
            this.configText = configText;
            this.server = server;
            this.countryCode = countryCode;
        }
    }

    /** v0.3.5: 12s handshake cap — dead volunteers must not cost 20s. */
    private static final long ATTEMPT_TIMEOUT_MS = 12_000;
    /** A silent attempt (handshake never started) fails faster. */
    private static final long SILENT_TIMEOUT_MS = 8_000;
    private static final long FAILOVER_DELAY_MS = 900;
    /** Grace for a stale DISCONNECTED right at attempt start. */
    private static final long INITIAL_STATE_GRACE_MS = 2_500;
    /** Reconnect rounds after an unexpected drop before giving up. */
    private static final int MAX_RECONNECT_ROUNDS = 8;
    private static final long[] RECONNECT_BACKOFF_MS =
            {1_000, 2_000, 4_000, 8_000, 15_000, 30_000, 30_000, 30_000};
    /** Drop sooner than this after connecting counts as flapping. */
    static final long FLAP_WINDOW_MS = 90_000;
    /** Consecutive short drops before a server is skipped. */
    static final int FLAP_LIMIT = 2;
    /** A session at least this long resets the flap counter. */
    static final long STABLE_RESET_MS = 300_000;

    /** Pure flap-counter update; unit-testable off-device. */
    static int flapCountAfter(int previous, long upMs) {
        if (upMs >= STABLE_RESET_MS) return 0;
        if (upMs < FLAP_WINDOW_MS) return previous + 1;
        return previous;
    }

    static boolean isFlapping(int shortDrops) {
        return shortDrops >= FLAP_LIMIT;
    }

    /** Index of the first candidate not flapping, or -1. */
    static int firstNonFlappingIndex(List<String> keys,
                                     Map<String, Integer> shortDrops) {
        for (int i = 0; i < keys.size(); i++) {
            Integer n = shortDrops.get(keys.get(i));
            if (!isFlapping(n != null ? n : 0)) return i;
        }
        return -1;
    }
    private static OpenVpnSessionManager instance;

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ConnectionState state = ConnectionState.DISCONNECTED;
    private Listener listener;
    private boolean userStopped;
    /** True from user connect until manual stop or final failure. */
    private boolean wantConnected;
    private boolean reconnecting;
    private boolean waitingForNetwork;
    /** Red state: tunnel dropped unexpectedly, until reconnect/manual. */
    private boolean dropped;
    private int reconnectRound;
    private int winnerIndex = -1;
    private long connectedSinceMs;
    /** Consecutive short drops per server key (v0.3.8 flap skip). */
    private final Map<String, Integer> shortDrops = new HashMap<>();
    private final Set<Network> underlyingNetworks = new HashSet<>();
    private boolean networkCallbackRegistered;
    /** Arabic name of the chosen country, for the failure message. */
    private String targetCountryLabel = "";
    /** Extra failure-message line, e.g. saved-list age (v0.3.7). */
    private String failureNote = "";
    /** Once-only attempt resolution: token + resolved flag. */
    private int attemptToken;
    private int attemptGeneration = -1;
    /** Cipher profile of the live attempt (see OpenVpnConfigFactory). */
    private int attemptProfile;
    private boolean attemptResolved;
    private boolean connectedHandled;
    /** Engine reported AUTH_FAILED for the live attempt (v0.4.1). */
    private boolean attemptAuthFailed;
    /** Last resolved attempt failed on auth (failure message). */
    private boolean lastFailureAuth;
    private Runnable timeoutRunnable;
    private Runnable silentRunnable;
    private Runnable failoverRunnable;
    private Runnable reconnectRunnable;
    private Runnable exitCheckRunnable;
    private Runnable keepaliveRunnable;
    private Runnable statsRunnable;
    /** Last engine state + when (diagnostics before a drop). Real
     *  traffic totals come from SudaVpnService.transportStats();
     *  the library AIDL totals were always 0 (never invoked). */
    private String lastEngineEvent = "";
    /** Actual exit country (v0.3.6), checked once per winning server. */
    private ExitCountryChecker.Result exitResult;
    private String exitCheckedKey;
    private String exitCheckInFlightKey;

    private List<Candidate> candidates = new ArrayList<>();
    private int attemptIndex = -1;
    private int generation;
    private long attemptStartMs;
    private boolean sawConnecting;
    private boolean sawTimeout;
    private boolean sawEngineEnd;
    private StringBuilder attemptLog = new StringBuilder();

    private OpenVpnSessionManager(Context context) {
        appContext = context.getApplicationContext();
    }

    static synchronized OpenVpnSessionManager get(Context context) {
        if (instance == null) instance = new OpenVpnSessionManager(context);
        return instance;
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    boolean isConnected() {
        return state == ConnectionState.CONNECTED;
    }

    boolean isConnecting() {
        return state == ConnectionState.CONNECTING;
    }

    boolean isDropped() {
        return dropped;
    }

    /** Exit country code while connected, or null if unchecked. */
    String exitCountryCode() {
        return isConnected() && exitResult != null
                ? exitResult.countryCode : null;
    }

    ExitCountryChecker.Result exitResult() {
        return isConnected() ? exitResult : null;
    }

    /** True when exit country differs from the server country. */
    boolean exitMismatch() {
        if (!isConnected() || exitResult == null
                || winnerIndex < 0 || winnerIndex >= candidates.size()) {
            return false;
        }
        return ExitCountryChecker.isMismatch(
                candidates.get(winnerIndex).countryCode, exitResult);
    }

    boolean isActive() {
        return isConnected() || isConnecting();
    }

    /** Status line for the home screen while connecting/failing over. */
    String connectingLabel() {
        if (waitingForNetwork) {
            return "انقطع الاتصال، بانتظار عودة الشبكة…";
        }
        if (reconnecting) {
            return "انقطع الاتصال، يعيد الاتصال… ("
                    + reconnectRound + "/" + MAX_RECONNECT_ROUNDS + ")";
        }
        if (!isConnecting() || attemptIndex < 0 || attemptIndex >= candidates.size()) {
            return "يتم إنشاء النفق المشفر…";
        }
        String prefix = attemptIndex == 0
                ? "جارٍ الاتصال بـ" : "يجرّب سيرفراً آخر… ";
        return prefix + candidates.get(attemptIndex).label
                + " (" + (attemptIndex + 1) + "/" + candidates.size() + ")";
    }

    void connect(List<Candidate> newCandidates, String countryLabel) {
        connect(newCandidates, countryLabel, null);
    }

    void connect(List<Candidate> newCandidates, String countryLabel,
                 String listNote) {
        connect(newCandidates, countryLabel, listNote, null);
    }

    void connect(List<Candidate> newCandidates, String countryLabel,
                 String listNote, String failureNote) {
        if (newCandidates == null || newCandidates.isEmpty()) return;
        // Concurrent-start guard: a second connect while one is in
        // flight would start a second engine fighting the first.
        if (wantConnected && (isConnecting() || isConnected())) return;
        cancelPending();
        generation++;
        targetCountryLabel = countryLabel != null ? countryLabel : "";
        this.failureNote = failureNote != null ? failureNote : "";
        userStopped = false;
        wantConnected = true;
        reconnecting = false;
        waitingForNetwork = false;
        dropped = false;
        reconnectRound = 0;
        winnerIndex = -1;
        connectedSinceMs = 0;
        // Fresh user tap: every server gets a clean chance.
        shortDrops.clear();
        registerNetworkCallback();
        candidates = new ArrayList<>(newCandidates);
        sawTimeout = false;
        sawEngineEnd = false;
        EngineLog.clear();
        attemptLog = new StringBuilder();
        attemptLog.append("SudaVPN ").append(AppVersion.name(appContext))
                .append(" — محاولة اتصال VPN Gate\n")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new Date()))
                .append("\n");
        if (listNote != null && !listNote.isEmpty()) {
            attemptLog.append(listNote).append("\n");
        }
        state = ConnectionState.CONNECTING;
        notifyListener();
        startAttempt(0, generation, OpenVpnConfigFactory.PROFILE_AES_GCM);
    }

    /**
     * Real keepalive traffic (v0.3.9): a tiny DNS query to 1.1.1.1
     * through the tunnel every 15s while connected, so server/NAT
     * idle timers never see a silent session (the 24-38s drops).
     * No user data; stops on manual disconnect and on any drop.
     */
    private void startKeepaliveTraffic() {
        stopKeepaliveTraffic();
        keepaliveRunnable = new Runnable() {
            @Override
            public void run() {
                if (!isConnected() || userStopped || !wantConnected) {
                    return;
                }
                new Thread(() -> {
                    try (java.net.DatagramSocket socket =
                                 new java.net.DatagramSocket()) {
                        socket.setSoTimeout(3_000);
                        byte[] query = {
                                0x12, 0x34, 0x01, 0x00, 0x00, 0x01,
                                0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                                0x07, 'e', 'x', 'a', 'm', 'p', 'l', 'e',
                                0x03, 'c', 'o', 'm', 0x00,
                                0x00, 0x01, 0x00, 0x01};
                        socket.send(new java.net.DatagramPacket(query,
                                query.length,
                                java.net.InetAddress.getByName("1.1.1.1"),
                                53));
                        byte[] buf = new byte[512];
                        socket.receive(new java.net.DatagramPacket(
                                buf, buf.length));
                    } catch (Exception ignored) {
                        // Best effort; the next tick retries.
                    }
                }, "tunnel-keepalive").start();
                main.postDelayed(this, 15_000);
            }
        };
        main.postDelayed(keepaliveRunnable, 5_000);
    }

    private void stopKeepaliveTraffic() {
        if (keepaliveRunnable != null) {
            main.removeCallbacks(keepaliveRunnable);
            keepaliveRunnable = null;
        }
    }

    void disconnect() {
        stopKeepaliveTraffic();
        cancelStatsCheck();
        userStopped = true;
        wantConnected = false;
        reconnecting = false;
        waitingForNetwork = false;
        dropped = false;
        generation++;
        cancelPending();
        unregisterNetworkCallback();
        SudaVpnService.stop(appContext);
        state = ConnectionState.DISCONNECTED;
        attemptIndex = -1;
        notifyListener();
    }

    private void startAttempt(int index, int gen, int profile) {
        if (gen != generation || userStopped) return;
        if (index < 0 || index >= candidates.size()) return;
        // One live attempt at a time: a duplicate schedule for the
        // same index/generation must not start a second engine.
        if (attemptIndex == index && attemptProfile == profile
                && !attemptResolved
                && state == ConnectionState.CONNECTING && attemptToken > 0
                && System.currentTimeMillis() - attemptStartMs < ATTEMPT_TIMEOUT_MS
                && attemptGeneration == gen) {
            return;
        }
        attemptGeneration = gen;
        attemptIndex = index;
        attemptProfile = profile;
        attemptResolved = false;
        connectedHandled = false;
        attemptAuthFailed = false;
        int token = ++attemptToken;
        sawConnecting = false;
        attemptStartMs = System.currentTimeMillis();
        Candidate candidate = candidates.get(index);
        log("محاولة " + (index + 1) + "/" + candidates.size()
                + ": " + candidate.label
                + (profile == OpenVpnConfigFactory.PROFILE_CHACHA
                        ? " (ملف تشفير بديل)" : ""));
        notifyListener();

        OpenVPNConfig config;
        try {
            config = OpenVpnConfigFactory.fromOvpnText(
                    candidate.label, candidate.configText, profile);
        } catch (Exception e) {
            failAttempt(gen, token, "إعداد غير صالح: " + e.getMessage(),
                    false);
            return;
        }
        log("  remote=" + config.getHost() + ":" + config.getPort()
                + "/" + config.getType()
                + " cipher=" + OpenVpnConfigFactory.profileCipher(profile)
                + " (AEAD، ملف " + (profile + 1) + "/2)"
                + " data-ciphers="
                + OpenVpnConfigFactory.profileDataCiphers(profile)
                + " auth=" + config.getAuth());
        log("  routing=redirect-gateway def1 (كل الحركة عبر النفق)"
                + " dns=1.1.1.1,8.8.8.8");
        // Credentials proof without revealing values (v0.4.1):
        // inline block verified in the exact text handed to the
        // engine, and SudaVpnService also calls provide_creds()
        // before connect() (logged by the engine thread itself).
        log("  بيانات الاعتماد مرسلة: "
                + (OpenVpnConfigFactory.hasEmbeddedCredentials(
                        config.getConfiguration())
                        ? "مضمّنة في الإعداد + provide_creds"
                        : "تحذير: غير موجودة في الإعداد!"));
        state = ConnectionState.CONNECTING;
        // Own in-process service (v0.4.0): direct state callback,
        // captured engine log, forced tun routes. No AIDL binder,
        // no re-registration replay, no cross-process stop race.
        SudaVpnService.start(appContext, config.getConfiguration(),
                candidate.label, stateCallback);
        silentRunnable = () -> {
            if (gen == generation && token == attemptToken
                    && !attemptResolved && isConnecting()
                    && !sawConnecting && !waitingForNetwork) {
                sawTimeout = true;
                // Silent = unreachable/filtered; a cipher retry
                // cannot help, go straight to the next server.
                failAttempt(gen, token, "مهلة " + (SILENT_TIMEOUT_MS / 1000)
                        + " ثانية دون أي استجابة من السيرفر", false);
            }
        };
        main.postDelayed(silentRunnable, SILENT_TIMEOUT_MS);
        timeoutRunnable = () -> {
            if (gen == generation && token == attemptToken
                    && !attemptResolved && isConnecting()
                    && !waitingForNetwork) {
                sawTimeout = true;
                failAttempt(gen, token,
                        "مهلة " + (ATTEMPT_TIMEOUT_MS / 1000)
                                + " ثانية دون اتصال"
                                + (sawConnecting
                                        ? " (بدأت المصافحة ولم تكتمل)"
                                        : " (لم يبدأ المحرك أو لم يستجب السيرفر)"),
                        sawConnecting);
            }
        };
        main.postDelayed(timeoutRunnable, ATTEMPT_TIMEOUT_MS);
    }

    private void cancelPending() {
        if (timeoutRunnable != null) main.removeCallbacks(timeoutRunnable);
        if (silentRunnable != null) main.removeCallbacks(silentRunnable);
        if (failoverRunnable != null) main.removeCallbacks(failoverRunnable);
        if (reconnectRunnable != null) main.removeCallbacks(reconnectRunnable);
        if (exitCheckRunnable != null) {
            main.removeCallbacks(exitCheckRunnable);
        }
        timeoutRunnable = silentRunnable = failoverRunnable
                = reconnectRunnable = exitCheckRunnable = null;
    }

    /**
     * @param handshakeFailed true when the engine started the
     *        handshake but it did not complete — the one failure a
     *        cipher-profile retry on the same server can fix
     *        (v0.3.5). Silent/unreachable failures skip the retry.
     */
    private void failAttempt(int gen, int token, String reason,
                             boolean handshakeFailed) {
        // Exactly once per attempt: DISCONNECTED+IDLE, or the timeout
        // racing the engine end, must not schedule two next attempts.
        if (gen != generation || userStopped) return;
        if (token != attemptToken || attemptResolved) return;
        attemptResolved = true;
        cancelPending();
        long secs = (System.currentTimeMillis() - attemptStartMs) / 1000;
        if (attemptAuthFailed) {
            // AUTH_FAILED (v0.4.1, Romania opengw on the user's
            // phone): the server rejected the login, so a cipher
            // profile retry on the same server is pointless —
            // go straight to the next same-country server.
            handshakeFailed = false;
            lastFailureAuth = true;
            reason = "رفض السيرفر الدخول (AUTH_FAILED)";
        } else {
            lastFailureAuth = false;
        }
        log("  فشلت بعد " + secs + " ث: " + reason);
        SudaVpnService.stop(appContext);
        if (handshakeFailed
                && attemptProfile == OpenVpnConfigFactory.PROFILE_AES_GCM) {
            // Same server, alternate cipher profile, once.
            int same = attemptIndex;
            log("  إعادة المحاولة على نفس السيرفر بملف التشفير البديل"
                    + " (CHACHA20-POLY1305 أولاً)");
            notifyListener();
            failoverRunnable = () -> startAttempt(same, gen,
                    OpenVpnConfigFactory.PROFILE_CHACHA);
            main.postDelayed(failoverRunnable, FAILOVER_DELAY_MS);
        } else if (attemptIndex + 1 < candidates.size()) {
            int next = attemptIndex + 1;
            notifyListener();
            failoverRunnable = () -> startAttempt(next, gen,
                    OpenVpnConfigFactory.PROFILE_AES_GCM);
            main.postDelayed(failoverRunnable, FAILOVER_DELAY_MS);
        } else if (reconnecting && wantConnected && !userStopped
                && reconnectRound < MAX_RECONNECT_ROUNDS) {
            scheduleReconnectRound(gen);
        } else {
            finishFailure();
        }
    }

    private void finishFailure() {
        wantConnected = false;
        reconnecting = false;
        waitingForNetwork = false;
        unregisterNetworkCallback();
        state = ConnectionState.DISCONNECTED;
        String country = targetCountryLabel.isEmpty()
                ? "الدولة المختارة" : targetCountryLabel;
        String arabic = (lastFailureAuth
                ? "رفض السيرفر الدخول. " : "")
                + "تعذّر الاتصال بسيرفرات " + country
                + " بعد تجربة " + candidates.size()
                + " سيرفراً من نفس الدولة. لم نبدّل الدولة تلقائياً. "
                + "جرّب سيرفراً آخر من القائمة أو حدّثها ثم أعد المحاولة."
                + (failureNote.isEmpty() ? "" : " " + failureNote);
        log("النتيجة: فشل كل المحاولات");
        saveDiagnostics();
        attemptIndex = -1;
        notifyListener();
        if (listener != null) {
            // Short dialog (v0.4.1): Arabic reason + last engine
            // line only. The full log stays in Settings/copy —
            // v0.4.0 dumped all 100 lines into the dialog.
            String last = EngineLog.lastLine();
            listener.onFailure(arabic,
                    last.isEmpty() ? "" : "آخر سطر من المحرك: " + last);
        }
    }

    /**
     * Direct in-process state callback from SudaVpnService
     * (v0.4.0). Replaces the library AIDL binder whose
     * re-registration could replay a stale DISCONNECTED into a
     * live attempt and whose stop/start intents raced across the
     * ":openvpn" process.
     */
    private final SudaVpnService.StateCallback stateCallback =
            new SudaVpnService.StateCallback() {
                @Override
                public void onState(ConnectionState status) {
                    main.post(() -> onEngineState(status));
                }

                @Override
                public void onStopped() {
                    main.post(() -> onEngineState(
                            ConnectionState.DISCONNECTED));
                }

                @Override
                public void onAuthFailed() {
                    main.post(() -> {
                        if (!attemptResolved) attemptAuthFailed = true;
                    });
                }
            };

    /** Attempt log + last 100 engine lines, as shown in Settings. */
    private String diagnosticsText() {
        return attemptLog.toString()
                + "\n— سجل المحرك (آخر " + EngineLog.MAX_LINES
                + " سطر) —\n" + EngineLog.snapshot();
    }

    private void saveDiagnostics() {
        DiagnosticsStore.save(appContext, diagnosticsText());
    }

    /**
     * Real traffic proof 10s after connecting (v0.4.0): core
     * transport stats, with an explicit zero-traffic warning.
     * The old AIDL totals were always 0 because the library never
     * invoked trafficUpdate, so they proved nothing either way.
     */
    private void scheduleStatsCheck() {
        cancelStatsCheck();
        final long since = connectedSinceMs;
        statsRunnable = () -> {
            if (!isConnected() || connectedSinceMs != since) return;
            long[] stats = SudaVpnService.transportStats();
            if (stats == null) {
                log("حركة النفق بعد 10 ثوانٍ: تعذّر قراءة إحصاءات"
                        + " المحرك");
            } else {
                log("حركة النفق بعد 10 ثوانٍ: in=" + stats[0]
                        + " out=" + stats[1] + " بايت، حزم in="
                        + stats[2] + " out=" + stats[3]);
                if (stats[0] == 0 && stats[1] == 0) {
                    log("تحذير: لا حركة عبر النفق بعد 10 ثوانٍ من"
                            + " الاتصال — المسارات أو قناة البيانات"
                            + " لا تمرّر حركة");
                }
            }
            saveDiagnostics();
        };
        main.postDelayed(statsRunnable, 10_000);
    }

    private void cancelStatsCheck() {
        if (statsRunnable != null) {
            main.removeCallbacks(statsRunnable);
            statsRunnable = null;
        }
    }

    private void onEngineState(ConnectionState newState) {
        lastEngineEvent = newState + " @"
                + new SimpleDateFormat("HH:mm:ss", Locale.US)
                        .format(new Date());
        if (userStopped) {
            if (newState == ConnectionState.DISCONNECTED
                    || newState == ConnectionState.IDLE) {
                state = ConnectionState.DISCONNECTED;
                notifyListener();
            }
            return;
        }
        if (!isConnecting() && newState != ConnectionState.CONNECTED) {
            if (state == ConnectionState.CONNECTED
                    && (newState == ConnectionState.DISCONNECTED
                        || newState == ConnectionState.IDLE)) {
                onUnexpectedDrop("حالة المحرك " + newState);
            }
            // Otherwise a stale event from a previous attempt/session.
            return;
        }
        switch (newState) {
            case CONNECTING:
                if (!sawConnecting) {
                    sawConnecting = true;
                    log("  المحرك بدأ المصافحة");
                }
                break;
            case CONNECTED:
                // Duplicate CONNECTED events (racing engines before
                // v0.3.4) must not re-log or reset the session clock.
                if (connectedHandled || state == ConnectionState.CONNECTED) {
                    break;
                }
                connectedHandled = true;
                attemptResolved = true;
                cancelPending();
                state = ConnectionState.CONNECTED;
                connectedSinceMs = System.currentTimeMillis();
                dropped = false;
                winnerIndex = attemptIndex;
                if (reconnecting) {
                    log("أعيد الاتصال بنجاح بعد القطع (جولة "
                            + reconnectRound + ")");
                    reconnecting = false;
                    reconnectRound = 0;
                }
                log("  متصل بنجاح");
                log("  النفق مفعّل: كل الحركة وDNS عبر السيرفر"
                        + " (redirect-gateway def1)");
                log("النتيجة: نجاح عبر "
                        + candidates.get(attemptIndex).label);
                saveDiagnostics();
                Candidate winner = candidates.get(attemptIndex);
                startKeepaliveTraffic();
                scheduleStatsCheck();
                maybeCheckExitCountry(winner);
                if (winner.server != null
                        && winner.countryCode != null
                        && winner.countryCode.equalsIgnoreCase(
                                winner.server.countryCode)) {
                    VpnGateClient.saveSelected(appContext, winner.server);
                }
                notifyListener();
                break;
            case DISCONNECTED:
            case IDLE:
                long elapsed = System.currentTimeMillis() - attemptStartMs;
                if (!sawConnecting && elapsed < INITIAL_STATE_GRACE_MS) {
                    // Hardcoded initial binder state, not a real failure.
                    break;
                }
                sawEngineEnd = true;
                failAttempt(generation, attemptToken,
                        "أنهى المحرك المحاولة (حالة " + newState + ")"
                                + (sawConnecting
                                        ? " أثناء/بعد المصافحة"
                                        : " قبل بدء المصافحة"),
                        sawConnecting);
                break;
            case PERMISSION_NOT_GRANTED:
                sawEngineEnd = true;
                failAttempt(generation, attemptToken,
                        "موافقة نظام VPN غير ممنوحة", false);
                break;
            default:
                break;
        }
    }

    /**
     * Check the actual exit country through the tunnel, once per
     * winning server (v0.3.6): VPN Gate classifies by operator, so
     * a "Romania" volunteer's IP block may exit in Tokyo. Reconnect
     * to the same server reuses the result; a different winner is
     * checked again. Silent on failure.
     */
    private void maybeCheckExitCountry(Candidate winner) {
        String key = (winner.server != null
                ? winner.server.host : winner.label)
                + "|" + winner.countryCode;
        if (key.equals(exitCheckedKey)
                || key.equals(exitCheckInFlightKey)) {
            return;
        }
        exitCheckInFlightKey = key;
        final long since = connectedSinceMs;
        // Let routes settle so the request really exits the tunnel.
        exitCheckRunnable = () -> ExitCountryChecker.checkAsync(outcome ->
                main.post(() -> {
                    if (!key.equals(exitCheckInFlightKey)) return;
                    exitCheckInFlightKey = null;
                    // v0.4.0: a result that lands after the tunnel
                    // dropped (or after reconnecting elsewhere)
                    // may have travelled over the real network —
                    // that is how an SD/real-IP result can appear
                    // for a tunnel that was routing correctly.
                    // Discard it and allow a fresh check.
                    if (!isConnected() || connectedSinceMs != since) {
                        log("فحص المخرج الفعلي: أُلغيت نتيجته لأن"
                                + " الاتصال انقطع/تغيّر أثناء الفحص");
                        saveDiagnostics();
                        return;
                    }
                    exitCheckedKey = key;
                    ExitCountryChecker.Result result = outcome.result;
                    if (result == null) {
                        log("فحص المخرج الفعلي: تعذّر الفحص"
                                + " (لا يؤثر على الاتصال) — السبب: "
                                + outcome.error);
                        saveDiagnostics();
                        return;
                    }
                    exitResult = result;
                    boolean mismatch = ExitCountryChecker.isMismatch(
                            winner.countryCode, result);
                    log("فحص المخرج الفعلي: " + result.countryCode
                            + " " + ExitCountryChecker.arabicName(
                                    result.countryCode, result.countryName)
                            + (result.ip.isEmpty()
                                    ? "" : " (IP " + result.ip + ")")
                            + (mismatch
                                    ? " — يختلف عن دولة السيرفر ("
                                            + winner.countryCode + ")"
                                    : " — مطابق لدولة السيرفر"));
                    if ("SD".equalsIgnoreCase(result.countryCode)) {
                        log("تحذير تسرب: المخرج SD (السودان) أثناء"
                                + " الاتصال — الحركة لا تمر عبر"
                                + " النفق أو الفحص خرج خارجه");
                    }
                    saveDiagnostics();
                    notifyListener();
                }));
        main.postDelayed(exitCheckRunnable, 5_000);
    }

    /** Unexpected drop while the user still wants the tunnel up. */
    private void onUnexpectedDrop(String cause) {
        // Once only: DISCONNECTED+IDLE for one drop, or a network
        // event racing the engine end, must not double-schedule.
        if (reconnecting || state != ConnectionState.CONNECTED) return;
        stopKeepaliveTraffic();
        cancelStatsCheck();
        // v0.4.2: a pending exit check must not fire after the
        // drop and travel over the real network (its result was
        // discarded, but the request itself leaked timing/IP).
        if (exitCheckRunnable != null) {
            main.removeCallbacks(exitCheckRunnable);
            exitCheckRunnable = null;
        }
        exitCheckInFlightKey = null;
        long upMs = connectedSinceMs > 0
                ? System.currentTimeMillis() - connectedSinceMs : 0;
        long upSecs = upMs / 1000;
        long[] dropStats = SudaVpnService.transportStats();
        log("  آخر حدث محرك: " + lastEngineEvent
                + (dropStats != null
                        ? "، حركة النفق in=" + dropStats[0]
                                + " out=" + dropStats[1] + " بايت"
                        : "، إحصاءات المحرك غير متاحة"));
        log("انقطع الاتصال فجأة بعد " + upSecs + " ث (" + cause + ") في "
                + new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()));
        connectedSinceMs = 0;
        if (winnerIndex >= 0 && winnerIndex < candidates.size()) {
            Candidate droppedServer = candidates.get(winnerIndex);
            String key = candidateKey(droppedServer);
            Integer prev = shortDrops.get(key);
            int count = flapCountAfter(prev != null ? prev : 0, upMs);
            if (count == 0) {
                shortDrops.remove(key);
            } else {
                shortDrops.put(key, count);
            }
            if (isFlapping(count)) {
                log("  سيرفر متذبذب: " + droppedServer.label
                        + " انقطع " + count
                        + " مرات متتالية خلال أقل من 90 ثانية؛"
                        + " سيُتخطى في إعادة الاتصال لصالح بديل"
                        + " من نفس الدولة");
            }
        }
        dropped = true;
        if (!wantConnected || userStopped) {
            state = ConnectionState.DISCONNECTED;
            saveDiagnostics();
            notifyListener();
            return;
        }
        // A long stable session earns a fresh backoff ladder.
        if (upSecs >= 60) reconnectRound = 0;
        state = ConnectionState.CONNECTING;
        reconnecting = true;
        saveDiagnostics();
        notifyListener();
        scheduleReconnectRound(generation);
    }

    private void scheduleReconnectRound(int gen) {
        if (gen != generation || userStopped || !wantConnected) return;
        if (reconnectRound >= MAX_RECONNECT_ROUNDS) {
            log("النتيجة: فشلت إعادة الاتصال بعد "
                    + MAX_RECONNECT_ROUNDS + " جولات");
            finishFailure();
            return;
        }
        reconnectRound++;
        long delay = RECONNECT_BACKOFF_MS[
                Math.min(reconnectRound - 1, RECONNECT_BACKOFF_MS.length - 1)];
        if (!hasUnderlyingNetwork()) {
            waitingForNetwork = true;
            log("  لا شبكة حالياً؛ الانتظار حتى تعود بدل حرق المحاولات");
            saveDiagnostics();
            notifyListener();
            return;
        }
        waitingForNetwork = false;
        // Winner first, then the rest of the failover list in order.
        if (winnerIndex > 0 && winnerIndex < candidates.size()) {
            candidates.add(0, candidates.remove(winnerIndex));
            winnerIndex = 0;
        }
        // Flap skip (v0.3.8): never return first to a server that
        // just dropped twice within 90s; move flapping servers to
        // the end (last resort) and start at the next same-country
        // alternative. If every candidate is flapping, keep order.
        List<String> keys = new ArrayList<>();
        for (Candidate c : candidates) keys.add(candidateKey(c));
        int firstOk = firstNonFlappingIndex(keys, shortDrops);
        if (firstOk > 0) {
            log("  تخطي السيرفر المتذبذب " + candidates.get(0).label
                    + "؛ البدء بـ" + candidates.get(firstOk).label
                    + " من نفس الدولة");
            List<Candidate> reordered = new ArrayList<>();
            for (int i = 0; i < candidates.size(); i++) {
                Integer n = shortDrops.get(keys.get(i));
                if (!isFlapping(n != null ? n : 0)) {
                    reordered.add(candidates.get(i));
                }
            }
            for (int i = 0; i < candidates.size(); i++) {
                Integer n = shortDrops.get(keys.get(i));
                if (isFlapping(n != null ? n : 0)) {
                    reordered.add(candidates.get(i));
                }
            }
            candidates = reordered;
            winnerIndex = 0;
        }
        int start = 0;
        log("  إعادة اتصال: جولة " + reconnectRound + "/"
                + MAX_RECONNECT_ROUNDS + " بعد " + (delay / 1000)
                + " ث، البدء بـ" + candidates.get(start).label);
        saveDiagnostics();
        notifyListener();
        reconnectRunnable = () -> {
            if (gen == generation && wantConnected && !userStopped
                    && !waitingForNetwork) {
                attemptIndex = -1;
                attemptResolved = true;
                startAttempt(start, gen,
                        OpenVpnConfigFactory.PROFILE_AES_GCM);
            }
        };
        main.postDelayed(reconnectRunnable, delay);
    }

    private boolean hasUnderlyingNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                if (caps != null
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return true;
        }
    }

    private final ConnectivityManager.NetworkCallback networkCallback =
            new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    main.post(() -> {
                        // Track the set only. A second underlying
                        // network appearing (dual-SIM/Wi-Fi) is NOT
                        // a change to react to: v0.3.3 stopped a
                        // healthy tunnel here, looking like a sudden
                        // drop seconds after connecting. If the
                        // tunnel really dies on a network switch,
                        // ping-restart + auto-reconnect recover it.
                        underlyingNetworks.add(network);
                        if (!wantConnected || userStopped) return;
                        if (waitingForNetwork) {
                            log("عادت الشبكة؛ استئناف إعادة الاتصال");
                            waitingForNetwork = false;
                            scheduleReconnectRound(generation);
                        }
                    });
                }

                @Override
                public void onLost(Network network) {
                    main.post(() -> {
                        underlyingNetworks.remove(network);
                        if (!wantConnected || userStopped) return;
                        if (underlyingNetworks.isEmpty()
                                && !hasUnderlyingNetwork()
                                && isConnected()) {
                            // v0.4.0 audit: this callback used to
                            // stopService() + force a drop. A
                            // transient onLost (capability change
                            // when the VPN establishes, dual-SIM
                            // churn) could kill a healthy tunnel
                            // and look like a sudden disconnect.
                            // Now it only logs: if the network is
                            // really gone the engine errors and
                            // auto-reconnect waits for its return.
                            log("فُقدت الشبكة أثناء الاتصال"
                                    + " (لا إيقاف قسري؛ المحرك"
                                    + " وإعادة الاتصال يتعاملان)");
                            saveDiagnostics();
                        }
                    });
                }
            };

    private void registerNetworkCallback() {
        if (networkCallbackRegistered) return;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            NetworkRequest request = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build();
            cm.registerNetworkCallback(request, networkCallback);
            networkCallbackRegistered = true;
        } catch (Exception ignored) {
            networkCallbackRegistered = false;
        }
    }

    private void unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) cm.unregisterNetworkCallback(networkCallback);
        } catch (Exception ignored) {
        }
        networkCallbackRegistered = false;
        underlyingNetworks.clear();
    }

    private static String candidateKey(Candidate c) {
        return c.server != null ? c.server.host : c.label;
    }

    private void log(String line) {
        attemptLog.append(line).append('\n');
    }

    private void notifyListener() {
        if (listener != null) listener.onStateChanged();
    }
}
