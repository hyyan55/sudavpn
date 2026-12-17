package com.hayyan.sudavpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import com.tim.basevpn.state.ConnectionState;
import com.tim.openvpn.OpenVPNThreadv3;
import com.tim.openvpn.model.CIDRIP;
import com.tim.openvpn.service.IOpenVPNService;

import net.openvpn.ovpn3.ClientAPI_Event;
import net.openvpn.ovpn3.ClientAPI_LogInfo;
import net.openvpn.ovpn3.ClientAPI_ProvideCreds;
import net.openvpn.ovpn3.ClientAPI_Status;
import net.openvpn.ovpn3.ClientAPI_TransportStats;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * SudaVPN's own VpnService running the OpenVPN3 engine in-process
 * (v0.4.0 root overhaul). Until v0.3.9 the app used the tim06
 * library's OpenVPNService, and byte-code inspection of the 1.1.3
 * AAR (2026-12-17) proved three defects that together made the
 * «بيقطع ويتصل» drops undiagnosable and possibly caused them:
 *
 * 1. Every engine log line is discarded: OpenVPNLogger.d/e are
 *    BuildConfig.DEBUG-gated and the published AAR is a release
 *    build, so log()/event() output (reset / TLS / inactivity /
 *    server exit) never reached the app or logcat.
 * 2. trafficUpdate is never invoked by the library service
 *    (pollStatus only logs to the silenced logger), so the
 *    diagnostics tx/rx always read 0 even on a live tunnel.
 * 3. The library service runs in a separate ":openvpn" process
 *    behind AIDL; the app re-registered its state callback 1.5s
 *    into every attempt, and stop/start intents for failover
 *    raced across processes — a late STOP could kill the next
 *    attempt's engine seconds after it connected.
 *
 * On top of that, the user's 19:26 diagnostics showed the exit
 * check returning SD (his real IP) while "connected": whether the
 * default route was missing or the check completed during a drop
 * window, traffic must never silently bypass the tunnel. This
 * service therefore owns the tun builder and FORCES the routes:
 * 0.0.0.0/0 always, ::/0 whenever IPv6 is in play, DNS 1.1.1.1 +
 * 8.8.8.8 always — independent of what the core or the volunteer
 * server push. Every tun_builder callback and the exact installed
 * route list are written to EngineLog, so the next diagnostics
 * screenshot proves what was installed instead of guessing.
 *
 * The engine socket is protected (socket_protect -> protect(fd)),
 * so forcing the default route cannot loop the tunnel into itself.
 */
public class SudaVpnService extends VpnService implements IOpenVPNService {

    interface StateCallback {
        void onState(ConnectionState state);
        void onStopped();
        /** Server rejected the login (AUTH_FAILED event). */
        void onAuthFailed();
    }

    private static final String ACTION_START =
            "com.hayyan.sudavpn.action.START_OVPN";
    private static final String ACTION_STOP =
            "com.hayyan.sudavpn.action.STOP_OVPN";
    private static final String EXTRA_CONFIG = "config";
    private static final String EXTRA_LABEL = "label";
    private static final String CHANNEL_ID = "sudavpn_vpn";
    private static final int NOTIFICATION_ID = 4101;

    private static volatile StateCallback callback;
    private static volatile SudaVpnService instance;
    private static volatile LoggingThread engine;
    /**
     * Worker threads of replaced engines (v0.4.2). stopVPN() does
     * not join the old engine thread, and a new attempt starts
     * 900ms later in this same service: without this guard a late
     * DISCONNECTED / tun_builder callback from the OLD engine
     * could fail the NEW attempt or pollute its tun state —
     * a provable in-code race matching «يفصل بعد ثوانٍ». Callbacks
     * arriving on a stale worker thread are ignored; callbacks
     * from any other thread (the live engine) pass.
     */
    private static final java.util.Set<Thread> staleWorkers =
            java.util.Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<>());
    private volatile Thread engineWorker;

    // Tun state collected from engine callbacks, reset per engine.
    private String sessionLabel = "SudaVPN";
    private CIDRIP localIp;
    private String localIpv6;
    private int mtu = 1400;
    private String domain;
    private boolean rerouteV4;
    private boolean rerouteV6;
    private final List<String> dnsServers = new ArrayList<>();
    private final List<String[]> positiveRoutes = new ArrayList<>();
    private final List<String[]> excludedRoutes = new ArrayList<>();

    static void start(Context context, String configText, String label,
                      StateCallback stateCallback) {
        callback = stateCallback;
        Intent intent = new Intent(context, SudaVpnService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_CONFIG, configText)
                .putExtra(EXTRA_LABEL, label);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    static void stop(Context context) {
        SudaVpnService service = instance;
        if (service != null) {
            service.stopEngine();
            service.stopForeground(STOP_FOREGROUND_REMOVE);
            service.stopSelf();
        } else {
            // No live instance (e.g. process restarted): a STOP
            // intent is harmless and clears any stale service.
            try {
                context.startService(new Intent(context,
                        SudaVpnService.class).setAction(ACTION_STOP));
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Real core transport stats {bytesIn, bytesOut, packetsIn,
     * packetsOut}, or null when no engine is running. Replaces the
     * library AIDL trafficUpdate that was never invoked (tx/rx 0).
     */
    static long[] transportStats() {
        LoggingThread current = engine;
        if (current == null) return null;
        try {
            ClientAPI_TransportStats stats = current.transport_stats();
            if (stats == null) return null;
            return new long[]{stats.getBytesIn(), stats.getBytesOut(),
                    stats.getPacketsIn(), stats.getPacketsOut()};
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopEngine();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            String label = intent.getStringExtra(EXTRA_LABEL);
            sessionLabel = label != null ? label : "SudaVPN";
            startForegroundWithNotification();
            startEngine(intent.getStringExtra(EXTRA_CONFIG));
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        stopEngine();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onRevoke() {
        EngineLog.add("onRevoke: system revoked the VPN");
        stopEngine();
        StateCallback cb = callback;
        if (cb != null) cb.onState(ConnectionState.DISCONNECTED);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        super.onRevoke();
    }

    private synchronized void startEngine(String configText) {
        // Atomic replace: the previous engine is stopped by direct
        // reference in this process, so no late STOP intent from a
        // previous attempt can kill this attempt (v0.3.9 race).
        stopEngineLocked();
        resetTunState();
        if (configText == null || configText.trim().isEmpty()) {
            EngineLog.add("startEngine: empty config, not starting");
            StateCallback cb = callback;
            if (cb != null) cb.onState(ConnectionState.DISCONNECTED);
            return;
        }
        LoggingThread thread = new LoggingThread(this, configText);
        engine = thread;
        EngineLog.add("engine start: " + sessionLabel);
        Thread worker = new Thread(thread, "sudavpn-openvpn3");
        engineWorker = worker;
        worker.start();
    }

    private void stopEngine() {
        synchronized (this) {
            stopEngineLocked();
        }
    }

    private void stopEngineLocked() {
        LoggingThread current = engine;
        engine = null;
        if (engineWorker != null) {
            staleWorkers.add(engineWorker);
            engineWorker = null;
            // Keep only the most recent few stale workers.
            while (staleWorkers.size() > 4) {
                staleWorkers.remove(staleWorkers.iterator().next());
            }
        }
        if (current != null) {
            EngineLog.add("engine stop requested");
            try {
                current.stopVPN();
            } catch (Exception ignored) {
            }
        }
    }

    private void resetTunState() {
        localIp = null;
        localIpv6 = null;
        mtu = 1400;
        domain = null;
        rerouteV4 = false;
        rerouteV6 = false;
        dnsServers.clear();
        positiveRoutes.clear();
        excludedRoutes.clear();
    }

    private void startForegroundWithNotification() {
        NotificationManager nm = (NotificationManager)
                getSystemService(NOTIFICATION_SERVICE);
        if (nm != null && Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL_ID, "SudaVPN",
                    NotificationManager.IMPORTANCE_LOW));
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        Notification notification = builder
                .setContentTitle("SudaVPN")
                .setContentText(sessionLabel)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(pending)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    /** True when the caller is a replaced engine's worker. */
    private boolean staleCaller() {
        return staleWorkers.contains(Thread.currentThread());
    }

    // ---- IOpenVPNService: tun state collected from the core ----

    void noteReroute(boolean ipv4, boolean ipv6, long flags) {
        if (staleCaller()) return;
        rerouteV4 = ipv4;
        rerouteV6 = ipv6;
        EngineLog.add("tun_builder_reroute_gw ipv4=" + ipv4
                + " ipv6=" + ipv6 + " flags=" + flags);
    }

    @Override
    public void setMtu(int mtu) {
        if (staleCaller()) return;
        if (mtu > 0) this.mtu = mtu;
    }

    @Override
    public void addDNS(String dns) {
        if (staleCaller()) return;
        if (dns != null && !dns.isEmpty() && !dnsServers.contains(dns)) {
            dnsServers.add(dns);
        }
    }

    @Override
    public void addRoute(CIDRIP route, boolean included) {
        if (staleCaller()) return;
        if (route == null) return;
        String[] entry = {route.getIp(), String.valueOf(route.getLen())};
        (included ? positiveRoutes : excludedRoutes).add(entry);
        EngineLog.add("addRoute " + entry[0] + "/" + entry[1]
                + (included ? " via-tun" : " excluded"));
    }

    @Override
    public void addRoute(String dest, String mask, String gateway,
                         String device) {
        if (staleCaller()) return;
        if (dest == null) return;
        int prefix = maskToPrefix(mask);
        boolean viaTun = "vpnservice-tun".equals(device)
                || "vpn_gateway".equals(gateway)
                || "127.0.0.1".equals(gateway);
        String[] entry = {dest, String.valueOf(prefix)};
        (viaTun ? positiveRoutes : excludedRoutes).add(entry);
        EngineLog.add("addRoute " + dest + "/" + prefix
                + " gw=" + gateway + " dev=" + device
                + (viaTun ? " via-tun" : " excluded"));
    }

    @Override
    public void addRoutev6(String network, String device) {
        if (staleCaller()) return;
        if (network == null) return;
        String[] parts = network.split("/");
        String addr = parts[0];
        String prefix = parts.length > 1 ? parts[1] : "128";
        boolean viaTun = "vpnservice-tun".equals(device)
                || "tun".equals(device);
        String[] entry = {addr, prefix};
        (viaTun ? positiveRoutes : excludedRoutes).add(entry);
        EngineLog.add("addRoutev6 " + network + " dev=" + device
                + (viaTun ? " via-tun" : " excluded"));
    }

    @Override
    public void setDomain(String domain) {
        if (staleCaller()) return;
        this.domain = domain;
    }

    @Override
    public boolean addHttpProxy(String host, int port) {
        EngineLog.add("addHttpProxy ignored: " + host + ":" + port);
        return false;
    }

    @Override
    public void setLocalIP(CIDRIP ip) {
        if (staleCaller()) return;
        localIp = ip;
        if (ip != null) {
            EngineLog.add("setLocalIP " + ip.getIp() + "/" + ip.getLen());
        }
    }

    @Override
    public void setLocalIPv6(String ip) {
        if (staleCaller()) return;
        localIpv6 = ip;
        EngineLog.add("setLocalIPv6 " + ip);
    }

    @Override
    public boolean protectFd(int fd) {
        boolean ok = protect(fd);
        if (!ok) EngineLog.add("protect(fd) FAILED for fd=" + fd);
        return ok;
    }

    @Override
    public void trigger_sso(String url) {
        EngineLog.add("trigger_sso ignored: " + url);
    }

    @Override
    public ContentResolver getCtResolver() {
        return getContentResolver();
    }

    @Override
    public ConnectivityManager getConnectivityManager() {
        return (ConnectivityManager)
                getSystemService(CONNECTIVITY_SERVICE);
    }

    @Override
    public void openvpnStopped() {
        if (staleCaller()) {
            EngineLog.add("openvpnStopped from stale engine ignored");
            return;
        }
        EngineLog.add("openvpnStopped");
        StateCallback cb = callback;
        if (cb != null) cb.onStopped();
    }

    @Override
    public void updateStateThread(ConnectionState state) {
        if (staleCaller()) return;
        StateCallback cb = callback;
        if (cb != null && state != null) cb.onState(state);
    }

    /**
     * Build the tun interface with FORCED default routes. Whatever
     * the core/server pushed, all IPv4 traffic (and IPv6 whenever
     * IPv6 is in play) enters the tunnel; the installed list is
     * logged verbatim for diagnostics proof.
     */
    @Override
    public ParcelFileDescriptor openTun() {
        if (staleCaller()) {
            EngineLog.add("openTun from stale engine ignored");
            return null;
        }
        if (localIp == null) {
            EngineLog.add("openTun FAILED: no local IP from core");
            return null;
        }
        Builder builder = new Builder();
        builder.setSession(sessionLabel);
        builder.setMtu(mtu > 0 ? mtu : 1400);
        builder.setBlocking(true);
        List<String> installed = new ArrayList<>();
        try {
            int len = Math.max(0, Math.min(32, localIp.getLen()));
            builder.addAddress(localIp.getIp(), len);
            installed.add("address " + localIp.getIp() + "/" + len);
        } catch (Exception e) {
            EngineLog.add("openTun FAILED addAddress: " + e);
            return null;
        }
        boolean haveV6 = false;
        if (localIpv6 != null && !localIpv6.isEmpty()) {
            try {
                String[] parts = localIpv6.split("/");
                int prefix = parts.length > 1
                        ? Integer.parseInt(parts[1]) : 128;
                builder.addAddress(parts[0],
                        Math.max(0, Math.min(128, prefix)));
                installed.add("address6 " + localIpv6);
                haveV6 = true;
            } catch (Exception e) {
                EngineLog.add("addAddress6 failed: " + e);
            }
        }
        // DNS: core-pushed first, then our forced pair, deduped.
        Set<String> dns = new LinkedHashSet<>(dnsServers);
        dns.add("1.1.1.1");
        dns.add("8.8.8.8");
        for (String server : dns) {
            try {
                builder.addDnsServer(server);
                installed.add("dns " + server);
            } catch (Exception e) {
                EngineLog.add("addDnsServer " + server + " failed: " + e);
            }
        }
        if (domain != null && !domain.isEmpty()) {
            try {
                builder.addSearchDomain(domain);
            } catch (Exception ignored) {
            }
        }
        // Forced default routes — the root fix for traffic bypass.
        Set<String> seenRoutes = new LinkedHashSet<>();
        addRouteLogged(builder, installed, seenRoutes, "0.0.0.0", 0);
        if (haveV6 || rerouteV6) {
            addRouteLogged(builder, installed, seenRoutes, "::", 0);
        } else {
            EngineLog.add("no IPv6 address/reroute from core;"
                    + " ::/0 not installed");
        }
        for (String[] route : positiveRoutes) {
            try {
                addRouteLogged(builder, installed, seenRoutes,
                        route[0], Integer.parseInt(route[1]));
            } catch (Exception e) {
                EngineLog.add("addRoute " + route[0] + "/" + route[1]
                        + " failed: " + e);
            }
        }
        int excludesApplied = 0;
        for (String[] route : excludedRoutes) {
            if (Build.VERSION.SDK_INT < 33) break;
            // Never exclude the default route itself.
            if ("0.0.0.0".equals(route[0]) && "0".equals(route[1])) {
                continue;
            }
            try {
                builder.excludeRoute(new IpPrefix(
                        InetAddress.getByName(route[0]),
                        Integer.parseInt(route[1])));
                installed.add("exclude " + route[0] + "/" + route[1]);
                excludesApplied++;
            } catch (Exception e) {
                EngineLog.add("excludeRoute " + route[0] + "/"
                        + route[1] + " failed: " + e);
            }
        }
        if (!excludedRoutes.isEmpty() && excludesApplied == 0) {
            EngineLog.add("excluded routes not applied ("
                    + excludedRoutes.size() + ", SDK "
                    + Build.VERSION.SDK_INT + ")");
        }
        builder.setUnderlyingNetworks(null);
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);
        ParcelFileDescriptor pfd = builder.establish();
        EngineLog.add("tun established=" + (pfd != null)
                + " mtu=" + mtu + " routes: "
                + String.join(", ", installed));
        return pfd;
    }

    private static void addRouteLogged(Builder builder,
                                       List<String> installed,
                                       Set<String> seen,
                                       String addr, int prefix) {
        String key = addr + "/" + prefix;
        if (!seen.add(key)) return;
        builder.addRoute(addr, prefix);
        installed.add("route " + key);
    }

    /** Pure netmask -> prefix length; unit-testable off-device. */
    static int maskToPrefix(String mask) {
        if (mask == null || mask.isEmpty()) return 32;
        if (!mask.contains(".")) {
            try {
                return Integer.parseInt(mask);
            } catch (NumberFormatException e) {
                return 32;
            }
        }
        int prefix = 0;
        for (String octet : mask.split("\\.")) {
            try {
                prefix += Integer.bitCount(Integer.parseInt(octet));
            } catch (NumberFormatException e) {
                return 32;
            }
        }
        return prefix;
    }

    /**
     * Engine thread capturing everything the library discarded:
     * core log lines, events with their info/error flags, and
     * every tun_builder callback, into EngineLog.
     */
    static final class LoggingThread extends OpenVPNThreadv3 {
        private final SudaVpnService service;

        LoggingThread(SudaVpnService service, String configText) {
            super(service, configText);
            this.service = service;
        }

        /**
         * v0.4.1 root fix: the user's 19:41 engine log showed
         * AUTH_FAILED right after PUSH_REQUEST on Romania opengw.
         * The tim06 thread never calls provide_creds() (verified
         * in the 1.1.3 bytecode: run() is setConfig()+connect()
         * only), so the core relied solely on the inline
         * <auth-user-pass> block. OpenVPN3's documented contract
         * (ovpncli.hpp) is eval_config() then provide_creds()
         * before connect(); setConfig() inside run() already did
         * eval_config by the time connect() is invoked, so this
         * override is exactly the documented injection point.
         * VPN Gate's public credentials are sent both ways now:
         * inline block in the config text AND provide_creds.
         * Only the fact of sending is logged, never the values.
         */
        @Override
        public ClientAPI_Status connect() {
            try {
                ClientAPI_ProvideCreds creds =
                        new ClientAPI_ProvideCreds();
                creds.setUsername("vpn");
                creds.setPassword("vpn");
                creds.setCachePassword(true);
                ClientAPI_Status status = provide_creds(creds);
                EngineLog.add("بيانات الاعتماد مرسلة للمحرك"
                        + " (provide_creds قبل connect)"
                        + (status != null && status.getError()
                                ? " — حالة: " + status.getStatus()
                                        + " " + status.getMessage()
                                : " — قبلها المحرك"));
            } catch (Exception e) {
                EngineLog.add("provide_creds failed: " + e);
            }
            return super.connect();
        }

        boolean isStale() {
            return engine != this;
        }

        @Override
        public void log(ClientAPI_LogInfo info) {
            if (info != null) {
                EngineLog.add((isStale() ? "[stale] " : "")
                        + info.getText());
            }
            if (!isStale()) super.log(info);
        }

        @Override
        public void event(ClientAPI_Event event) {
            if (isStale()) {
                if (event != null) {
                    EngineLog.add("[stale] EVENT " + event.getName()
                            + " ignored");
                }
                return;
            }
            if (event != null) {
                if ("AUTH_FAILED".equals(event.getName())) {
                    StateCallback cb = callback;
                    if (cb != null) cb.onAuthFailed();
                }
                EngineLog.add("EVENT " + event.getName()
                        + (event.getInfo() != null
                                && !event.getInfo().isEmpty()
                                ? " " + event.getInfo() : "")
                        + (event.getError() ? " [error]" : "")
                        + (event.getFatal() ? " [fatal]" : ""));
            }
            super.event(event);
        }

        @Override
        public boolean tun_builder_reroute_gw(boolean ipv4, boolean ipv6,
                                              long flags) {
            service.noteReroute(ipv4, ipv6, flags);
            return super.tun_builder_reroute_gw(ipv4, ipv6, flags);
        }

        @Override
        public boolean tun_builder_add_route(String address,
                                             int prefixLength, int metric,
                                             boolean ipv6) {
            EngineLog.add("tun_builder_add_route " + address + "/"
                    + prefixLength + " metric=" + metric
                    + " ipv6=" + ipv6);
            return super.tun_builder_add_route(address, prefixLength,
                    metric, ipv6);
        }

        @Override
        public boolean tun_builder_exclude_route(String address,
                                                 int prefixLength,
                                                 int metric, boolean ipv6) {
            EngineLog.add("tun_builder_exclude_route " + address + "/"
                    + prefixLength + " ipv6=" + ipv6);
            return super.tun_builder_exclude_route(address, prefixLength,
                    metric, ipv6);
        }

        @Override
        public boolean tun_builder_add_address(String address,
                                               int prefixLength,
                                               String gateway,
                                               boolean ipv6,
                                               boolean net30) {
            EngineLog.add("tun_builder_add_address " + address + "/"
                    + prefixLength + " gw=" + gateway
                    + " ipv6=" + ipv6);
            return super.tun_builder_add_address(address, prefixLength,
                    gateway, ipv6, net30);
        }

        @Override
        public boolean tun_builder_add_dns_server(String address,
                                                  boolean ipv6) {
            EngineLog.add("tun_builder_add_dns_server " + address);
            return super.tun_builder_add_dns_server(address, ipv6);
        }

        @Override
        public int tun_builder_establish() {
            int fd = super.tun_builder_establish();
            EngineLog.add("tun_builder_establish fd=" + fd);
            return fd;
        }

        @Override
        public boolean tun_builder_persist() {
            // Fresh tun + forced routes on every (re)connect; a
            // persisted tun could keep stale routes across servers.
            EngineLog.add("tun_builder_persist -> false (fresh tun)");
            return false;
        }

        @Override
        public boolean pause_on_connection_timeout() {
            // Library returns true: the core pauses on timeout and
            // nothing resumes it — a silent zombie tunnel. False
            // makes the core end/reconnect, which the manager's
            // auto-reconnect and flap skip already handle visibly.
            EngineLog.add("pause_on_connection_timeout -> false");
            return false;
        }
    }
}
