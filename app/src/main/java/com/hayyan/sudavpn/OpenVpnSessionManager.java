package com.hayyan.sudavpn;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.tim.basevpn.connection.VpnServiceConnection;
import com.tim.basevpn.state.ConnectionState;
import com.tim.openvpn.configuration.OpenVPNConfig;
import com.tim.openvpn.service.OpenVPNService;

import java.util.Collections;

import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.Dispatchers;

/**
 * VPN Gate connection through the bundled OpenVPN engine
 * (io.github.tim06:openvpn, carrying ics-openvpn GPLv2 code and the
 * OpenVPN3 AGPLv3 core; SudaVPN is published under AGPLv3 — see
 * LICENSE and NOTICE). Real states only: connecting, connected, or
 * failed with an Arabic reason. No data cap on VPN Gate servers.
 */
final class OpenVpnSessionManager {
    interface Listener {
        void onStateChanged();
        void onFailure(String arabicReason);
    }

    private static final long CONNECT_TIMEOUT_MS = 60_000;
    private static OpenVpnSessionManager instance;

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private VpnServiceConnection connection;
    private ConnectionState state = ConnectionState.DISCONNECTED;
    private Listener listener;
    private boolean userStopped;

    private final Runnable timeout = () -> {
        if (state == ConnectionState.CONNECTING) {
            stopInternal();
            state = ConnectionState.DISCONNECTED;
            notifyFailure("لم يستجب السيرفر خلال دقيقة. جرّب سيرفراً آخر من القائمة.");
            notifyListener();
        }
    };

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

    void connect(OpenVPNConfig config) {
        userStopped = false;
        state = ConnectionState.CONNECTING;
        notifyListener();
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, CONNECT_TIMEOUT_MS);
        ensureConnection().start(config, Collections.emptySet(), null);
    }

    void disconnect() {
        userStopped = true;
        main.removeCallbacks(timeout);
        stopInternal();
        state = ConnectionState.DISCONNECTED;
        notifyListener();
    }

    private void stopInternal() {
        if (connection != null) {
            connection.stop();
        } else {
            OpenVPNService.Companion.stopService(appContext);
        }
    }

    private VpnServiceConnection ensureConnection() {
        if (connection == null) {
            CoroutineScope scope = CoroutineScopeKt.CoroutineScope(
                    Dispatchers.getMain());
            connection = new VpnServiceConnection(
                    appContext, OpenVPNService.class,
                    newState -> {
                        main.post(() -> onEngineState(newState));
                        return kotlin.Unit.INSTANCE;
                    },
                    scope) {};
        }
        return connection;
    }

    private void onEngineState(ConnectionState newState) {
        ConnectionState previous = state;
        state = newState;
        if (newState == ConnectionState.CONNECTED) {
            main.removeCallbacks(timeout);
        } else if (newState == ConnectionState.DISCONNECTED
                && previous == ConnectionState.CONNECTING && !userStopped) {
            main.removeCallbacks(timeout);
            notifyFailure("فشل الاتصال بالسيرفر. قد يكون متوقفاً أو مزدحماً، "
                    + "جرّب سيرفراً آخر من القائمة.");
        } else if (newState == ConnectionState.PERMISSION_NOT_GRANTED
                && !userStopped) {
            main.removeCallbacks(timeout);
            state = ConnectionState.DISCONNECTED;
            notifyFailure("بدون موافقة النظام على VPN لا يمكن الاتصال.");
        }
        notifyListener();
    }

    private void notifyListener() {
        if (listener != null) listener.onStateChanged();
    }

    private void notifyFailure(String reason) {
        if (listener != null) listener.onFailure(reason);
    }
}
