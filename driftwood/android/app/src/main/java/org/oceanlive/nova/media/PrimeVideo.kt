package org.oceanlive.nova.media

import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

/**
 * Prime Video on the ICC, the pure part (unit-tested in PrimeVideoTest): which engine plays it, which pages it may
 * load, when the picture may be on screen, and whether the page Amazon sent says "this browser isn't supported".
 *
 * Why a website at all: the Prime Video app can't run on this car (its automotive player needs Android 10, every other
 * current build is ARM-only, and the last universal one only asks to update). Driftwood doesn't touch Amazon's app or
 * its DRM: it shows Amazon's own website, primevideo.com, with the car's own Widevine (Android MediaDrm), the same way
 * any browser on this car does. It just looks like an app: full screen, no address bar, no browser menus.
 *
 * Two engines, one tap apart (the [Engine] choice, Watch tab and Store):
 *  - [Engine.DRIFTWOOD] (default): ui/PrimeVideoActivity, the car's Android System WebView. Its decoder path is the
 *    platform's (MediaCodec: the Atom's hardware H.264/VP9 decoders, MediaDrm for Widevine) and it draws straight into
 *    Driftwood's window, which is the smoothest the car can do. The catch: the WebView is Chromium 61 (2017) and can't
 *    be updated (it's platform-signed). It sends a current Chromebook user agent ([USER_AGENT]) so Amazon serves its
 *    normal web player, but if Amazon's scripts use JavaScript newer than Chromium 61 the page breaks or says the
 *    browser isn't supported: the player then offers Firefox ([classify]). Only the car can tell which happens.
 *  - [Engine.FIREFOX]: the installed Firefox, as a web app. Firefox's own "Add app to Home screen" makes a web app that
 *    opens without the toolbar when the site offers one (its manifest says standalone or fullscreen); Driftwood, being
 *    the home screen, accepts that shortcut (ui/PrimePinActivity) and opens it from the tile. Without it (or when the
 *    site offers no app), Firefox opens primevideo.com in a normal tab, with its toolbar (full-screen video hides it).
 *    Current Gecko runs Amazon's site for sure, but the owner found playback laggy there on this Atom.
 *  (A third engine, GeckoView inside Driftwood, would add tens of MB for the same Gecko as Firefox: not used.)
 *
 * Video waits for Park exactly like the Prime Video app would ([mayStart]: Driving.mayOpen) and goes away when the car
 * leaves Park ([gate]).
 */
object PrimeVideo {
    const val HOME = "https://www.primevideo.com"

    /**
     * What the car's WebView says it is. A current Chromebook (x86_64, like this car's Atom, touch screen): Amazon's web
     * player serves Chrome OS the same as desktop Chrome, with Widevine, and doesn't push the Android app at it, which a
     * phone or tablet user agent would. Chromium 61's own one ("Chrome/61 ... Mobile") gets the "get the app" page.
     */
    const val USER_AGENT =
        "Mozilla/5.0 (X11; CrOS x86_64 16002.51.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"

    /** Firefox builds that can be the second engine, the preferred one first (Driftwood's Store has Fennec). */
    val FIREFOX_PACKAGES = listOf("org.mozilla.firefox", "org.mozilla.fennec_fdroid")

    /** Firefox's web-app launcher (Mozilla's android-components feature-pwa): opens an installed web app, else a tab. */
    const val FIREFOX_PWA_ACTION = "mozilla.components.feature.pwa.PWA_LAUNCHER"

    /** The package Driving.mayOpen judges for Prime Video: the Prime Video app's own, which is never allowed while driving. */
    const val GATE_PACKAGE = "com.amazon.avod.thirdpartyclient"

    enum class Engine(val key: String) { DRIFTWOOD("webview"), FIREFOX("firefox") }

    /** Pure: the saved engine ("primeEngine" in Driftwood's settings); anything else is the default, Driftwood's player. */
    fun savedEngine(key: String?): Engine = Engine.entries.firstOrNull { it.key == key } ?: Engine.DRIFTWOOD

    /** Pure: the Firefox to use, of those installed ([installed] says whether a package is). Null: none. */
    fun firefoxPackage(installed: (String) -> Boolean): String? = FIREFOX_PACKAGES.firstOrNull(installed)

    /** What opens when the owner taps Prime Video: the engine, its Firefox, and a line to show when it isn't the one saved. */
    data class Choice(val engine: Engine, val firefoxPkg: String?, val note: String? = null)

    /**
     * Pure: the engine for a tap. The saved one when it can run: Firefox needs [firefoxPkg] installed (else Driftwood's
     * player, with a note); Driftwood's player needs a WebView ([webViewMajor], null: none on the car), else Firefox.
     */
    fun choose(saved: Engine, firefoxPkg: String?, webViewMajor: Int?): Choice = when {
        saved == Engine.FIREFOX && firefoxPkg != null -> Choice(Engine.FIREFOX, firefoxPkg)
        saved == Engine.FIREFOX -> Choice(Engine.DRIFTWOOD, null, "Firefox isn't installed: playing in Driftwood's player")
        webViewMajor == null && firefoxPkg != null -> Choice(Engine.FIREFOX, firefoxPkg, "This car has no WebView: playing in Firefox")
        else -> Choice(Engine.DRIFTWOOD, firefoxPkg)
    }

    /** Pure: Chromium's major version from the WebView package's version name ("61.0.3163.98" -> 61). */
    fun chromeMajor(versionName: String?): Int? = versionName?.trim()?.substringBefore('.')?.toIntOrNull()?.takeIf { it > 0 }

    // ---- where the player may go ----

    /** Amazon's own sites: Prime Video, Amazon sign-in in every country, and the image and video hosts of both. */
    private val allowedDomains = listOf(
        "primevideo.com", "amazonvideo.com", "media-amazon.com", "ssl-images-amazon.com", "amazon.com",
        "amazon.ca", "amazon.com.mx", "amazon.com.br", "amazon.co.uk", "amazon.ie", "amazon.de", "amazon.fr", "amazon.it",
        "amazon.es", "amazon.nl", "amazon.se", "amazon.pl", "amazon.com.be", "amazon.com.tr", "amazon.ae", "amazon.sa",
        "amazon.eg", "amazon.in", "amazon.co.jp", "amazon.com.au", "amazon.sg",
    )

    /** Pure: the host of [url] in lower case, or null (not a URL). */
    fun hostOf(url: String?): String? = runCatching { java.net.URI(url!!.trim()).host }.getOrNull()?.lowercase()?.trimEnd('.')

    private fun schemeOf(url: String?): String? = runCatching { java.net.URI(url!!.trim()).scheme }.getOrNull()?.lowercase()

    /** Pure: whether [host] is one of Amazon's ([allowedDomains], or a subdomain of one). "notamazon.com" isn't. */
    fun allowedHost(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return allowedDomains.any { h == it || h.endsWith(".$it") }
    }

    enum class Nav { LOAD, UPGRADE, ELSEWHERE, BLOCK }

    /**
     * Pure: what a page the player is asked to open becomes. Amazon's own pages over https load in the player (over
     * http: [Nav.UPGRADE], loaded as https, see [https]); other web pages go to Firefox ([Nav.ELSEWHERE]); anything
     * else (intent: links to Amazon's app, market:, mailto:, javascript:) is blocked.
     */
    fun navigation(url: String?): Nav = when (schemeOf(url)) {
        "https" -> if (allowedHost(hostOf(url))) Nav.LOAD else Nav.ELSEWHERE
        "http" -> if (allowedHost(hostOf(url))) Nav.UPGRADE else Nav.ELSEWHERE
        else -> Nav.BLOCK
    }

    /** Pure: [url] with https in place of http. */
    fun https(url: String): String = url.trim().replaceFirst(Regex("^(?i)http:"), "https:")

    /** Pure: whether a page asking for protected (Widevine) media is Amazon's, over https. Nobody else gets it. */
    fun mayGrantProtectedMedia(origin: String?): Boolean = schemeOf(origin) == "https" && allowedHost(hostOf(origin))

    /**
     * Pure: whether a Firefox home-screen shortcut is its Prime Video web app. Firefox gives a web app the site's start
     * URL as its id (a plain bookmark shortcut gets a random id and opens a normal tab, so it doesn't count).
     */
    fun isPrimeWebApp(pkg: String?, shortcutId: String?): Boolean =
        pkg in FIREFOX_PACKAGES && schemeOf(shortcutId) == "https" && allowedHost(hostOf(shortcutId))

    // ---- Park ----

    /** Pure: whether Prime Video may open now: as the Prime Video app would (Driving.mayOpen: Park, known P only). */
    fun mayStart(v: Vehicle?): Boolean = Driving.mayOpen(GATE_PACKAGE, v)

    /** [showing]: the picture is on screen. [notParkedSince]: when the current run without P began (null: P now). */
    data class Gate(val showing: Boolean, val notParkedSince: Long? = null)

    /** The gate as the player opens: on screen only in Park. */
    fun startGate(v: Vehicle?): Gate = Gate(mayStart(v))

    /** [gate] for the car's latest data ([v]); the Demo car's gear counts as unknown (Driving.parked). */
    fun gate(s: Gate, v: Vehicle?, nowMs: Long): Gate =
        gate(s, v?.gear?.takeIf { it != Gear.P || Driving.parked(v) }, v?.speedCentiKmh, nowMs)

    /**
     * Pure: the next gate after a reading at [nowMs]. Only a known P shows the picture (again, after it went away).
     * Anything else hides it at once: D, R, N, any speed, and also an unknown gear (no reading, link down), which counts
     * as moving exactly as in Driving.parked / Driving.mayOpen. A link flicker in Park therefore pauses the film until P
     * is read again (half a second later on a healthy link); that is the price of never playing while pulling away.
     */
    fun gate(s: Gate, gear: Gear?, @Suppress("UNUSED_PARAMETER") speedCentiKmh: Int?, nowMs: Long): Gate {
        if (gear == Gear.P) return Gate(true)
        return Gate(false, s.notParkedSince ?: nowMs)
    }

    // ---- "this browser isn't supported" ----

    enum class Page { OK, UNSUPPORTED, BLANK }

    private val unsupportedWords = listOf(
        "browser is not supported", "browser isn't supported", "browser is no longer supported", "unsupported browser",
        "browser not supported", "update your browser", "upgrade your browser", "use a supported browser",
        "use a different browser", "browser is out of date", "browser version is not supported",
    )

    /**
     * Pure: what the page Amazon sent looks like, from its visible text ([bodyText]) a few seconds after it loaded and
     * the script errors seen while it loaded ([scriptErrors]: SyntaxErrors, JavaScript too new for Chromium 61).
     * UNSUPPORTED: Amazon says this browser isn't supported. BLANK: next to nothing on screen and scripts failed, so the
     * site didn't run here. Either way the player offers Firefox.
     */
    fun classify(bodyText: String?, scriptErrors: Int): Page {
        val t = bodyText.orEmpty().lowercase().replace('’', '\'').replace(Regex("\\s+"), " ").trim()
        if (unsupportedWords.any { it in t }) return Page.UNSUPPORTED
        if (t.length < 40 && scriptErrors > 0) return Page.BLANK
        return Page.OK
    }
}
