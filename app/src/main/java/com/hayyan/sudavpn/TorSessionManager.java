package com.hayyan.sudavpn;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.torproject.jni.TorService;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Embedded free Tor session (v0.5.0, user choice 2026-12-17:
 * «ابنِ Tor داخل SudaVPN»).
 *
 * Flow, with no silent country switch at any step:
 *  1. Write torrc pinning the exit country (ExitNodes {cc} +
 *     StrictNodes 1, GeoIP files from tor-android) BEFORE Tor starts.
 *  2. Start/bind TorService and wait for its STATUS_ON broadcast
 *     (first circuit established), with a hard timeout.
 *  3. Verify the real exit IP country through Tor's local SOCKS5
 *     port. Mismatch or unverifiable = explicit failure, disconnect.
 *  4. Only then raise the TUN (TorVpnService + hev-socks5-tunnel),
 *     so no device traffic flows before the exit is proven.
 *  5. Verify once more after the TUN is up; mismatch disconnects.
 *
 * Tor access is free and is never sold. UDP has no path through Tor
 * and is dropped inside the TUN (see TorVpnService), never leaked.
 */
final class TorSessionManager {
    interface Listener {
        void onStateChanged();
        void onFailure(String reason, String technical);
    }

    private enum State { IDLE, STARTING_TOR, VERIFYING, STARTING_VPN, CONNECTED }

    private static final String TAG = "SudaTor";
    private static final String PREFS = "sudavpn_tor";
    private static final String KEY_EXIT = "exit_code";
    private static final String KEY_DISCLOSURE = "disclosure_accepted";
    private static final long BOOTSTRAP_TIMEOUT_MS = 120_000L;
    private static final long SOCKS_WAIT_MS = 15_000L;

    private static TorSessionManager instance;

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private volatile State state = State.IDLE;
    private volatile boolean dropped;
    private volatile String chosenCode = TorConfig.DEFAULT_CODE;
    private volatile int socksPort = -1;
    private volatile ExitCountryChecker.Result exitResult;
    private volatile int generation;
    private Listener listener;
    private TorService torService;
    private boolean bound;
    private boolean receiverRegistered;
    private long startedAtMs;
    private final StringBuilder log = new StringBuilder();

    private final BroadcastReceiver torReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            if (TorService.ACTION_ERROR.equals(action)) {
                String text = intent.getStringExtra(Intent.EXTRA_TEXT);
                fail("فشل تشغيل Tor داخل التطبيق.",
                        "TorService error: " + text);
                return;
            }
            if (!TorService.ACTION_STATUS.equals(action)) return;
            String status = intent.getStringExtra(TorService.EXTRA_STATUS);
            appendLog("Tor status: " + status);
            if (TorService.STATUS_ON.equals(status)) {
                onTorCircuitEstablished();
            } else if ((TorService.STATUS_OFF.equals(status)
                    || TorService.STATUS_STOPPING.equals(status))
                    && state != State.IDLE) {
                fail("توقف Tor فجأة، فقطعنا الاتصال حتى لا يمرّ اتصالك دون حماية.",
                        "Tor status " + status + " while " + state);
            }
        }
    };

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            try {
                torService = ((TorService.LocalBinder) service).getService();
                appendLog("TorService bound");
            } catch (Exception e) {
                fail("تعذّر ربط خدمة Tor داخل التطبيق.", String.valueOf(e));
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            torService = null;
            bound = false;
            if (state != State.IDLE) {
                fail("انقطعت خدمة Tor فجأة، فقطعنا الاتصال حتى لا يمرّ اتصالك دون حماية.",
                        "TorService disconnected while " + state);
            }
        }
    };

    private final Runnable bootstrapTimeout = () -> {
        if (state == State.STARTING_TOR) {
            fail("لم يكتمل اتصال Tor خلال دقيقتين. قد تكون دولة الخروج "
                            + TorConfig.arabicName(chosenCode)
                            + " غير متاحة الآن أو شبكتك تحجب Tor. "
                            + "لم نبدّل الدولة دون علمك.",
                    "bootstrap timeout " + BOOTSTRAP_TIMEOUT_MS + "ms, exit="
                            + chosenCode);
        }
    };

    private TorSessionManager(Context context) {
        appContext = context.getApplicationContext();
    }

    static synchronized TorSessionManager get(Context context) {
        if (instance == null) instance = new TorSessionManager(context);
        return instance;
    }

    // ---- saved selection / disclosure ----

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String selectedCode(Context c) {
        String saved = prefs(c).getString(KEY_EXIT, TorConfig.DEFAULT_CODE);
        return TorConfig.isOffered(saved) ? saved.toUpperCase(Locale.ROOT)
                : TorConfig.DEFAULT_CODE;
    }

    static void setSelectedCode(Context c, String code) {
        if (!TorConfig.isOffered(code)) return;
        prefs(c).edit().putString(KEY_EXIT,
                code.toUpperCase(Locale.ROOT)).apply();
    }

    static boolean disclosureAccepted(Context c) {
        return prefs(c).getBoolean(KEY_DISCLOSURE, false);
    }

    static void setDisclosureAccepted(Context c, boolean accepted) {
        prefs(c).edit().putBoolean(KEY_DISCLOSURE, accepted).apply();
    }

    // ---- state for the UI ----

    void setListener(Listener listener) {
        this.listener = listener;
    }

    boolean isConnected() {
        return state == State.CONNECTED;
    }

    boolean isConnecting() {
        return state == State.STARTING_TOR || state == State.VERIFYING
                || state == State.STARTING_VPN;
    }

    boolean isActive() {
        return isConnected() || isConnecting();
    }

    boolean isDropped() {
        return dropped && state == State.IDLE;
    }

    ExitCountryChecker.Result exitResult() {
        return isConnected() ? exitResult : null;
    }

    String chosenCode() {
        return chosenCode;
    }

    String connectingLabel() {
        switch (state) {
            case STARTING_TOR:
                return "جارٍ تشغيل Tor وبناء دائرة خروج "
                        + TorConfig.arabicName(chosenCode)
                        + "… قد يأخذ دقيقة";
            case VERIFYING:
                return "جارٍ التحقق من دولة مخرج Tor الفعلية…";
            case STARTING_VPN:
                return "جارٍ إنشاء نفق Tor…";
            default:
                return "جارٍ الاتصال عبر Tor…";
        }
    }

    // ---- connect / disconnect ----

    void connect() {
        if (isActive()) return;
        chosenCode = selectedCode(appContext);
        dropped = false;
        exitResult = null;
        socksPort = -1;
        startedAtMs = System.currentTimeMillis();
        final int gen = ++generation;
        synchronized (log) {
            log.setLength(0);
        }
        appendLog("Tor connect requested, exit=" + chosenCode
                + " (ExitNodes {" + chosenCode.toLowerCase(Locale.ROOT)
                + "}, StrictNodes 1)");
        setState(State.STARTING_TOR);
        mainHandler.removeCallbacks(bootstrapTimeout);
        mainHandler.postDelayed(bootstrapTimeout, BOOTSTRAP_TIMEOUT_MS);
        executor.execute(() -> startTor(gen));
    }

    private void startTor(int gen) {
        try {
            // GeoIP data is required for ExitNodes {cc} selection.
            // tor-android 0.4.9.8 does not bundle it, so the build
            // fetches Tor's own geoip/geoip6 (pinned tag + SHA-256)
            // into assets; install them into private storage here.
            File geoIp = installGeoIpAsset("geoip");
            File geoIp6 = installGeoIpAsset("geoip6");
            String torrc = TorConfig.torrc(chosenCode,
                    geoIp == null ? null : geoIp.getAbsolutePath(),
                    geoIp6 == null ? null : geoIp6.getAbsolutePath());
            File torrcFile = TorService.getTorrc(appContext);
            File parent = torrcFile.getParentFile();
            if (parent != null) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            try (FileOutputStream out = new FileOutputStream(torrcFile)) {
                out.write(torrc.getBytes(StandardCharsets.UTF_8));
            }
            appendLog("torrc written:\n" + torrc.trim());
            if (gen != generation || state != State.STARTING_TOR) return;
            mainHandler.post(() -> {
                if (gen != generation || state != State.STARTING_TOR) return;
                try {
                    registerTorReceiver();
                    Intent intent = new Intent(appContext, TorService.class)
                            .setAction(TorService.ACTION_START);
                    appContext.startService(intent);
                    bound = appContext.bindService(
                            new Intent(appContext, TorService.class),
                            connection, Context.BIND_AUTO_CREATE);
                    appendLog("TorService start requested, bound=" + bound);
                    if (!bound) {
                        fail("تعذّر بدء خدمة Tor داخل التطبيق.",
                                "bindService returned false");
                    }
                } catch (Throwable t) {
                    // Includes UnsatisfiedLinkError on ABIs without
                    // libtor (x86): explicit failure, never a crash.
                    fail("تعذّر تشغيل Tor على هذا الجهاز.",
                            t.getClass().getSimpleName() + ": " + t.getMessage());
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "startTor failed", t);
            mainHandler.post(() -> {
                if (gen == generation) {
                    fail("تعذّر تجهيز Tor داخل التطبيق.",
                            t.getClass().getSimpleName() + ": " + t.getMessage());
                }
            });
        }
    }

    /** Copy a bundled GeoIP asset to private storage if stale. */
    private File installGeoIpAsset(String name) throws java.io.IOException {
        File dir = new File(appContext.getFilesDir(), "tor-geoip");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File target = new File(dir, name);
        long assetLength = -1;
        try (android.content.res.AssetFileDescriptor fd =
                     appContext.getAssets().openFd(name)) {
            assetLength = fd.getLength();
        } catch (Exception ignored) {
        }
        if (target.exists() && target.length() > 1_000_000L
                && (assetLength <= 0 || target.length() == assetLength)) {
            return target;
        }
        appendLog("installing GeoIP asset " + name);
        File tmp = new File(dir, name + ".tmp");
        try (InputStream in = appContext.getAssets().open(name);
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
        if (target.exists() && !target.delete()) {
            throw new java.io.IOException("cannot replace " + target);
        }
        if (!tmp.renameTo(target)) {
            throw new java.io.IOException("cannot install " + target);
        }
        return target;
    }

    private void registerTorReceiver() {
        if (receiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(TorService.ACTION_STATUS);
        filter.addAction(TorService.ACTION_ERROR);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(torReceiver, filter,
                    Context.RECEIVER_NOT_EXPORTED);
        } else {
            appContext.registerReceiver(torReceiver, filter);
        }
        receiverRegistered = true;
    }

    private void onTorCircuitEstablished() {
        if (state != State.STARTING_TOR) return;
        mainHandler.removeCallbacks(bootstrapTimeout);
        final int gen = generation;
        setState(State.VERIFYING);
        executor.execute(() -> {
            int port = waitForSocksPort(gen);
            if (gen != generation) return;
            if (port <= 0) {
                mainHandler.post(() -> fail(
                        "اشتغل Tor لكن منفذ SOCKS5 المحلي غير متاح، فقطعنا الاتصال.",
                        "getSocksPort stayed <= 0"));
                return;
            }
            socksPort = port;
            appendLog("Tor SOCKS5 port " + port);
            ExitCountryChecker.Result result = verifyExitBlocking(port);
            if (gen != generation) return;
            mainHandler.post(() -> onPreTunnelExitVerified(gen, result));
        });
    }

    private int waitForSocksPort(int gen) {
        long deadline = System.currentTimeMillis() + SOCKS_WAIT_MS;
        while (System.currentTimeMillis() < deadline && gen == generation) {
            TorService service = torService;
            if (service != null) {
                try {
                    int port = service.getSocksPort();
                    if (port > 0) return port;
                } catch (Exception ignored) {
                }
            }
            try {
                Thread.sleep(400L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return -1;
            }
        }
        return -1;
    }

    private void onPreTunnelExitVerified(int gen,
                                         ExitCountryChecker.Result result) {
        if (gen != generation || state != State.VERIFYING) return;
        TorConfig.ExitVerdict verdict = TorConfig.verdict(chosenCode,
                result == null ? null : result.countryCode);
        if (verdict == TorConfig.ExitVerdict.MISMATCH) {
            fail("مخرج Tor الفعلي "
                            + ExitCountryChecker.arabicName(
                                    result.countryCode, result.countryName)
                            + " وليس " + TorConfig.arabicName(chosenCode)
                            + "، فقطعنا الاتصال ولم نبدّل الدولة دون علمك.",
                    "exit mismatch chosen=" + chosenCode + " actual="
                            + result.countryCode + " ip=" + result.ip);
            return;
        }
        if (verdict == TorConfig.ExitVerdict.UNKNOWN) {
            fail("تعذّر التحقق من دولة مخرج Tor الفعلية، فقطعنا الاتصال "
                            + "حتى لا تتصل بمخرج غير مؤكد.",
                    "exit verification failed before TUN, chosen=" + chosenCode);
            return;
        }
        exitResult = result;
        appendLog("exit verified before TUN: " + result.countryCode
                + " ip=" + result.ip);
        setState(State.STARTING_VPN);
        try {
            TorVpnService.start(appContext, socksPort);
        } catch (Throwable t) {
            fail("تعذّر إنشاء نفق Tor على هذا الجهاز.",
                    t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    /** Called by TorVpnService once the TUN + hev tunnel are up. */
    static void onVpnServiceUp() {
        TorSessionManager self = instance;
        if (self != null) self.handleVpnServiceUp();
    }

    private void handleVpnServiceUp() {
        mainHandler.post(() -> {
            if (state != State.STARTING_VPN) return;
            appendLog("TUN up, verifying exit again");
            final int gen = generation;
            final int port = socksPort;
            executor.execute(() -> {
                ExitCountryChecker.Result result = verifyExitBlocking(port);
                if (gen != generation) return;
                mainHandler.post(() -> {
                    if (gen != generation || state != State.STARTING_VPN) return;
                    TorConfig.ExitVerdict verdict = TorConfig.verdict(
                            chosenCode,
                            result == null ? null : result.countryCode);
                    if (verdict != TorConfig.ExitVerdict.MATCH) {
                        String actual = result == null ? "غير مؤكد"
                                : ExitCountryChecker.arabicName(
                                        result.countryCode, result.countryName);
                        fail("بعد إنشاء النفق كان مخرج Tor الفعلي " + actual
                                        + " وليس "
                                        + TorConfig.arabicName(chosenCode)
                                        + "، فقطعنا الاتصال ولم نبدّل الدولة.",
                                "post-TUN exit verdict=" + verdict
                                        + " chosen=" + chosenCode
                                        + " actual=" + (result == null ? null
                                                : result.countryCode));
                        return;
                    }
                    exitResult = result;
                    appendLog("connected via Tor, exit=" + result.countryCode
                            + " ip=" + result.ip + ", took "
                            + ((System.currentTimeMillis() - startedAtMs) / 1000)
                            + "s");
                    saveDiagnostics("متصل عبر Tor");
                    setState(State.CONNECTED);
                });
            });
        });
    }

    /** Called by TorVpnService when the TUN/hev engine fails or dies. */
    static void onVpnServiceFailed(String technical) {
        TorSessionManager self = instance;
        if (self != null) {
            self.mainHandler.post(() -> {
                if (self.state == State.STARTING_VPN
                        || self.state == State.CONNECTED) {
                    self.fail("توقف نفق Tor، فقطعنا الاتصال حتى لا يمرّ "
                                    + "اتصالك دون حماية.",
                            "TorVpnService: " + technical);
                }
            });
        }
    }

    /** Called by TorVpnService when Android revokes the VPN. */
    static void onVpnRevoked() {
        TorSessionManager self = instance;
        if (self != null) {
            self.mainHandler.post(() -> {
                if (self.state != State.IDLE) {
                    self.fail("أوقف النظام اتصال VPN أو بدأ تطبيق آخر VPN، "
                                    + "فقطعنا Tor.",
                            "VpnService onRevoke");
                }
            });
        }
    }

    void disconnect() {
        if (state == State.IDLE && !dropped) return;
        appendLog("user disconnect");
        cleanup();
        dropped = false;
        saveDiagnostics("قطع المستخدم اتصال Tor");
        setState(State.IDLE);
    }

    private void fail(String reason, String technical) {
        if (state == State.IDLE) return;
        appendLog("FAILED: " + reason + " | " + technical);
        cleanup();
        dropped = true;
        saveDiagnostics("فشل اتصال Tor: " + reason);
        setState(State.IDLE);
        Listener l = listener;
        if (l != null) l.onFailure(reason, technical);
    }

    /** Stop TUN, Tor and callbacks; generation++ voids late results. */
    private void cleanup() {
        generation++;
        mainHandler.removeCallbacks(bootstrapTimeout);
        exitResult = null;
        socksPort = -1;
        if (receiverRegistered) {
            try {
                appContext.unregisterReceiver(torReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
        try {
            TorVpnService.stop(appContext);
        } catch (Throwable ignored) {
        }
        if (bound) {
            try {
                appContext.unbindService(connection);
            } catch (Exception ignored) {
            }
            bound = false;
        }
        torService = null;
        try {
            appContext.stopService(new Intent(appContext, TorService.class));
        } catch (Exception ignored) {
        }
    }

    // ---- exit verification through Tor SOCKS5 ----

    /**
     * Ask a no-key service which country the Tor exit IP appears in,
     * through Tor's own SOCKS5 port. Cloudflare trace by literal IP
     * first (no DNS lookup outside Tor), then ipwho.is. Three rounds;
     * null when unverifiable.
     */
    private ExitCountryChecker.Result verifyExitBlocking(int port) {
        Proxy proxy = new Proxy(Proxy.Type.SOCKS,
                new InetSocketAddress("127.0.0.1", port));
        StringBuilder errors = new StringBuilder();
        for (int round = 0; round < 3; round++) {
            if (round > 0) {
                try {
                    Thread.sleep(2_000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            ExitCountryChecker.Result r = ExitCountryChecker.parseTrace(
                    fetchViaProxy("https://1.1.1.1/cdn-cgi/trace", proxy,
                            errors, "trace"));
            if (r != null) return r;
            r = ExitCountryChecker.parse(
                    fetchViaProxy("https://ipwho.is/", proxy,
                            errors, "ipwho"));
            if (r != null) return r;
        }
        appendLog("exit verification errors: " + errors.toString().trim());
        return null;
    }

    private String fetchViaProxy(String url, Proxy proxy,
                                 StringBuilder errors, String tag) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection(proxy);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(15_000);
            conn.setRequestProperty("User-Agent",
                    "SudaVPN/" + AppVersion.cachedOrUnknown() + " (Android)");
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

    // ---- diagnostics ----

    private void appendLog(String line) {
        String stamp = new SimpleDateFormat("HH:mm:ss", Locale.ROOT)
                .format(new Date());
        synchronized (log) {
            log.append(stamp).append(' ').append(line).append('\n');
        }
        Log.i(TAG, line);
    }

    private void saveDiagnostics(String headline) {
        StringBuilder sb = new StringBuilder();
        sb.append(headline).append('\n');
        sb.append("المصدر: Tor المجاني (مدمج، لا يُباع)\n");
        sb.append("دولة الخروج المختارة: ")
                .append(TorConfig.arabicName(chosenCode))
                .append(" (").append(chosenCode).append(")\n");
        ExitCountryChecker.Result r = exitResult;
        if (r != null) {
            sb.append("المخرج الفعلي المتحقق: ").append(r.countryCode)
                    .append(" ip=").append(r.ip).append('\n');
        }
        sb.append("UDP: يُسقط داخل النفق (Tor TCP فقط)، DNS عبر Tor\n");
        synchronized (log) {
            sb.append(log);
        }
        DiagnosticsStore.save(appContext, sb.toString());
    }

    private void setState(State newState) {
        state = newState;
        Listener l = listener;
        if (l != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                l.onStateChanged();
            } else {
                mainHandler.post(l::onStateChanged);
            }
        }
    }
}
