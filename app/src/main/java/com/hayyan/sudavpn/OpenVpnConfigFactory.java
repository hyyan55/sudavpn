package com.hayyan.sudavpn;

import com.tim.openvpn.configuration.OpenVPNConfig;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds an OpenVPNConfig from a decoded VPN Gate .ovpn text.
 *
 * Why the config text is normalized (diagnosed 2026-12-17 from a live
 * VPN Gate sample and the engine library sources):
 * - VPN Gate configs ship `cipher AES-128-CBC` + `data-ciphers
 *   AES-128-CBC`. The bundled OpenVPN3 core is started by the library
 *   with enableLegacyAlgorithms=false and non-preferred data-channel
 *   algorithms off, so it refuses CBC for the data channel
 *   ("bad cipher for data channel use"). Recent SoftEther servers
 *   (4.44+, 2025) support AEAD ciphers for OpenVPN, so we strip the
 *   CBC directives and offer AEAD only; servers too old for AEAD fail
 *   this attempt and the failover tries the next server.
 * - The config contains a bare `auth-user-pass` with no credentials
 *   and the library never calls provide_creds(). VPN Gate's public
 *   credentials are username "vpn" / password "vpn" (vpngate.net),
 *   embedded inline, which the OpenVPN3 core reads as embedded creds.
 * - Stability (v0.3.2, after a sudden drop on the user's phone):
 *   the old connect-retry-max 1 made the core give up after a single
 *   transient failure, and no keepalive was set, so a silent mobile
 *   network stall killed the tunnel with no recovery. Now: ping
 *   every 10s, restart after 60s of silence (v0.3.8: 180s left a
 *   dead tunnel hanging too long on the user's phone; 60s with a
 *   10s ping still tolerates brief mobile stalls and recovers
 *   faster), persist-tun/persist-key
 *   across restarts, reneg-sec 3600 with a generous 120s hand-window
 *   and 3600s tran-window so hourly rekeying does not drop the
 *   tunnel, and NO connect-retry-max so the core keeps retrying;
 *   the app-level attempt timeout still bounds the first connect
 *   so failover to another server stays fast.
 * - Routing (v0.3.4, user report: IP did not change): VPN Gate
 *   configs carry no redirect-gateway of their own and rely on the
 *   server push; if a volunteer server pushes no routes, the tunnel
 *   comes up with no default route and traffic keeps the real IP.
 *   We therefore strip any redirect-gateway/route-nopull/dhcp-option
 *   from the served text and add exactly one
 *   `redirect-gateway def1` (0.0.0.0/1 + 128.0.0.0/1 through the
 *   tunnel) plus explicit DNS servers, so all traffic and DNS go
 *   through the tunnel regardless of what the server pushes. The
 *   library installs the core's routes/DNS into the Android
 *   VpnService builder (addRoute/addDnsServer in OpenVPNService),
 *   verified in the 1.1.3 bytecode 2026-12-17.
 * Certificates and all other directives are kept exactly as served.
 */
final class OpenVpnConfigFactory {
    private OpenVpnConfigFactory() {}

    /**
     * Cipher profiles tried per server (v0.3.5, US failures on the
     * user's phone 2026-12-17: one server ended the engine after 1s
     * of handshake, two never answered). Profile 0 prefers
     * AES-128-GCM — the AEAD closest to the AES-128-CBC every VPN
     * Gate config ships, and the most widely supported by SoftEther
     * builds; profile 1 is the v0.3.1-v0.3.4 CHACHA20-POLY1305-first
     * order that connected to Japan. A handshake failure retries the
     * same server once with the other profile before failover.
     */
    static final int PROFILE_AES_GCM = 0;
    static final int PROFILE_CHACHA = 1;

    static String profileCipher(int profile) {
        return profile == PROFILE_CHACHA
                ? "CHACHA20-POLY1305" : "AES-128-GCM";
    }

    static String profileDataCiphers(int profile) {
        return profile == PROFILE_CHACHA
                ? "CHACHA20-POLY1305:AES-256-GCM:AES-128-GCM"
                : "AES-128-GCM:AES-256-GCM:CHACHA20-POLY1305";
    }

    static OpenVPNConfig fromOvpnText(String name, String ovpn) {
        return fromOvpnText(name, ovpn, PROFILE_AES_GCM);
    }

    static OpenVPNConfig fromOvpnText(String name, String ovpn, int profile) {
        if (ovpn == null || ovpn.trim().isEmpty()) {
            throw new IllegalArgumentException("إعداد السيرفر فارغ");
        }
        String host = null;
        Integer port = null;
        String proto = "tcp";
        String auth = "SHA1";
        boolean inBlock = false;
        for (String raw : ovpn.split("\\R")) {
            String line = raw.trim();
            if (line.startsWith("<") && !line.startsWith("</")) {
                inBlock = true;
                continue;
            }
            if (line.startsWith("</")) {
                inBlock = false;
                continue;
            }
            if (inBlock) continue;
            if (line.startsWith("remote ")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 2) host = parts[1];
                if (parts.length >= 3) {
                    try {
                        port = Integer.parseInt(parts[2]);
                    } catch (NumberFormatException ignored) {
                        // keep null; validated below
                    }
                }
                if (parts.length >= 4) proto = parts[3];
            } else if (line.startsWith("proto ")) {
                proto = line.substring(6).trim();
            } else if (line.startsWith("auth ")) {
                auth = line.substring(5).trim();
            }
        }
        if (host == null || host.isEmpty() || port == null) {
            throw new IllegalArgumentException("إعداد السيرفر ناقص: لا يوجد عنوان اتصال");
        }
        String type = proto.toLowerCase(Locale.ROOT).startsWith("udp")
                ? "udp" : "tcp";
        String ca = block(ovpn, "ca");
        String cert = block(ovpn, "cert");
        String key = block(ovpn, "key");
        String tlsCrypt = block(ovpn, "tls-crypt");
        if (ca.isEmpty()) {
            throw new IllegalArgumentException("إعداد السيرفر ناقص: لا توجد شهادة CA");
        }
        // The service uses `configuration` verbatim when present
        // (OpenVPNService: conf.configuration ?: conf.buildConfig()),
        // so the normalized text is what the core actually runs.
        return new OpenVPNConfig(
                name, host, port, type, profileCipher(profile), auth,
                ca, key, cert, tlsCrypt, normalize(ovpn, profile));
    }

    /** Pure text transform; unit-testable off-device. */
    static String normalize(String ovpn) {
        return normalize(ovpn, PROFILE_AES_GCM);
    }

    static String normalize(String ovpn, int profile) {
        StringBuilder out = new StringBuilder();
        boolean inBlock = false;
        boolean skipBlock = false;
        for (String raw : ovpn.split("\\R")) {
            String line = raw.trim();
            String lower = line.toLowerCase(Locale.ROOT);
            if (!inBlock && lower.startsWith("<") && !lower.startsWith("</")) {
                inBlock = true;
                // Embedded credentials are re-added below with the
                // public VPN Gate username/password.
                skipBlock = lower.startsWith("<auth-user-pass>");
                if (!skipBlock) out.append(raw).append('\n');
                continue;
            }
            if (inBlock) {
                if (lower.startsWith("</")) {
                    inBlock = false;
                    if (!skipBlock) out.append(raw).append('\n');
                    skipBlock = false;
                } else if (!skipBlock) {
                    out.append(raw).append('\n');
                }
                continue;
            }
            if (isDroppedDirective(lower)) continue;
            out.append(raw).append('\n');
        }
        // verb 5 (v0.4.0): engine log is now captured by
        // SudaVpnService.LoggingThread instead of being discarded
        // by the library's debug-gated logger, so raise verbosity
        // enough to see route/push/TLS detail in diagnostics.
        out.append("verb 5\n");
        out.append("cipher ").append(profileCipher(profile)).append("\n");
        out.append("data-ciphers ")
                .append(profileDataCiphers(profile)).append("\n");
        out.append("connect-retry 2 30\n");
        out.append("resolv-retry 30\n");
        // v0.3.9 root-cause fix («بيقطع ويتصل» 24-38s on two
        // Japan servers): in the OpenVPN3 core, ping/ping-restart
        // are PUSH-ONLY options (cliopt.hpp settings_pushonlyoptions:
        // "ping related options are pull only in v3"), so our local
        // ping/ping-restart lines never took effect — the values
        // SoftEther pushes governed, and when the volunteer server
        // sends no OpenVPN pings the core's pushed ping-restart
        // (~30s) kills the tunnel itself, every time, on every
        // server. pull-filter IS supported by the core
        // (PushedOptionsFilter in optfilt.hpp consumes route-nopull
        // and pull-filter), so ignore the pushed keepalive timers
        // entirely: no self-kill. Real drops are still detected
        // via engine state events + app auto-reconnect, and the
        // app sends real keepalive traffic through the tunnel
        // (OpenVpnSessionManager) so server/NAT idle timers do not
        // reap the session either.
        out.append("pull-filter ignore \"ping-restart\"\n");
        // v0.4.2: do NOT ignore pushed "ping". Until v0.4.1 both
        // ping and ping-restart were ignored, which removed the
        // core's own keepalive entirely and left only the app's
        // 15s DNS traffic to hold the session — if that traffic
        // is delayed (doze/screen-off) the volunteer's idle timer
        // can reap the session, looking like a sudden drop.
        // Keeping pushed ping lets the core send keepalives at
        // the server's own interval; ignoring ping-restart still
        // prevents the core self-killing on a silent server.
        out.append("pull-filter ignore \"inactive\"\n");
        out.append("pull-filter ignore \"keepalive\"\n");
        // MTU safety on mobile paths (v0.3.8, tunnel dropped after
        // 24s on the user's phone): both directives are supported
        // by the OpenVPN3 core (mssfix is in its option list;
        // tun-mtu is pushable/settable) and are client-side, so no
        // SoftEther server support is needed. Served copies are
        // stripped below so exactly one of each is present.
        out.append("tun-mtu 1400\n");
        out.append("mssfix 1350\n");
        out.append("persist-tun\n");
        out.append("persist-key\n");
        out.append("reneg-sec 3600\n");
        out.append("hand-window 120\n");
        out.append("tran-window 3600\n");
        out.append("tls-timeout 10\n");
        // All traffic + DNS through the tunnel, exactly once (any
        // served copies were stripped above), independent of push.
        // Local redirect-gateway/dhcp-option ARE honoured by the
        // OpenVPN3 core: cliopt.hpp aggregates them into push_base
        // (they are not in settings_pushonlyoptions like ping).
        // v0.4.0 belt-and-braces: SudaVpnService also forces
        // 0.0.0.0/0 (and ::/0 when IPv6 is in play) in the Android
        // tun builder itself, after the user's exit check returned
        // SD (real IP) while "connected" on v0.3.9.
        out.append("redirect-gateway def1\n");
        out.append("redirect-gateway def1 ipv6\n");
        out.append("dhcp-option DNS 1.1.1.1\n");
        out.append("dhcp-option DNS 8.8.8.8\n");
        out.append("<auth-user-pass>\nvpn\nvpn\n</auth-user-pass>\n");
        return out.toString();
    }

    /**
     * True when the normalized config handed to the engine really
     * carries the embedded VPN Gate credentials block (v0.4.1:
     * verified per attempt and unit-tested, after AUTH_FAILED on
     * the user's phone showed credentials were the suspect).
     */
    static boolean hasEmbeddedCredentials(String configText) {
        return configText != null
                && configText.contains(
                        "<auth-user-pass>\nvpn\nvpn\n</auth-user-pass>");
    }

    private static boolean isDroppedDirective(String lowerTrimmed) {
        String[] dropped = {
                "cipher ", "cipher\t", "data-ciphers", "keysize",
                "connect-retry", "resolv-retry", "auth-user-pass",
                "verb ", "verb\t", "keepalive", "ping", "ping-exit",
                "inactive", "persist-", "reneg-", "hand-window",
                "tran-window", "tls-timeout", "explicit-exit-notify",
                "redirect-gateway", "route-nopull", "dhcp-option",
                "block-outside-dns", "mssfix", "tun-mtu", "pull-filter",
                "link-mtu", "fragment"
        };
        for (String d : dropped) {
            if (lowerTrimmed.startsWith(d)) return true;
        }
        return lowerTrimmed.equals("verb");
    }

    /** Returns the whole <tag>...</tag> block, or "" when absent. */
    private static String block(String text, String tag) {
        Matcher m = Pattern.compile(
                "<" + tag + ">.*?</" + tag + ">",
                Pattern.DOTALL).matcher(text);
        return m.find() ? m.group() : "";
    }
}
