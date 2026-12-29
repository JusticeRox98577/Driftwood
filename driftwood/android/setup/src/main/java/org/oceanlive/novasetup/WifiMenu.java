package org.oceanlive.novasetup;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.ScanResult;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * The Wi-Fi menu, shown while the car is offline: the networks in range, a password, Connect. Android 8.1 still lets an app
 * do this itself. Where it lists nothing (no location permission, location off), a button opens Android's own Wi-Fi settings.
 * The password goes to Android only; it is neither kept nor written anywhere.
 */
@SuppressWarnings("deprecation")
final class WifiMenu {
    private static final int LOOK_MS = 2_000, SCAN_MS = 10_000, JOIN_MS = 25_000, MOST = 8;

    final LinearLayout view;
    private final Activity a;
    private final Runnable onOnline;
    private final WifiManager wifi;
    private final LinearLayout rows;
    private final TextView note;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean running, asked;
    private long scanned, joining;
    private String joiningTo, open = "", listed = "";

    WifiMenu(Activity a, Runnable onOnline) {
        this.a = a;
        this.onOnline = onOnline;
        wifi = (WifiManager) a.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        view = new LinearLayout(a);
        view.setOrientation(LinearLayout.VERTICAL);
        rows = new LinearLayout(a);
        rows.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(a);
        scroll.addView(rows);
        note = text("", 18, SetupActivity.MUTED);
        note.setPadding(0, dp(10), 0, dp(10));
        view.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(380)));
        view.addView(note);
        TextView settings = text("Android's Wi-Fi settings", 18, SetupActivity.DEEP_SEA);
        settings.setPadding(0, dp(10), 0, dp(24));
        settings.setOnClickListener(v -> {
            try { a.startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); } catch (Exception e) { say("This screen has no Wi-Fi settings."); }
        });
        view.addView(settings);
    }

    /** Whether the car is on the internet now, by its own connection or Wi-Fi. When Android can't say: yes, so nobody is kept here. */
    static boolean online(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            NetworkCapabilities k = n == null ? null : cm.getNetworkCapabilities(n);
            return k != null && k.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Exception e) { return true; }
    }

    void start() {
        if (running) return;
        running = true;
        if (!maySee() && !asked) { asked = true; a.requestPermissions(new String[] { Manifest.permission.ACCESS_COARSE_LOCATION }, 1); }
        try { if (wifi != null && !wifi.isWifiEnabled()) wifi.setWifiEnabled(true); } catch (Exception ignored) { }
        look();
    }

    void stop() { running = false; main.removeCallbacksAndMessages(null); }

    private boolean maySee() { return a.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED; }

    private void look() {
        if (!running) return;
        if (online(a)) { stop(); onOnline.run(); return; }
        long now = System.currentTimeMillis();
        try {
            if (wifi != null && now - scanned >= SCAN_MS) { scanned = now; wifi.startScan(); }
            List<WifiNet> found = new ArrayList<>();
            if (wifi != null && maySee()) for (ScanResult r : wifi.getScanResults()) found.add(new WifiNet(r.SSID, WifiNet.lockOf(r.capabilities), r.level));
            show(WifiNet.list(found, MOST));
        } catch (Exception e) { show(new ArrayList<>()); }
        if (joiningTo != null) {
            if (joined(joiningTo)) { say("Connected to " + joiningTo + ". Waiting for the internet…"); joiningTo = null; }
            else if (now - joining > JOIN_MS) { say("Couldn't join " + joiningTo + ". Check the password and try again."); joiningTo = null; }
        }
        main.postDelayed(this::look, LOOK_MS);
    }

    private boolean joined(String name) {
        try {
            WifiInfo i = wifi.getConnectionInfo();
            return name.equals(WifiNet.unquote(i.getSSID())) && i.getSupplicantState() == SupplicantState.COMPLETED && i.getIpAddress() != 0;
        } catch (Exception e) { return false; }
    }

    /** Draws the list again only when it changed, so that a password being typed stays. */
    private void show(List<WifiNet> nets) {
        StringBuilder is = new StringBuilder(open);
        for (WifiNet n : nets) is.append('\n').append(n.key());
        if (!open.isEmpty() && rows.getChildCount() > 0) return;      // somebody is typing: a scan that misses the network must not take the field away
        if (is.toString().equals(listed) && rows.getChildCount() > 0) return;
        listed = is.toString();
        rows.removeAllViews();
        if (nets.isEmpty()) {
            rows.addView(text(maySee() ? "Looking for networks… Turn on your phone's hotspot if you're using it. If nothing shows up, use Android's Wi-Fi settings below."
                : "Android only lists networks for an app that may use the location. Allow it, or use Android's Wi-Fi settings below.", 20, SetupActivity.INK));
            if (!maySee()) {
                Button b = button("Show networks");
                b.setOnClickListener(v -> a.requestPermissions(new String[] { Manifest.permission.ACCESS_COARSE_LOCATION }, 1));
                rows.addView(b, below(dp(12)));
            }
            return;
        }
        for (WifiNet n : nets) rows.addView(row(n), below(dp(8)));
    }

    private View row(WifiNet n) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(14));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(SetupActivity.SHELL);
        box.setBackground(bg);
        TextView name = text(n.name + (n.lock == WifiNet.Lock.OPEN ? "  ·  open" : ""), 22, SetupActivity.INK);
        name.setGravity(Gravity.START);
        name.setMinHeight(dp(40));
        name.setGravity(Gravity.CENTER_VERTICAL);
        box.addView(name);
        box.setOnClickListener(v -> { open = open.equals(n.key()) ? "" : n.key(); listed = ""; rows.removeAllViews(); main.removeCallbacksAndMessages(null); look(); });
        if (!open.equals(n.key())) return box;
        EditText password = new EditText(a);
        password.setHint("Password");
        password.setTextSize(22);
        password.setTextColor(SetupActivity.INK);
        password.setHintTextColor(SetupActivity.MUTED);
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        password.setSaveEnabled(false);
        if (n.lock != WifiNet.Lock.OPEN) { box.addView(password, below(dp(8))); password.requestFocus(); }
        Button connect = button("Connect");
        connect.setOnClickListener(v -> connect(n, password.getText().toString()));
        box.addView(connect, below(dp(10)));
        return box;
    }

    private void connect(WifiNet n, String password) {
        String no = n.refuses(password);
        if (no != null) { say(no); return; }
        try {
            WifiConfiguration w = new WifiConfiguration();
            w.SSID = WifiNet.quote(n.name);
            if (n.lock == WifiNet.Lock.WPA) w.preSharedKey = WifiNet.quote(password);
            else {
                w.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                if (n.lock == WifiNet.Lock.WEP) { w.wepKeys[0] = WifiNet.quote(password); w.wepTxKeyIndex = 0; }
            }
            int id = wifi.addNetwork(w);
            // one saved by Android's settings or the car can't be changed by an app: it is used as it is
            if (id == -1) for (WifiConfiguration s : wifi.getConfiguredNetworks()) if (n.name.equals(WifiNet.unquote(s.SSID))) id = s.networkId;
            if (id == -1 || !wifi.enableNetwork(id, true)) { say("Android didn't take that network. Use Android's Wi-Fi settings."); return; }
            wifi.reconnect();
            joiningTo = n.name;
            joining = System.currentTimeMillis();
            open = "";
            say("Connecting to " + n.name + "…");
        } catch (Exception e) { say("Android didn't take that network. Use Android's Wi-Fi settings."); }
    }

    private void say(String s) { note.setText(s); }

    private TextView text(String s, int size, int colour) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(colour);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private Button button(String s) {
        Button b = ((SetupActivity) a).makeButton();
        b.setText(s);
        b.setTextSize(20);
        b.setMinWidth(dp(200));
        return b;
    }

    private LinearLayout.LayoutParams below(int gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = gap;
        return p;
    }

    private int dp(int v) { return Math.round(v * a.getResources().getDisplayMetrics().density); }
}
