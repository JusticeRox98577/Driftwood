package org.oceanlive.novasetup;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** One Wi-Fi network in range, and the pure parts of the Wi-Fi menu (WifiMenu). */
final class WifiNet {
    enum Lock { OPEN, WEP, WPA }

    final String name;
    final Lock lock;
    /** Signal strength in dBm. */
    final int level;

    WifiNet(String name, Lock lock, int level) { this.name = name; this.lock = lock; this.level = level; }

    String key() { return lock + "|" + name; }

    /** The kind of lock from Android's scan result ("[WPA2-PSK-CCMP][ESS]"). */
    static Lock lockOf(String capabilities) {
        String c = capabilities == null ? "" : capabilities.toUpperCase(Locale.ROOT);
        if (c.contains("WEP")) return Lock.WEP;
        return c.contains("WPA") || c.contains("PSK") || c.contains("SAE") ? Lock.WPA : Lock.OPEN;
    }

    /** At most [most] networks, strongest first, one per name and lock; hidden ones have no name and are left out. */
    static List<WifiNet> list(List<WifiNet> found, int most) {
        List<WifiNet> sorted = new ArrayList<>(found), out = new ArrayList<>();
        sorted.sort((a, b) -> b.level - a.level);
        List<String> seen = new ArrayList<>();
        for (WifiNet n : sorted) {
            if (n.name == null || n.name.trim().isEmpty() || seen.contains(n.key())) continue;
            seen.add(n.key());
            if (out.size() < most) out.add(n);
        }
        return out;
    }

    /** What is wrong with [password] for this network, or null. */
    String refuses(String password) {
        if (lock == Lock.OPEN) return null;
        if (password.isEmpty()) return "Enter the password.";
        return lock == Lock.WPA && password.length() < 8 ? "Wi-Fi passwords are at least 8 characters." : null;
    }

    static String quote(String s) { return "\"" + s + "\""; }

    static String unquote(String s) {
        if (s == null) return "";
        return s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }
}
