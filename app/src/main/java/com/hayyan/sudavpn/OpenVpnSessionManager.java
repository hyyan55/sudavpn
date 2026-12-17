package com.hayyan.sudavpn;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import com.tim.basevpn.IConnectionStateListener;
import com.tim.basevpn.IVPNService;
import com.tim.basevpn.state.ConnectionState;
import com.tim.openvpn.configuration.OpenVPNConfig;
import com.tim.openvpn.service.OpenVPNService;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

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
 * server then up to 4 alternatives, 20s each, updating the saved
 * selection to whichever server actually connects.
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

        Candidate(String label, String configText, VpnGateClient.Server server) {
            this.label = label;
            this.configText = configText;
            this.server = server;
        }
    }

    private static final long ATTEMPT_TIMEOUT_MS = 20_000;
    private static final long FAILOVER_DELAY_MS = 900;
    /** The binder reports a hardcoded initial DISCONNECTED on attach. */
    private static final long INITIAL_STATE_GRACE_MS = 2_500;
    private static OpenVpnSessionManager instance;

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private IVPNService stateBinder;
    private boolean bindRequested;
    private ConnectionState state = ConnectionState.DISCONNECTED;
    private Listener listener;
    private boolean userStopped;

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

    boolean isActive() {
        return isConnected() || isConnecting();
    }

    /** Status line for the home screen while connecting/failing over. */
    String connectingLabel() {
        if (!isConnecting() || attemptIndex < 0 || attemptIndex >= candidates.size()) {
            return "يتم إنشاء النفق المشفر…";
        }
        String prefix = attemptIndex == 0
                ? "جارٍ الاتصال بـ" : "يجرّب سيرفراً آخر… ";
        return prefix + candidates.get(attemptIndex).label
                + " (" + (attemptIndex + 1) + "/" + candidates.size() + ")";
    }

    void connect(List<Candidate> newCandidates) {
        if (newCandidates == null || newCandidates.isEmpty()) return;
        generation++;
        userStopped = false;
        candidates = new ArrayList<>(newCandidates);
        sawTimeout = false;
        sawEngineEnd = false;
        attemptLog = new StringBuilder();
        attemptLog.append("SudaVPN ").append("0.3.1")
                .append(" — محاولة اتصال VPN Gate\n")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                        .format(new Date()))
                .append("\n");
        state = ConnectionState.CONNECTING;
        notifyListener();
        startAttempt(0, generation);
    }

    void disconnect() {
        userStopped = true;
        generation++;
        main.removeCallbacksAndMessages(null);
        OpenVPNService.Companion.stopService(appContext);
        state = ConnectionState.DISCONNECTED;
        attemptIndex = -1;
        notifyListener();
    }

    private void startAttempt(int index, int gen) {
        if (gen != generation || userStopped) return;
        attemptIndex = index;
        sawConnecting = false;
        attemptStartMs = System.currentTimeMillis();
        Candidate candidate = candidates.get(index);
        log("محاولة " + (index + 1) + "/" + candidates.size()
                + ": " + candidate.label);
        notifyListener();

        OpenVPNConfig config;
        try {
            config = OpenVpnConfigFactory.fromOvpnText(
                    candidate.label, candidate.configText);
        } catch (Exception e) {
            failAttempt(gen, "إعداد غير صالح: " + e.getMessage());
            return;
        }
        log("  remote=" + config.getHost() + ":" + config.getPort()
                + "/" + config.getType() + " cipher=CHACHA20-POLY1305"
                + " (AEAD) auth=" + config.getAuth());
        // The only entry point that actually delivers the config.
        OpenVPNService.Companion.startService(
                appContext, config, null, new String[0]);
        ensureStateConnection();
        // Registration can race the START intent replacing the
        // callback list; repeat it once the service has settled.
        main.postDelayed(this::ensureStateConnection, 1_500);
        main.postDelayed(() -> {
            if (gen == generation && isConnecting()
                    && attemptIndex == index) {
                sawTimeout = true;
                failAttempt(gen, "مهلة 20 ثانية دون اتصال"
                        + (sawConnecting ? " (بدأت المصافحة ولم تكتمل)"
                                         : " (لم يبدأ المحرك أو لم يستجب السيرفر)"));
            }
        }, ATTEMPT_TIMEOUT_MS);
    }

    private void failAttempt(int gen, String reason) {
        if (gen != generation || userStopped) return;
        long secs = (System.currentTimeMillis() - attemptStartMs) / 1000;
        log("  فشلت بعد " + secs + " ث: " + reason);
        OpenVPNService.Companion.stopService(appContext);
        if (attemptIndex + 1 < candidates.size()) {
            int next = attemptIndex + 1;
            notifyListener();
            main.postDelayed(() -> startAttempt(next, gen), FAILOVER_DELAY_MS);
        } else {
            finishFailure();
        }
    }

    private void finishFailure() {
        state = ConnectionState.DISCONNECTED;
        String arabic;
        if (sawEngineEnd && sawTimeout) {
            arabic = "جرّبنا " + candidates.size() + " سيرفرات ولم ينجح أي منها: "
                    + "بعضها رفض الاتصال وبعضها لم يستجب. سيرفرات المتطوعين "
                    + "قد تكون قديمة أو مزدحمة؛ حدّث القائمة وجرّب دولة أخرى.";
        } else if (sawEngineEnd) {
            arabic = "جرّبنا " + candidates.size() + " سيرفرات ورفضت كلها الاتصال "
                    + "أو انقطعت أثناء المصافحة. قد تكون قديمة أو مزدحمة؛ "
                    + "حدّث القائمة وجرّب دولة أخرى.";
        } else {
            arabic = "جرّبنا " + candidates.size() + " سيرفرات ولم يستجب أي منها "
                    + "خلال المهلة. تحقق من اتصالك بالإنترنت، ثم حدّث القائمة "
                    + "وجرّب مرة أخرى.";
        }
        log("النتيجة: فشل كل المحاولات");
        DiagnosticsStore.save(appContext, attemptLog.toString());
        attemptIndex = -1;
        notifyListener();
        if (listener != null) {
            listener.onFailure(arabic, attemptLog.toString());
        }
    }

    private final IConnectionStateListener stateListener =
            new IConnectionStateListener.Stub() {
                @Override
                public void stateChanged(ConnectionState status) {
                    main.post(() -> onEngineState(status));
                }

                @Override
                public void trafficUpdate(long txRate, long rxRate,
                                          long txTotal, long rxTotal) {
                }
            };

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            stateBinder = IVPNService.Stub.asInterface(service);
            try {
                if (stateBinder != null) {
                    stateBinder.registerCallback(stateListener);
                }
            } catch (Exception ignored) {
                stateBinder = null;
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            stateBinder = null;
            bindRequested = false;
        }
    };

    /**
     * Bind only to receive state callbacks. The binder exists only
     * after the service received a START intent (initDependencies),
     * so this is called right after startService; binding earlier
     * returns a null binder and no callbacks ever arrive.
     */
    private void ensureStateConnection() {
        if (stateBinder != null) {
            // Each START intent recreates the service callback list,
            // so re-register for every attempt.
            try {
                stateBinder.registerCallback(stateListener);
            } catch (Exception e) {
                stateBinder = null;
                bindRequested = false;
            }
            return;
        }
        if (bindRequested) return;
        bindRequested = true;
        try {
            appContext.bindService(
                    new Intent(appContext, OpenVPNService.class),
                    serviceConnection, Context.BIND_AUTO_CREATE);
        } catch (Exception e) {
            bindRequested = false;
        }
    }

    private void onEngineState(ConnectionState newState) {
        if (userStopped) {
            if (newState == ConnectionState.DISCONNECTED
                    || newState == ConnectionState.IDLE) {
                state = ConnectionState.DISCONNECTED;
                notifyListener();
            }
            return;
        }
        if (!isConnecting() && newState != ConnectionState.CONNECTED) {
            // Stale event from a previous attempt/session.
            if (state == ConnectionState.CONNECTED
                    && (newState == ConnectionState.DISCONNECTED
                        || newState == ConnectionState.IDLE)) {
                state = ConnectionState.DISCONNECTED;
                log("انقطع الاتصال");
                DiagnosticsStore.save(appContext, attemptLog.toString());
                notifyListener();
            }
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
                main.removeCallbacksAndMessages(null);
                state = ConnectionState.CONNECTED;
                log("  متصل بنجاح");
                log("النتيجة: نجاح عبر "
                        + candidates.get(attemptIndex).label);
                DiagnosticsStore.save(appContext, attemptLog.toString());
                Candidate winner = candidates.get(attemptIndex);
                if (winner.server != null) {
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
                failAttempt(generation,
                        "أنهى المحرك المحاولة (حالة " + newState + ")"
                                + (sawConnecting
                                        ? " أثناء/بعد المصافحة"
                                        : " قبل بدء المصافحة"));
                break;
            case PERMISSION_NOT_GRANTED:
                sawEngineEnd = true;
                failAttempt(generation, "موافقة نظام VPN غير ممنوحة");
                break;
            default:
                break;
        }
    }

    private void log(String line) {
        attemptLog.append(line).append('\n');
    }

    private void notifyListener() {
        if (listener != null) listener.onStateChanged();
    }
}
