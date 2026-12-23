package org.oceanlive.nova.icc

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Sets up the vehicle-data bridge on the car, in one place (Settings, and the first-start tour's Permissions step).
 *
 * The bridge is a small separate app, the owner's injector ([PKG]). Driftwood downloads it from the store server
 * (the public `app-bridge` release target), the owner taps Install on Android's own screen, and then Driftwood starts
 * it. The bridge connects to the car's own ADB once and stands up a shell on 127.0.0.1:8899 that runs as the system
 * user and stays up after the car's ADB closes. Driftwood then grants its own permissions through that shell
 * ([Grants] routes them to [VhalBridge.grant]), which is why a grant sticks where the plain ADB shell's didn't.
 *
 * Nothing here runs any command but Driftwood's own fixed grant lines: [VhalBridge.grant] refuses anything else.
 * Everything blocks, so call it off the main thread.
 */
object BridgeSetup {
    /** The bridge app (the owner's injector). */
    const val PKG = "org.oceanlive.injector"
    private const val SERVICE = "org.oceanlive.injector.BridgeService"
    const val BASE = "https://hardware.oceanlive.org"
    private const val INFO = "$BASE/api/updates?target=app-bridge&have=0"

    /** What the server offers for the bridge download. */
    data class Info(val url: String, val sha256: String, val version: Int, val size: Long)

    /** Pure: the download the server's `{update:...}` reply names, or null (no build yet, or an unreadable reply). */
    fun parse(body: String?): Info? = runCatching {
        val u = JSONObject(body ?: return null).optJSONObject("update") ?: return null
        val url = u.optString("url").ifBlank { return null }
        Info(url, u.optString("sha256"), u.optInt("version"), u.optLong("size"))
    }.getOrNull()

    /** Pure: the absolute download address ([Info.url] may be a path on the store server). */
    fun fullUrl(info: Info): String = if (info.url.startsWith("http")) info.url else BASE + info.url

    fun installed(context: Context): Boolean =
        runCatching { context.packageManager.getPackageInfo(PKG, 0); true }.getOrDefault(false)

    /** Whether the bridge is answering now (the cached availability, safe anywhere). */
    fun bridgeUp(): Boolean = runCatching { VhalBridge.available() }.getOrDefault(false)

    /** The latest bridge download, or null when the server has none yet or can't be reached. Blocking. */
    fun latest(): Info? = runCatching {
        val c = URL(INFO).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        try { if (c.responseCode == 200) parse(c.inputStream.bufferedReader().readText()) else null }
        finally { c.disconnect() }
    }.getOrNull()

    /**
     * Downloads the bridge and opens Android's install screen (the owner taps Install). The APK is checked against the
     * package name and the store's checksum before it installs ([AppInstaller]). Returns a status line.
     */
    fun download(context: Context, progress: (String) -> Unit): String {
        val info = latest() ?: return NO_DOWNLOAD
        return installApk(context, info, progress)
    }

    /** Installs one [Info] (the newer bridge, or the first one): the checksum must be there, then Android's installer. */
    private fun installApk(context: Context, info: Info, progress: (String) -> Unit): String {
        // the bridge isn't pinned to a signing key here, so its checksum is the only proof the download is the real one
        if (info.sha256.isBlank()) return NO_CHECKSUM
        return AppInstaller.fromUrl(context, fullUrl(info),
            AppInstaller.Target(title = "Car data bridge", id = "bridge", pkg = PKG, sha256 = info.sha256.ifBlank { null }),
            progress)
    }

    /** The installed bridge's versionCode, or 0 if it isn't installed. */
    fun installedVersion(context: Context): Long = runCatching {
        val pi = context.packageManager.getPackageInfo(PKG, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0L)

    /** Pure: whether the server's [latest] is a newer bridge than the one installed ([installed]). */
    fun isNewer(latest: Info?, installed: Long): Boolean = latest != null && latest.version > installed

    /**
     * Pure: while the bridge app is [installed] but not yet [up], Driftwood must leave the car's adbd alone (LocalAdb)
     * so the bridge's own installer can attach to the OTA app without the one-connection adbd restarting under it.
     */
    fun shouldYieldAdbd(installed: Boolean, up: Boolean): Boolean = installed && !up

    /**
     * The bridge's own over-the-air update: if it's installed and the store (the public `app-bridge` channel, which the
     * owner publishes to from Cloudflare) offers a newer version, downloads it and opens Android's installer (the owner
     * taps Update), like Driftwood's own updates. Does nothing on a car without the bridge (installing it is the setup
     * flow, not an update) or when there's nothing newer. Off the main thread.
     */
    fun updateIfNewer(context: Context, progress: (String) -> Unit): String? {
        val app = context.applicationContext
        if (!installed(app)) return null
        val info = latest() ?: return null
        // the running bridge's own VER is the truth when it's up (bridge v2); the installed APK's versionCode otherwise
        val have = (if (bridgeUp()) CameraBridge.version()?.first?.toLong() else null) ?: installedVersion(app)
        if (!isNewer(info, have)) return null
        progress("Updating the car data bridge…")
        return installApk(app, info, progress)
    }

    const val NO_DOWNLOAD = "The bridge download isn't ready yet. Please try again later."
    const val NO_CHECKSUM = "The bridge download is missing its checksum, so it wasn't installed."
    const val NOT_INSTALLED = "Install the car data bridge first."
    const val DID_NOT_START = "The bridge didn't answer. Make sure the car is in Park, then try again."
    const val DONE = "The car data bridge is set up."
    private const val WAIT_MS = 25_000L

    /**
     * If the bridge app is installed but not answering yet, starts it and waits briefly for it to come up (the
     * cold-install case: the Pico's Setup app put the bridge on the car, and Driftwood's first run brings it up before
     * granting). Returns whether the bridge is up. Off the main thread.
     */
    fun ensureStarted(context: Context): Boolean {
        val app = context.applicationContext
        if (bridgeUp()) return true
        if (!installed(app)) return false
        VhalBridge.ownPackage = app.packageName
        start(app)
        val until = SystemClock.elapsedRealtime() + WAIT_MS
        while (!bridgeUp() && SystemClock.elapsedRealtime() < until) Thread.sleep(1_000)
        return bridgeUp()
    }

    /** Starts the installed bridge so it stands up the car-data link. */
    fun start(context: Context): Boolean = runCatching {
        val i = Intent().setClassName(PKG, SERVICE)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        true
    }.getOrDefault(false)

    /** Starts the bridge (it must be installed) and, once it answers, grants Driftwood's permissions through it. */
    fun startAndGrant(context: Context, progress: (String) -> Unit): String? {
        val app = context.applicationContext
        if (!installed(app)) return NOT_INSTALLED
        VhalBridge.ownPackage = app.packageName
        progress("Starting the bridge…")
        start(app)
        val until = SystemClock.elapsedRealtime() + WAIT_MS
        while (!bridgeUp() && SystemClock.elapsedRealtime() < until) Thread.sleep(1_000)
        if (!bridgeUp()) return DID_NOT_START
        progress("Setting permissions…")
        return Grants.grantNow(app)            // now routed through the bridge's system shell
    }

    /**
     * One entry for the setup button: install the bridge if it isn't there (Android's install screen opens; the owner
     * taps Install and comes back, then taps again), otherwise start it and grant. null once it's up and granted (the
     * check then reads as done), else a line to show (the installer opening, or why it didn't come up).
     */
    fun setUp(context: Context, progress: (String) -> Unit): String? {
        val app = context.applicationContext
        if (!installed(app)) { progress("Downloading the bridge…"); return download(app, progress) }
        return startAndGrant(app, progress)
    }
}
