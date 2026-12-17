package org.oceanlive.nova.ui

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Process
import org.oceanlive.nova.media.PrimeVideo

/**
 * Opens Prime Video the way the owner chose (media/PrimeVideo.kt has the why): Driftwood's full-screen player
 * (PrimeVideoActivity) or Firefox's Prime Video web app. Shared by the Watch tab, the Store's Prime Video tile and the
 * player's own "use Firefox" offer. Video waits for Park, as the Prime Video app would.
 */
object PrimeLaunch {
    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    fun engine(c: Context): PrimeVideo.Engine = PrimeVideo.savedEngine(prefs(c).getString("primeEngine", null))
    fun setEngine(c: Context, e: PrimeVideo.Engine) = prefs(c).edit().putString("primeEngine", e.key).apply()

    fun firefox(c: Context): String? = PrimeVideo.firefoxPackage { pkg ->
        runCatching { c.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }

    /** The car's WebView's Chromium major version (61 on the Ocean), null when there is none. */
    fun webViewMajor(): Int? = runCatching {
        PrimeVideo.chromeMajor(android.webkit.WebView.getCurrentWebViewPackage()?.versionName)
    }.getOrNull()

    /** Firefox's Prime Video web app, once Firefox asked Driftwood (the home screen) to add it (PrimePinActivity). */
    fun webApp(c: Context): Pair<String, String>? {
        val p = prefs(c); val pkg = p.getString("primeFxPkg", null); val id = p.getString("primeFxId", null)
        return if (pkg != null && id != null && PrimeVideo.isPrimeWebApp(pkg, id)) pkg to id else null
    }
    fun keepWebApp(c: Context, pkg: String, id: String) = prefs(c).edit().putString("primeFxPkg", pkg).putString("primeFxId", id).apply()

    /** Opens Prime Video. Returns a line for the owner ("plays in Park", what happened), or null when it simply opened. */
    fun open(c: Context): String? {
        if (!PrimeVideo.mayStart(org.oceanlive.nova.Hub.state.value.vehicle)) return "Prime Video plays in Park."
        val choice = PrimeVideo.choose(engine(c), firefox(c), webViewMajor())
        return when (choice.engine) {
            PrimeVideo.Engine.DRIFTWOOD -> runCatching {
                c.startActivity(Intent(c, PrimeVideoActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                choice.note
            }.getOrElse { "Couldn't open the player: ${it.message}" }
            PrimeVideo.Engine.FIREFOX -> openFirefox(c, choice.firefoxPkg!!) ?: choice.note
        }
    }

    /**
     * Firefox, toolbar-free where it can be: its Prime Video web app through LauncherApps (Driftwood is the home screen,
     * so it may start shortcuts), else Firefox's own web-app launcher, else a plain tab. The launcher finds a web app
     * only by its exact start address, so it is sent the address Firefox pinned (the shortcut id) when Driftwood kept
     * one; with plain primevideo.com it normally opens a tab with Firefox's toolbar. Only a pinned web app is sure to
     * open without the toolbar.
     */
    fun openFirefox(c: Context, pkg: String): String? {
        webApp(c)?.let { (appPkg, id) ->
            val la = c.getSystemService(LauncherApps::class.java)
            val ok = runCatching {
                if (la?.hasShortcutHostPermission() == true) { la.startShortcut(appPkg, id, null, null, Process.myUserHandle()); true } else false
            }.getOrDefault(false)
            if (ok) return null
        }
        val home = Uri.parse(PrimeVideo.HOME)
        val start = webApp(c)?.second?.let(Uri::parse) ?: home   // the web app's own start_url: the launcher's lookup key
        val pwa = Intent(PrimeVideo.FIREFOX_PWA_ACTION, start).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (c.packageManager.resolveActivity(pwa, 0) != null && runCatching { c.startActivity(pwa) }.isSuccess)
            return if (webApp(c) == null) "Tip: in Firefox, menu → Add app to Home screen hides its toolbar next time." else null
        return runCatching {
            c.startActivity(Intent(Intent.ACTION_VIEW, home).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null
        }.getOrElse { "Couldn't open Firefox: ${it.message}" }
    }

    /** Opens a page that isn't Amazon's (a link in the player) in Firefox, if there is one. */
    fun openElsewhere(c: Context, url: String): Boolean {
        val pkg = firefox(c) ?: return false
        return runCatching {
            c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }
}
