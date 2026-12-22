package org.oceanlive.novasetup;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * One screen: "Install Nova". Downloads the newest public Nova for the Ocean's screen, checks the file's SHA-256
 * against the server's and its signing certificate against Ocean Live's release key (pinned here), then hands it to
 * Android's own install screen. Nothing is installed without that screen.
 * If the update API can't be reached or read, it falls back to oceanlive.org/latest (LatestLink): no SHA-256 there, so
 * the release-key check (and the package name) alone decide, and anything else is refused.
 */
public class SetupActivity extends Activity {
    static final String BASE = "https://hardware.oceanlive.org";
    static final String TARGET = "app-icc-public";
    static final String NOVA = "org.oceanlive.nova";
    /** SHA-256 of Ocean Live's release certificate (public Nova builds). */
    static final String CERT = "b291a3d8389cf9b05338a49ce4774bf80caf3141aa91cea52ec63038569c2cdd";

    static volatile SetupActivity shown;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private TextView status;
    /** The download's bar (determinate once the size is known) and its "12.3 of 20.5 MB" line, hidden when idle. */
    private ProgressBar bar;
    private TextView sizeLine;
    private LinearLayout progress;
    private Button button;
    /** "Or download it on any device: oceanlive.org/latest", while Driftwood isn't installed. */
    private TextView manual;
    /** One download and install at a time, whichever screen shows it: turning the screen makes a new activity while it runs. */
    private static volatile boolean busy;
    private static volatile boolean downloading;
    /** What the running download says, for a screen that comes in later. */
    private static volatile String said = "";
    /** The last install session, and Android's confirm screen for it (from InstallResult) while it waits for the owner. */
    private static volatile int session = -1;
    static volatile Intent confirm;

    // Driftwood's colours (docs/brand-driftwood.md): Ink text on a white card on Shell, Deep sea buttons.
    static final int SHELL = Color.rgb(0xfb, 0xf4, 0xe6);
    static final int INK = Color.rgb(0x0e, 0x2a, 0x36);
    /** Muted ink: secondary text on white or Shell only (5.6:1 on white). */
    static final int MUTED = Color.rgb(0x4b, 0x6b, 0x77);
    static final int DEEP_SEA = Color.rgb(0x0b, 0x4f, 0x6c);
    static final int LAGOON = Color.rgb(0x2c, 0x8f, 0xa6);
    static final int SAND = Color.rgb(0xf3, 0xdc, 0xb0);

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(DEEP_SEA);
        getWindow().setNavigationBarColor(DEEP_SEA);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(32), dp(32), dp(32), dp(32));
        root.setBackgroundColor(SHELL);
        // everything on one white card (the brand's text never sits on a coloured ground)
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(48), dp(40), dp(48), dp(40));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.WHITE);
        cardBg.setCornerRadius(dp(24));
        cardBg.setStroke(dp(1), Color.argb(0x24, 0x0e, 0x2a, 0x36));
        card.setBackground(cardBg);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.mipmap.ic_launcher_round);
        logo.setContentDescription(null);
        TextView title = new TextView(this);
        title.setText("Driftwood Setup");
        title.setTextSize(36);
        title.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        title.setTextColor(INK);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(12), 0, 0);
        status = new TextView(this);
        status.setTextSize(22);
        status.setTextColor(INK);
        status.setLineSpacing(0, 1.25f);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(20), 0, dp(24));
        progress = new LinearLayout(this);
        progress.setOrientation(LinearLayout.VERTICAL);
        progress.setGravity(Gravity.CENTER_HORIZONTAL);
        progress.setPadding(0, 0, 0, dp(28));
        progress.setVisibility(View.GONE);
        bar = makeBar();
        sizeLine = new TextView(this);
        sizeLine.setTextSize(20);
        sizeLine.setTextColor(MUTED);
        sizeLine.setGravity(Gravity.CENTER);
        sizeLine.setPadding(0, dp(12), 0, 0);
        progress.addView(bar, new LinearLayout.LayoutParams(dp(520), dp(14)));
        progress.addView(sizeLine, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        button = makeButton();
        manual = new TextView(this);
        manual.setText("Or download it on any device: " + LatestLink.SHOWN);
        manual.setTextSize(18);
        manual.setTextColor(MUTED);
        manual.setGravity(Gravity.CENTER);
        manual.setPadding(0, dp(20), 0, 0);
        card.addView(logo, new LinearLayout.LayoutParams(dp(96), dp(96)));
        card.addView(title);
        card.addView(status, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(progress, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(button, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(72)));
        card.addView(manual, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(card, new LinearLayout.LayoutParams(Math.min(dp(760), getResources().getDisplayMetrics().widthPixels - dp(64)),
            LinearLayout.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        shown = this;
        if (busy && !downloading && !sessionOpen()) busy = false;   // answered meanwhile
        if (!busy) abandonOld();
        refresh();
        if (busy) { status.setText(said); button.setEnabled(false); }
    }

    /** Ends install sessions of an earlier run (Setup was closed or killed during Android's question): each holds a full copy of Driftwood. */
    private void abandonOld() {
        try {
            PackageInstaller pi = getPackageManager().getPackageInstaller();
            for (PackageInstaller.SessionInfo s : pi.getMySessions())
                try { pi.abandonSession(s.getSessionId()); } catch (Exception ignored) { }
        } catch (Exception ignored) { }
    }

    /** A Deep sea pill with Shell text (8.6:1); a paler pill with Muted ink text while it can't be pressed. */
    private Button makeButton() {
        Button bt = new Button(this);
        bt.setAllCaps(false);
        bt.setTextSize(24);
        bt.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        bt.setMinWidth(dp(280));
        bt.setPadding(dp(40), 0, dp(40), 0);
        bt.setStateListAnimator(null);
        int[][] states = { { -android.R.attr.state_enabled }, { android.R.attr.state_pressed }, { } };
        bt.setTextColor(new ColorStateList(states, new int[] { MUTED, SHELL, SHELL }));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(36));
        bg.setColor(new ColorStateList(states, new int[] { SAND, LAGOON, DEEP_SEA }));
        bt.setBackground(bg);
        return bt;
    }

    @Override protected void onResume() {
        super.onResume();
        shown = this;
        if (busy && !downloading && !sessionOpen()) busy = false;
        if (!busy) refresh();
        else if (!downloading && confirm != null && sessionOpen()) leftOpen();
    }

    private boolean sessionOpen() {
        return session != -1 && getPackageManager().getPackageInstaller().getSessionInfo(session) != null;
    }

    /** The owner left Android's install screen without answering (Home): on 8.1 the session stays open, no result comes. */
    private void leftOpen() {
        status.setText("Android's install screen is still waiting for you.");
        button.setText("Show it again");
        button.setEnabled(true);
        button.setOnClickListener(v -> {
            Intent c = confirm;
            if (c != null && sessionOpen()) startActivity(c.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            else failed("Install not finished. Try again.");
        });
    }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    /** A horizontal bar in Driftwood's colours: a Sand track with a Lagoon fill. */
    private ProgressBar makeBar() {
        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        float r = dp(7);
        GradientDrawable track = new GradientDrawable();
        track.setCornerRadius(r);
        track.setColor(SAND);
        GradientDrawable fill = new GradientDrawable();
        fill.setCornerRadius(r);
        fill.setColor(LAGOON);
        LayerDrawable layers = new LayerDrawable(new Drawable[] { track, new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL) });
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        pb.setProgressDrawable(layers);
        pb.setIndeterminateTintList(ColorStateList.valueOf(LAGOON));
        pb.setMax(1000);
        return pb;
    }

    /** Shows the bar: [total] <= 0 makes it indeterminate (size unknown); [bytes] < 0 means a step with no size (checking). */
    static void showBar(long bytes, long total, String line) {
        onScreen(a -> {
            a.progress.setVisibility(View.VISIBLE);
            boolean known = bytes >= 0 && total > 0;
            a.bar.setIndeterminate(!known);
            if (known) a.bar.setProgress((int) Math.min(1000, bytes * 1000 / total));
            a.sizeLine.setText(line == null ? "" : line);
            a.sizeLine.setVisibility(line == null || line.isEmpty() ? View.GONE : View.VISIBLE);
        });
    }

    static void hideBar() { onScreen(a -> a.progress.setVisibility(View.GONE)); }

    private interface OnScreen { void show(SetupActivity a); }

    /** Shows something on the screen that is there now (not the one the download started from), if any. */
    private static void onScreen(OnScreen what) {
        main.post(() -> { SetupActivity a = shown; if (a != null) what.show(a); });
    }

    static String mb(long b) { return String.format(Locale.US, "%.1f", b / 1048576.0); }

    /** "12.3 of 20.5 MB · 2.4 MB/s", or "12.3 MB" when the size isn't known. */
    static String sizeText(long got, long total, double bytesPerSec) {
        String s = total > 0 ? mb(got) + " of " + mb(total) + " MB" : mb(got) + " MB";
        if (bytesPerSec > 0) s += " · " + String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1048576.0);
        return s;
    }

    @Override protected void onDestroy() { if (shown == this) shown = null; super.onDestroy(); }

    private boolean novaInstalled() {
        try { getPackageManager().getPackageInfo(NOVA, 0); return true; } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    void refresh() {
        progress.setVisibility(View.GONE);
        boolean installed = novaInstalled();
        manual.setVisibility(installed ? View.GONE : View.VISIBLE);
        if (installed) {
            status.setText("Driftwood is installed. Tap Open Driftwood to finish setting up: it makes itself the home screen. " +
                "If Android asks which home app to use, pick Driftwood. You can unplug the key.");
            button.setText("Open Driftwood");
            // Opens Driftwood by name (its launcher entry), whatever home app the car has, also Fisker's after
            // "Always" in Android's "Select a Home app"; Driftwood then makes itself the home screen (icc/HomeRecovery.kt).
            button.setOnClickListener(v -> {
                Intent i = getPackageManager().getLaunchIntentForPackage(NOVA);
                if (i != null) startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            });
        } else {
            status.setText("Downloads the newest Driftwood from Ocean Live and opens Android's install screen.\nThe car needs to be online (Wi-Fi or its own connection).");
            button.setText("Install Driftwood");
            button.setOnClickListener(v -> start());
        }
        button.setEnabled(true);
    }

    static void say(String s) { said = s; onScreen(a -> a.status.setText(s)); }

    static void failed(String s) {
        busy = false;
        onScreen(a -> {
            a.progress.setVisibility(View.GONE);
            a.status.setText(s);
            a.button.setText("Try again");
            a.button.setEnabled(true);
            a.button.setOnClickListener(v -> a.start());
        });
    }

    private void start() {
        if (busy) return;
        busy = true;
        downloading = true;
        confirm = null;
        button.setEnabled(false);
        new Thread(this::run, "nova-setup").start();
    }

    private void run() {
        File f = new File(getCacheDir(), "nova.apk");
        try {
            String why;
            try {
                why = fromUpdates(f);
            } catch (Exception e) {
                // the update API couldn't be reached or read: the public link instead
                why = fromLatest(f);
            }
            if (why != null) { f.delete(); failed(why); return; }

            say("Opening Android's install screen…");
            install(f);
            hideBar();
        } catch (Exception e) {
            f.delete();
            failed("Couldn't download Driftwood: " + e.getMessage() + "\nIs the car online?");
        } finally {
            downloading = false;
        }
    }

    /**
     * The usual way: the update API names the newest public Driftwood with its size and SHA-256. Null when [f] then
     * holds it, checked; a message when the file was refused. Throws when the API can't be reached or read (or the
     * download breaks), so run() tries oceanlive.org/latest.
     */
    private String fromUpdates(File f) throws Exception {
        say("Asking Ocean Live for the newest Driftwood…");
        JSONObject u = new JSONObject(get(BASE + "/api/updates?target=" + TARGET + "&have=0&channel=stable")).optJSONObject("update");
        if (u == null) throw new Exception("no Driftwood release was offered");
        String url = u.getString("url");
        if (!url.startsWith("https://")) url = BASE + url;
        long size = u.getLong("size");
        String sha = u.optString("sha256");
        String label = u.optString("label", "Driftwood");

        MessageDigest md = MessageDigest.getInstance("SHA-256");
        say("Downloading " + label + "…");
        showBar(0, size, null);
        HttpURLConnection c = open(url);
        long got = save(c, f, size, label, md);
        if (size > 0 && got != size) return "The download was cut off. Try again.";
        if (!sha.isEmpty() && !sha.equalsIgnoreCase(hex(md.digest()))) return "The download didn't match. Try again.";
        return signed(f);
    }

    /**
     * The fallback: oceanlive.org/latest, which redirects to the newest public Driftwood on hardware.oceanlive.org.
     * It gives no SHA-256, so the release-key check is the gate. Null when [f] holds it, checked; else why not.
     */
    private String fromLatest(File f) throws Exception {
        say("Downloading Driftwood from " + LatestLink.SHOWN + "…");
        showBar(-1, -1, null);
        HttpURLConnection c = openLatest();
        long length = c.getContentLength();
        long got = save(c, f, -1, "Driftwood", null);
        if (length > 0 && got != length) return "The download was cut off. Try again.";
        return signed(f);
    }

    /** Null when [f] is Driftwood signed with Ocean Live's release key, else why not. */
    private String signed(File f) throws Exception {
        say("Checking it's from Ocean Live…");
        showBar(-1, -1, null);
        return checkSigner(f);
    }

    /**
     * Saves [c]'s body to [f] (closing [c]), with the bar and percentage; [md] (if any) sees every byte. The bar's
     * total is [size] if known, else the download's own length, else unknown (indeterminate bar). Returns the bytes read.
     */
    private long save(HttpURLConnection c, File f, long size, String label, MessageDigest md) throws Exception {
        long got = 0;
        long total = size > 0 ? size : c.getContentLength();
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(f)) {
            byte[] buf = new byte[64 * 1024];
            int n, lastPct = -1;
            long started = System.currentTimeMillis(), lastShown = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (md != null) md.update(buf, 0, n);
                got += n;
                long now = System.currentTimeMillis();
                int pct = total > 0 ? (int) Math.min(100, got * 100 / total) : -1;
                if (now - lastShown >= 200 || (total > 0 && got >= total)) {
                    lastShown = now;
                    double rate = now - started > 500 ? got * 1000.0 / (now - started) : 0;
                    showBar(got, total, sizeText(got, total, rate));
                    if (pct != lastPct) { lastPct = pct; say(pct >= 0 ? "Downloading " + label + "… " + pct + "%" : "Downloading " + label + "…"); }
                }
            }
        } finally { c.disconnect(); }
        return got;
    }

    /** Null when [f] is Nova signed with Ocean Live's release key, else why not. */
    @SuppressWarnings("deprecation")
    private String checkSigner(File f) throws Exception {
        PackageInfo pi = getPackageManager().getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES);
        if (pi == null || !NOVA.equals(pi.packageName)) return "That file isn't Driftwood.";
        if (pi.signatures == null || pi.signatures.length != 1) return "Driftwood's signature couldn't be read.";
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        Signature s = pi.signatures[0];
        if (!CERT.equals(hex(md.digest(s.toByteArray())))) return "That file isn't signed by Ocean Live. Not installing it.";
        return null;
    }

    private void install(File f) throws Exception {
        PackageInstaller pi = getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(NOVA);
        p.setSize(f.length());
        // an earlier attempt's session left waiting holds a full copy of Nova: end it first, also one from before Setup
        // was closed (its "aborted" answer is then ignored: it isn't [session] any more)
        session = -1;
        abandonOld();
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("nova.apk", 0, f.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                s.fsync(out);
            }
            Intent done = new Intent(this, InstallResult.class);
            PendingIntent cb = PendingIntent.getBroadcast(this, id, done, PendingIntent.FLAG_UPDATE_CURRENT);
            session = id;
            s.commit(cb.getIntentSender());
        } catch (Exception e) {
            session = -1;
            try { pi.abandonSession(id); } catch (Exception ignored) { }
            throw e;
        }
        f.delete();   // the session holds its own copy now
    }

    /** From InstallResult: what Android answered for session [id]. */
    static void result(int id, int code, String msg) {
        if (id != session) return;   // an earlier attempt's session, abandoned
        busy = false;
        confirm = null;
        if (code == PackageInstaller.STATUS_SUCCESS) { onScreen(SetupActivity::refresh); return; }
        failed(code == PackageInstaller.STATUS_FAILURE_ABORTED ? "Install cancelled." : "Android didn't install it: " + msg);
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } finally { c.disconnect(); }
    }

    /** https only, redirects too. */
    private static HttpURLConnection open(String url) throws Exception {
        String link = url;
        for (int i = 0; i < 5; i++) {
            URL u = new URL(link);
            if (!"https".equals(u.getProtocol())) throw new Exception("not https");
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(20_000);
            c.setReadTimeout(60_000);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) { link = new URL(u, c.getHeaderField("Location")).toString(); c.disconnect(); continue; }
            if (code != 200) { c.disconnect(); throw new Exception("HTTP " + code); }
            return c;
        }
        throw new Exception("too many redirects");
    }

    /** oceanlive.org/latest: https on Ocean Live's own hosts only, at most LatestLink.MAX_HOPS redirects. */
    private static HttpURLConnection openLatest() throws Exception {
        URL u = LatestLink.start();
        for (int hops = 0; ; hops++) {
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(20_000);
            c.setReadTimeout(60_000);
            c.setInstanceFollowRedirects(false);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String location = c.getHeaderField("Location");
                c.disconnect();
                u = LatestLink.next(u, location, hops);
                continue;
            }
            if (code != 200) { c.disconnect(); throw new Exception("HTTP " + code); }
            return c;
        }
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }
}
