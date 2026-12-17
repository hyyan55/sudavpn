package com.hayyan.sudavpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import hev.htproxy.TProxyService;

/**
 * VpnService for the embedded Tor path (v0.5.0).
 *
 * Establishes a TUN that captures all IPv4 and IPv6 traffic and hands
 * it to hev-socks5-tunnel, which forwards TCP to Tor's local SOCKS5
 * port. SudaVPN's own package is disallowed from the tunnel so Tor's
 * own relay connections (and the exit-IP verification) reach the real
 * network instead of looping into the TUN.
 *
 * UDP has no path out: Tor carries TCP only, so UDP packets entering
 * the TUN are rejected at the SOCKS5 layer and dropped - they never
 * leak onto the real network. DNS goes to the mapdns address and is
 * resolved through Tor.
 */
public class TorVpnService extends VpnService {
    private static final String TAG = "SudaTorVpn";
    static final String ACTION_START = "com.hayyan.sudavpn.TOR_START";
    static final String ACTION_STOP = "com.hayyan.sudavpn.TOR_STOP";
    static final String EXTRA_SOCKS_PORT = "socks_port";
    private static final String CHANNEL_ID = "sudavpn_tor";
    private static final int NOTIFICATION_ID = 4203;

    private static volatile TorVpnService instance;
    private ParcelFileDescriptor tun;
    private Thread hevThread;
    private volatile boolean running;
    private volatile boolean stopping;

    static boolean isRunning() {
        TorVpnService s = instance;
        return s != null && s.running;
    }

    static void start(Context context, int socksPort) {
        Intent intent = new Intent(context, TorVpnService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_SOCKS_PORT, socksPort);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    static void stop(Context context) {
        TorVpnService s = instance;
        if (s != null) {
            s.stopTunnel();
            s.stopSelf();
        } else {
            context.stopService(new Intent(context, TorVpnService.class));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopTunnel();
            stopSelf();
            return START_NOT_STICKY;
        }
        int socksPort = intent == null ? -1 : intent.getIntExtra(EXTRA_SOCKS_PORT, -1);
        startForeground(NOTIFICATION_ID, buildNotification());
        if (socksPort <= 0) {
            TorSessionManager.onVpnServiceFailed("منفذ SOCKS5 غير صالح");
            stopSelf();
            return START_NOT_STICKY;
        }
        stopping = false;
        try {
            establishTunnel(socksPort);
            TorSessionManager.onVpnServiceUp();
        } catch (Exception e) {
            Log.e(TAG, "establish failed", e);
            TorSessionManager.onVpnServiceFailed(String.valueOf(e.getMessage()));
            stopTunnel();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void establishTunnel(int socksPort) throws IOException {
        Builder builder = new Builder();
        builder.setSession("SudaVPN Tor");
        builder.setMtu(1500);
        builder.addAddress("198.18.0.1", 32);
        builder.addRoute("0.0.0.0", 0);
        builder.addAddress("fc00::1", 128);
        builder.addRoute("::", 0);
        builder.addDnsServer("198.18.0.2");
        // Tor itself lives in this app: its relay connections must use
        // the real network, not loop back into the TUN.
        try {
            builder.addDisallowedApplication(getPackageName());
        } catch (Exception ignored) {
        }
        builder.setBlocking(true);
        tun = builder.establish();
        if (tun == null) throw new IOException("تعذّر إنشاء واجهة VPN");

        File config = new File(getFilesDir(), "hev-tor.yml");
        try (FileOutputStream out = new FileOutputStream(config)) {
            out.write(TorConfig.hevConfig(socksPort).getBytes(StandardCharsets.UTF_8));
        }
        running = true;
        final int fd = tun.getFd();
        final String path = config.getAbsolutePath();
        hevThread = new Thread(() -> {
            boolean ok = false;
            try {
                ok = TProxyService.TProxyStartService(path, fd);
            } catch (Throwable t) {
                Log.e(TAG, "hev start failed", t);
            }
            Log.i(TAG, "hev exited ok=" + ok);
            if (!stopping) {
                // hev stopped while we believed the tunnel was up:
                // fail explicitly instead of silently leaking.
                TorSessionManager.onVpnServiceFailed("توقف محرك النفق فجأة");
            }
        }, "hev-tor");
        hevThread.start();
    }

    private synchronized void stopTunnel() {
        stopping = true;
        running = false;
        try {
            TProxyService.TProxyStopService();
        } catch (Throwable ignored) {
        }
        if (tun != null) {
            try {
                tun.close();
            } catch (IOException ignored) {
            }
            tun = null;
        }
        if (hevThread != null) {
            hevThread.interrupt();
            hevThread = null;
        }
        stopForeground(true);
    }

    @Override
    public void onRevoke() {
        TorSessionManager.onVpnRevoked();
        stopTunnel();
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopTunnel();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "SudaVPN Tor", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(channel);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return builder
                .setContentTitle("SudaVPN — Tor المجاني")
                .setContentText("متصل عبر شبكة Tor")
                .setSmallIcon(R.drawable.ic_shield)
                .setContentIntent(pending)
                .setOngoing(true)
                .build();
    }
}
