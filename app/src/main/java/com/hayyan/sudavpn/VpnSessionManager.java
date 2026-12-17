package com.hayyan.sudavpn;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.wireguard.android.backend.GoBackend;
import com.wireguard.android.backend.Statistics;
import com.wireguard.android.backend.Tunnel;
import com.wireguard.config.Config;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Owns the WireGuard tunnel session for the whole process, polls real
 * tunnel statistics every 2 seconds, feeds usage (rx+tx) into the local
 * quota engine, and disconnects when the daily quota is exhausted.
 */
final class VpnSessionManager {
    interface Listener {
        void onSessionChanged();
    }

    private static final long POLL_MS = 2000L;

    private static VpnSessionManager instance;

    private final Context appContext;
    private final GoBackend backend;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile boolean connected;
    private volatile boolean connecting;
    private volatile boolean disconnecting;
    private long lastTotalBytes;
    private Listener listener;

    private final Tunnel tunnel = new Tunnel() {
        @Override
        public String getName() {
            return "sudavpn";
        }

        @Override
        public void onStateChange(State newState) {
            connected = newState == State.UP;
            notifyListener();
        }
    };

    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            if (!connected) return;
            accountUsage();
            if (connected) mainHandler.postDelayed(this, POLL_MS);
        }
    };

    private VpnSessionManager(Context context) {
        appContext = context.getApplicationContext();
        backend = new GoBackend(appContext);
    }

    static synchronized VpnSessionManager get(Context context) {
        if (instance == null) instance = new VpnSessionManager(context);
        return instance;
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    boolean isConnected() {
        return connected;
    }

    boolean isConnecting() {
        return connecting;
    }

    /** Connects on a background thread; result is reported via toast + listener. */
    void connect(Config config) {
        if (connected || connecting) return;
        connecting = true;
        notifyListener();
        executor.execute(() -> {
            try {
                backend.setState(tunnel, Tunnel.State.UP, config);
                connected = true;
                lastTotalBytes = 0L;
                mainHandler.post(() -> {
                    connecting = false;
                    mainHandler.removeCallbacks(poller);
                    mainHandler.postDelayed(poller, POLL_MS);
                    notifyListener();
                });
            } catch (Exception e) {
                connected = false;
                mainHandler.post(() -> {
                    connecting = false;
                    Toast.makeText(appContext,
                            "فشل الاتصال: تأكد من صحة الإعداد ومن أن السيرفر يعمل",
                            Toast.LENGTH_LONG).show();
                    notifyListener();
                });
            }
        });
    }

    void disconnect(boolean quotaExhausted) {
        if ((!connected && !connecting) || disconnecting) return;
        disconnecting = true;
        // Final accounting before the tunnel goes down.
        accountUsage();
        connected = false;
        disconnecting = false;
        mainHandler.removeCallbacks(poller);
        executor.execute(() -> {
            try {
                backend.setState(tunnel, Tunnel.State.DOWN, null);
            } catch (Exception ignored) {
                // Tunnel already down; nothing else to do.
            }
            mainHandler.post(this::notifyListener);
        });
        if (quotaExhausted) {
            Toast.makeText(appContext,
                    "انتهت حصتك اليومية. شاهد إعلاناً لتحصل على +30MB أو انتظر تجدد الغد",
                    Toast.LENGTH_LONG).show();
        }
        notifyListener();
    }

    /** Reads real rx+tx from the tunnel and charges the delta to the quota. */
    private void accountUsage() {
        if (!connected) return;
        try {
            Statistics stats = backend.getStatistics(tunnel);
            long total = stats.totalRx() + stats.totalTx();
            long delta = total >= lastTotalBytes ? total - lastTotalBytes : total;
            lastTotalBytes = total;
            if (delta > 0) {
                long remaining = QuotaManager.addUsage(appContext, delta);
                notifyListener();
                if (remaining <= 0) {
                    disconnect(true);
                }
            }
        } catch (Exception ignored) {
            // Statistics are best-effort between polls; next poll retries.
        }
    }

    private void notifyListener() {
        Listener l = listener;
        if (l != null) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                l.onSessionChanged();
            } else {
                mainHandler.post(l::onSessionChanged);
            }
        }
    }
}
