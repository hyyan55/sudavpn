package com.hayyan.sudavpn;

import com.tim.openvpn.configuration.OpenVPNConfig;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds an OpenVPNConfig from a decoded VPN Gate .ovpn text.
 * The library's own OpenVPNConfigParser crashes on configs without a
 * <tls-crypt> block (all VPN Gate configs), so we parse the fields
 * ourselves: remote host/port/proto, cipher, auth, and the embedded
 * <ca>/<cert>/<key> blocks. Pure Java so it can be unit-tested off-device.
 */
final class OpenVpnConfigFactory {
    private OpenVpnConfigFactory() {}

    static OpenVPNConfig fromOvpnText(String name, String ovpn) {
        if (ovpn == null || ovpn.trim().isEmpty()) {
            throw new IllegalArgumentException("إعداد السيرفر فارغ");
        }
        String host = null;
        Integer port = null;
        String proto = "tcp";
        String cipher = "AES-128-CBC";
        String auth = "SHA1";
        for (String raw : ovpn.split("\\R")) {
            String line = raw.trim();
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
            } else if (line.startsWith("cipher ")) {
                cipher = line.substring(7).trim();
            } else if (line.startsWith("auth ")) {
                auth = line.substring(5).trim();
            }
        }
        if (host == null || host.isEmpty() || port == null) {
            throw new IllegalArgumentException("إعداد السيرفر ناقص: لا يوجد عنوان اتصال");
        }
        String type = proto.toLowerCase(java.util.Locale.ROOT).startsWith("udp")
                ? "udp" : "tcp";
        String ca = block(ovpn, "ca");
        String cert = block(ovpn, "cert");
        String key = block(ovpn, "key");
        String tlsCrypt = block(ovpn, "tls-crypt");
        if (ca.isEmpty()) {
            throw new IllegalArgumentException("إعداد السيرفر ناقص: لا توجد شهادة CA");
        }
        return new OpenVPNConfig(
                name, host, port, type, cipher, auth,
                ca, key, cert, tlsCrypt, ovpn);
    }

    /** Returns the whole <tag>...</tag> block, or "" when absent. */
    private static String block(String text, String tag) {
        Matcher m = Pattern.compile(
                "<" + tag + ">.*?</" + tag + ">",
                Pattern.DOTALL).matcher(text);
        return m.find() ? m.group() : "";
    }
}
