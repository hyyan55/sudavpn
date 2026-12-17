package com.hayyan.sudavpn;

import android.content.Context;
import android.content.SharedPreferences;

import com.wireguard.config.BadConfigException;
import com.wireguard.config.Config;
import com.wireguard.config.Interface;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Stores the user's own imported WireGuard configuration locally. */
final class ConfigStore {
    private static final String PREFS = "sudavpn_config";
    private static final String KEY_CONFIG = "wg_config_text";
    private static final String KEY_DISCLOSURE = "disclosure_accepted";

    private ConfigStore() {}

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String savedText(Context c) {
        return prefs(c).getString(KEY_CONFIG, null);
    }

    static boolean hasConfig(Context c) {
        String t = savedText(c);
        return t != null && !t.trim().isEmpty();
    }

    static void save(Context c, String text) {
        prefs(c).edit().putString(KEY_CONFIG, text).apply();
    }

    static void delete(Context c) {
        prefs(c).edit().remove(KEY_CONFIG).apply();
    }

    static boolean disclosureAccepted(Context c) {
        return prefs(c).getBoolean(KEY_DISCLOSURE, false);
    }

    static void setDisclosureAccepted(Context c, boolean accepted) {
        prefs(c).edit().putBoolean(KEY_DISCLOSURE, accepted).apply();
    }

    /**
     * Parses and validates a WireGuard configuration with the real library
     * parser. Throws with a user-facing Arabic message when invalid.
     */
    static Config parseAndValidate(String text) throws Exception {
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("الصق نص الإعداد أولاً");
        }
        Config config;
        try {
            config = Config.parse(new ByteArrayInputStream(
                    text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    "الإعداد غير صالح: تأكد أنه إعداد WireGuard كامل فيه [Interface] و[Peer] ومفاتيح صحيحة");
        }
        if (config.getPeers().isEmpty()) {
            throw new IllegalArgumentException("الإعداد ناقص: لا يوجد قسم [Peer] (السيرفر)");
        }
        if (config.getInterface().getAddresses().isEmpty()) {
            throw new IllegalArgumentException("الإعداد ناقص: لا يوجد Address في قسم [Interface]");
        }
        return config;
    }

    /**
     * Returns a copy of the config with this app excluded from the tunnel,
     * so the app's own traffic (ads, quota checks) uses the real connection
     * and is not counted against the VPN quota.
     */
    static Config withSelfExcluded(Config original, String ownPackage) throws BadConfigException {
        Interface iface = original.getInterface();
        Interface.Builder builder = new Interface.Builder()
                .setKeyPair(iface.getKeyPair())
                .addAddresses(iface.getAddresses())
                .addDnsServers(iface.getDnsServers())
                .addDnsSearchDomains(iface.getDnsSearchDomains());
        if (iface.getListenPort().isPresent()) {
            builder.setListenPort(iface.getListenPort().get());
        }
        if (iface.getMtu().isPresent()) {
            builder.setMtu(iface.getMtu().get());
        }

        Set<String> included = new LinkedHashSet<>(iface.getIncludedApplications());
        if (!included.isEmpty()) {
            // Only listed apps use the tunnel; make sure we are not one of them.
            included.remove(ownPackage);
            if (!included.isEmpty()) {
                builder.includeApplications(included);
            } else {
                builder.excludeApplication(ownPackage);
            }
        } else {
            List<String> excluded = new ArrayList<>(iface.getExcludedApplications());
            if (!excluded.contains(ownPackage)) excluded.add(ownPackage);
            builder.excludeApplications(excluded);
        }

        return new Config.Builder()
                .setInterface(builder.build())
                .addPeers(original.getPeers())
                .build();
    }
}
