package org.oceanlive.nova.icc

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import java.io.File

/**
 * CoastPlay installed and kept up to date next to Nova (a separate app; Nova only installs, updates and opens it).
 * Its builds come from Ocean Live's update server, release target "coastplay-icc" on the ICC and "coastplay-box" on
 * the Nova Box (Updater.tickApp), either uploaded there or as a link to the maintainer's own download; Nova checks
 * the size and SHA-256 either way, and Android checks that each update is signed like the installed one.
 *
 * Installed with Android's own install screen, only in Park (the owner taps Install), then given what it asks for that the shell may grant: its
 * runtime permissions and "display over other apps". Things that need the driver's own yes (accessibility, VPN, USB
 * devices) stay CoastPlay's to ask. Settings, Updates: "Install and update CoastPlay" (on by default) turns it off.
 */
object CoastPlayInstall {
    const val PREF = "coastplayInstall"

    /**
     * CoastPlay beta (Settings, Updates): the maintainer's beta link instead of the verified builds the server
     * offers. The same checks apply (his certificate, newer than the installed one), so turning it off again keeps
     * the beta until a verified build is newer.
     */
    const val BETA_PREF = "coastplayBeta"
    const val BETA_URL = "https://fiskercharm.com/download/CoastPlay-beta.apk"
    fun beta(context: Context) = context.getSharedPreferences("nova", Context.MODE_PRIVATE).getBoolean(BETA_PREF, false)
    fun setBeta(context: Context, on: Boolean) {
        // another link from now on: the old one's "not newer" says nothing about it
        val p = prefs(context)
        val e = p.edit().putBoolean(BETA_PREF, on)
        p.all.keys.filter { it.startsWith(NOT_NEWER_PREFIX) }.forEach { e.remove(it) }
        e.apply()
    }

    /** The release to fetch: the server's, or with beta on its followed beta link (pinned to the maintainer). */
    fun withChannel(context: Context, rel: org.oceanlive.nova.update.Release): org.oceanlive.nova.update.Release =
        betaRelease(rel, beta(context))

    /** Pure: [rel] as it is, or turned into a followed link to [BETA_URL] signed by [MAINTAINER_CERT]. */
    fun betaRelease(rel: org.oceanlive.nova.update.Release, beta: Boolean): org.oceanlive.nova.update.Release =
        if (!beta) rel else rel.copy(url = BETA_URL, follow = true, signer = MAINTAINER_CERT, label = "beta", size = 0, sha256 = "")

    fun enabled(context: Context) = context.getSharedPreferences("nova", Context.MODE_PRIVATE).getBoolean(PREF, true)
    fun setEnabled(context: Context, on: Boolean) =
        context.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putBoolean(PREF, on).apply()

    /** Pure: the release target for this build of Nova ("app" = the Nova Box, else the ICC). */
    fun target(novaTarget: String): String = if (novaTarget == "app") "coastplay-box" else "coastplay-icc"

    /** The installed CoastPlay's versionCode, 0 when none is installed. */
    fun installedVersion(pm: PackageManager): Long {
        val pkg = CoastPlaySwap.present(pm) ?: return 0
        return runCatching { versionOf(pm.getPackageInfo(pkg, 0)) }.getOrDefault(0)
    }

    @Suppress("DEPRECATION")
    private fun versionOf(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    /**
     * Pure: why an APK of package [apkPkg] must not be installed, or null when it may. Only CoastPlay's own packages,
     * and never a second one next to the one already there (one CoastPlay per car).
     */
    fun refusal(apkPkg: String?, installedPkg: String?): String? = when {
        apkPkg == null -> "the download isn't an app"
        apkPkg !in CoastPlaySwap.PACKAGES -> "the download is $apkPkg, not CoastPlay"
        installedPkg != null && installedPkg != apkPkg -> "$installedPkg is already installed; one CoastPlay per car"
        else -> null
    }

    /** Pure: the shell commands that grant [requested] permissions that are runtime ones ([dangerous]). */
    fun grantCommands(pkg: String, requested: List<String>, dangerous: (String) -> Boolean): List<String> =
        requested.distinct().filter(dangerous).map { "pm grant $pkg $it" } +
            "appops set $pkg SYSTEM_ALERT_WINDOW allow"

    /**
     * The SHA-256 of the certificate CoastPlay's maintainer signs release builds with (CN=CoastPlay, O=cariacou). Nova
     * installs no CoastPlay signed with anything else, whatever the update server says: a first install has no
     * installed copy for Android to compare the signature with, so this pin is what stands in for it.
     */
    const val MAINTAINER_CERT = "50ecacecef050e26cc036e31086bca5e9180c5495a2a95c803dc68b8ca6159c7"

    /** The result of an install attempt. */
    sealed class Outcome {
        object Done : Outcome()
        /** Android's install screen is open: its answer comes to Updater.InstallResult. */
        data class Asked(val pkg: String) : Outcome()
        /** Not now (the car moved, CoastPlay came on screen): keep the download and try again later. */
        data class Later(val why: String) : Outcome()
        /** This build will never install here: remember it, so it isn't downloaded again. */
        data class Refused(val why: String) : Outcome()
    }

    /**
     * Whether CoastPlay may be replaced now: the car isn't known to be driving ([driving]: a known gear other than P,
     * or a speed above 0, see Driving.knownDriving; an unknown gear is fine: this ICC may never read P), Nova's
     * floating buttons are running (so what is on screen is known), and CoastPlay is neither in front nor chosen
     * with the swap button (its drive window or a CarPlay session would end). The updater also checks for an active
     * CarPlay or Android Auto session ([sessionBlocks]) before the install, for CoastPlay's own install only.
     */
    fun safeToInstall(isIcc: Boolean = true, driving: Boolean = false, installed: Boolean = true, userHere: Boolean = false): Boolean =
        whyWaiting(isIcc, driving, installed, userHere) == null

    /** Why an install waits while a CarPlay or Android Auto session runs in CoastPlay ([sessionBlocks]). */
    const val SESSION_WAIT = "waiting for CoastPlay's CarPlay or Android Auto session to end"

    /**
     * Why CoastPlay can't be installed right now, in plain words, or null when it can. [installed]: false on a first
     * install (nothing on screen or in a session to end, so only driving matters). [userHere]: the person just tapped
     * "Install CoastPlay now" in Nova, so Nova is in front even if the floating buttons haven't reported it yet.
     */
    fun whyWaiting(isIcc: Boolean = true, driving: Boolean = false, installed: Boolean = true, userHere: Boolean = false): String? =
        waitReason(isIcc, driving, installed, userHere,
            if (isIcc) BackButtonService.frontPackage else null, isIcc && BackButtonService.coastActive())

    /**
     * Pure: [whyWaiting] from what is known. "waiting for Park" only when the car is known to be driving ([driving]);
     * [front]: the app on screen (null: not known yet); [coastActive]: CoastPlay chosen with the swap button.
     */
    fun waitReason(isIcc: Boolean, driving: Boolean, installed: Boolean, userHere: Boolean, front: String?, coastActive: Boolean): String? {
        if (driving) return "waiting for Park"
        // the Nova Box: no floating buttons and Android's own install screen asks first
        if (!isIcc || !installed) return null
        if (front == null && !userHere) return "waiting to see which app is on screen (open Driftwood once)"
        if (front != null && front in CoastPlaySwap.PACKAGES) return "waiting for CoastPlay to be closed"
        if (coastActive) return "CoastPlay is in use; switch back to Driftwood first"
        return null
    }

    /**
     * Pure: a [whyWaiting] answer as the progress card's line under "Waiting for Park": nothing when it only says
     * "waiting for Park" (the card says that already), otherwise the reason with a capital letter.
     */
    fun parkReason(why: String): String =
        if (why.trim().equals("waiting for Park", ignoreCase = true)) "" else why.trim().replaceFirstChar { it.uppercaseChar() }

    /**
     * Waiting for a CarPlay or Android Auto session to end, only for CoastPlay's own install (never Nova's): since
     * when (elapsedRealtime, 0 = not waiting).
     */
    @Volatile private var deferredSince = 0L
    /** Waiting for a session to end stops after this long in Park: a CoastPlay that always seems busy still updates. */
    private const val SESSION_WAIT_MS = 24L * 3600 * 1000
    /** Each ADB look (media sessions, audio focus, services) gets at most this long. */
    private const val CHECK_MS = 3_000

    /** [sessionRunning], but only for the first [SESSION_WAIT_MS] of waiting. Blocking (a few short ADB calls). */
    fun sessionBlocks(context: Context): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!sessionRunning(context)) { deferredSince = 0; return false }
        if (deferredSince == 0L) deferredSince = now
        return now - deferredSince < SESSION_WAIT_MS
    }

    /**
     * Whether a CarPlay or Android Auto session is ACTIVE in CoastPlay right now (an install would end it), from real
     * evidence only, any one of: an iPhone or a phone in Android Auto (AOA) mode on USB; CoastPlay's media session
     * playing, buffering or connecting; CoastPlay holding audio focus; or a foreground service of CoastPlay other than
     * its always-on keep-alive. CoastPlay runs a foreground keep-alive service all the time (ShareKeepAlive), so
     * "a foreground service" alone said "session" with no phone anywhere and held updates for a day. Can't tell (ADB
     * fails) counts as no session: the owner is in Park and Nova's own screen is in front by then.
     */
    fun sessionRunning(context: Context): Boolean {
        val usb = runCatching {
            val um = context.getSystemService(Context.USB_SERVICE) as android.hardware.usb.UsbManager
            um.deviceList.values.map { it.vendorId to it.productId }
        }.getOrDefault(emptyList())
        if (usbProjection(usb)) { log("session: phone on USB"); return true }
        fun adb(cmd: String): String? = runCatching { LocalAdb.exec(cmd, CHECK_MS, limit = 2 * 1024 * 1024, waitMs = 3_000L, retry = false) }
            .onFailure { log("session check '$cmd' failed: ${it.javaClass.simpleName}") }.getOrNull()
        adb("dumpsys media_session")?.let { if (mediaActive(it)) { log("session: CoastPlay media playing"); return true } }
        adb("dumpsys audio")?.let { if (holdsAudioFocus(it)) { log("session: CoastPlay holds audio focus"); return true } }
        for (pkg in CoastPlaySwap.PACKAGES) {
            adb("dumpsys activity services $pkg")?.let { if (sessionIn(it)) { log("session: foreground service in $pkg"); return true } }
        }
        return false
    }

    private fun log(s: String) = android.util.Log.i("CoastPlayInstall", s)

    /** Apple's USB vendor id (an iPhone: wired CarPlay). */
    const val APPLE_VID = 0x05ac
    /** Google's vendor id with the Android Open Accessory product ids: a phone switched into Android Auto's AOA mode. */
    const val GOOGLE_VID = 0x18d1
    val AOA_PIDS = 0x2d00..0x2d05

    /**
     * Pure: whether the USB devices ([vendorId] to [productId]) show a phone in a projection session: an Apple device,
     * or a phone in AOA mode. Not "looks like a phone" in general (UsbGrant also accepts MTP and ADB phones, which may
     * only be charging).
     */
    fun usbProjection(devices: List<Pair<Int, Int>>): Boolean =
        devices.any { (v, p) -> v == APPLE_VID || (v == GOOGLE_VID && p in AOA_PIDS) }

    /** PlaybackState states that mean a session is live: PLAYING 3, BUFFERING 6, CONNECTING 8. */
    private val LIVE_STATES = setOf(3, 6, 8)
    private val PLAYBACK = Regex("state=PlaybackState \\{state=(\\d+)")

    /** Pure: whether `dumpsys media_session` shows a CoastPlay media session playing, buffering or connecting. */
    fun mediaActive(dumpsys: String): Boolean {
        var pkg: String? = null
        for (raw in dumpsys.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("package=")) pkg = line.removePrefix("package=").trim()
            val m = PLAYBACK.find(line) ?: continue
            if (pkg in CoastPlaySwap.PACKAGES && m.groupValues[1].toIntOrNull() in LIVE_STATES) return true
        }
        return false
    }

    /**
     * Pure: whether `dumpsys audio`'s focus stack (only that section: the event log below lists old requests too)
     * has an entry of CoastPlay's ("-- pack: com.coastplay --").
     */
    fun holdsAudioFocus(dumpsys: String): Boolean {
        val lines = dumpsys.lines()
        val i = lines.indexOfFirst { it.trim().startsWith("Audio Focus stack entries") }
        if (i < 0) return false
        for (raw in lines.drop(i + 1)) {
            val line = raw.trim()
            if (line.isEmpty() || !line.startsWith("source:")) break
            val pack = Regex("pack: (\\S+)").find(line)?.groupValues?.get(1)
            if (pack in CoastPlaySwap.PACKAGES) return true
        }
        return false
    }

    /**
     * Pure: whether `dumpsys activity services` output shows a foreground service that can mean a session: each
     * ServiceRecord on its own, ignoring CoastPlay's always-on keep-alive (class ending in KeepAlive, e.g.
     * com.shilapi.xcertplay.share.ShareKeepAlive).
     */
    fun sessionIn(dumpsys: String): Boolean {
        var cls: String? = null
        var fg = false
        fun counts() = fg && cls != null && !cls!!.substringAfterLast('.').substringAfterLast('/').endsWith("KeepAlive", ignoreCase = true)
        for (line in dumpsys.lineSequence()) {
            val rec = Regex("ServiceRecord\\{\\S+ \\S+ ([^}\\s]+)\\}").find(line)
            if (rec != null) {
                if (counts()) return true
                cls = rec.groupValues[1]; fg = false
            }
            if (cls != null && line.contains("isForeground=true")) fg = true
        }
        return counts()
    }

    /** Pure: why this build must not be installed (signer, version), or null. [follow]: a followed link's build. */
    fun buildRefusal(certs: List<String>, apkVersion: Long, releaseVersion: Long, installed: Long, follow: Boolean): String? = when {
        certs.size != 1 || certs[0] != MAINTAINER_CERT -> "the download isn't signed by CoastPlay's maintainer"
        !follow && apkVersion != releaseVersion -> "the download is version $apkVersion, the release says $releaseVersion"
        apkVersion <= installed -> "it isn't newer than the installed CoastPlay"
        else -> null
    }

    /** Pure: what identifies one release offer, to remember a refused one. */
    fun offerKey(rel: org.oceanlive.nova.update.Release) = "${rel.id}|${rel.version}|${rel.followKey}"

    fun refused(context: Context, rel: org.oceanlive.nova.update.Release) =
        isRefused(offerKey(rel), prefs(context).getString("coastRefused:${rel.target}", null), carState(context.packageManager))
    private fun rememberRefused(context: Context, rel: org.oceanlive.nova.update.Release, why: String) =
        prefs(context).edit().putString("coastRefused:${rel.target}", refusedKey(offerKey(rel), why, carState(context.packageManager))).apply()

    /** Pure: whether a refusal depends on what the car has installed (not newer, another CoastPlay there), not on the file. */
    fun carDependent(why: String) = why.contains("isn't newer") || why.contains("one CoastPlay per car")

    /** Pure: what the car has installed, for a refusal that depends on it ([carDependent]). */
    fun carState(installedPkg: String?, installed: Long) = "${installedPkg.orEmpty()}:$installed"
    private fun carState(pm: PackageManager) = carState(CoastPlaySwap.present(pm), installedVersion(pm))

    /**
     * Pure: what to remember for a refused offer or file [key]. A refusal that depends on the car is remembered with
     * [carState], so it ends when that changes (CoastPlay uninstalled or replaced); one that belongs to the file stays.
     */
    fun refusedKey(key: String, why: String, carState: String) = if (carDependent(why)) "$key#$carState" else key

    /** Pure: whether [key] was refused ([stored], from [refusedKey]) and still is with the car as it is now. */
    fun isRefused(key: String, stored: String?, carState: String) = stored != null && (stored == key || stored == "$key#$carState")

    /** The installed package the coastplay targets update (release builds only), or null with none installed. */
    fun updatable(pm: PackageManager): Boolean = CoastPlaySwap.present(pm).let { it == null || it == "com.coastplay" }

    /**
     * Installs [file] (blocking) with Android's install screen, on the ICC and the Nova Box alike. [whyNot] is asked
     * again right before the install starts: why it must wait now (see [whyWaiting]), or null when it may go ahead.
     * [auto]: nobody tapped for it, so the install screen opens only with Nova in front (update/NovaFront).
     */
    fun install(context: Context, file: File, rel: org.oceanlive.nova.update.Release, auto: Boolean = false, whyNot: () -> String? = { null }): Outcome {
        val pm = context.packageManager
        val info = archiveInfo(pm, file)       // parsed once: a followed download was already read when it came in
        @Suppress("DEPRECATION")
        val certs = info?.signatures?.map { certSha256(it.toByteArray()) }.orEmpty()
        val why = refusal(info?.packageName, CoastPlaySwap.present(pm))
            ?: buildRefusal(certs, info?.let { versionOf(it) } ?: 0, rel.version, installedVersion(pm), rel.follow)
        if (why != null) {
            rememberRefused(context, rel, why)
            if (rel.follow) {
                val e = prefs(context).edit().putString(followRefusedPref(rel.target), refusedKey(rel.followKey, why, carState(pm)))
                downloadedSha(context, rel.target, file)?.let { e.putString(followRefusedShaPref(rel.target), refusedKey(it, why, carState(pm))) }
                e.apply()
            }
            return Outcome.Refused(why)
        }
        whyNot()?.let { return Outcome.Later(it) }
        val pkg = info!!.packageName
        // Android's own install screen, on the ICC too (the owner's choice: never a quiet install through the car's ADB).
        // CoastPlayUsb gives CoastPlay its permissions when Android reports it installed.
        runCatching { org.oceanlive.nova.update.Updater.installWithAndroid(context, file, pkg, auto = auto) }
            .getOrElse { return Outcome.Later("the installer didn't open: ${it.message}") }
        if (rel.follow) {
            val e = prefs(context).edit().putString(followPref(rel.target), askedKey(rel.followKey, versionOf(info)))
            // the same file again at the link (a host whose date or tag changes every time) is known by its content
            downloadedSha(context, rel.target, file)?.let { e.putString(followAskedShaPref(rel.target), "$it|${versionOf(info)}") }
            e.apply()
        }
        return Outcome.Asked(pkg)
    }

    /** The install screen last asked for never opened (its session was dropped): the build at the followed link counts as new again. */
    fun installLost(context: Context) {
        val p = prefs(context)
        val e = p.edit()
        p.all.keys.filter { it.startsWith("coastFollow:") }.forEach { e.remove(it) }
        e.apply()
    }

    /* ---- a followed link: the maintainer's "newest build" download ---- */

    private const val FOLLOW_MAX = 300L * 1024 * 1024
    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    private fun followPref(target: String) = "coastFollow:$target"
    private fun followRefusedPref(target: String) = "coastFollowRefused:$target"
    private const val NOT_NEWER_PREFIX = "coastFollowNotNewer:"
    private fun notNewerPref(target: String) = NOT_NEWER_PREFIX + target
    const val FOLLOW_QUIET_MS = 24L * 3600 * 1000
    /** When a download of the link was last started (wall clock), however it ended. */
    private fun followTriedPref(target: String) = "coastFollowTriedAt:$target"
    /** After a download that failed, the next one nobody asked for waits this long (each can be hundreds of MB). */
    const val FOLLOW_RETRY_MS = 3600_000L
    /** The download that came in last ("file name|sha256"), the build an install screen was opened for ("sha256|version"),
     *  a refused one by content ([refusedKey] of its sha256), and when the link was last downloaded (wall clock). */
    private fun followShaPref(target: String) = "coastFollowSha:$target"
    private fun followAskedShaPref(target: String) = "coastFollowAskedSha:$target"
    private fun followRefusedShaPref(target: String) = "coastFollowRefusedSha:$target"
    private fun followFetchedPref(target: String) = "coastFollowFetchedAt:$target"
    /** At most one download of a followed link per this long (a link whose headers change on every request looked
     *  like a new build at every check: a full download and parse each time), unless the owner asked. */
    const val FOLLOW_MIN_MS = 6L * 3600 * 1000

    /** The download waiting to install, kept across a restart ([waitingRecord]): a followed download lived in memory
     *  only, so after a restart it was deleted as an orphan and the 6 h gate kept a new one from coming for hours. */
    private const val WAITING_PREFIX = "coastFollowWaiting:"
    private fun followWaitingPref(target: String) = WAITING_PREFIX + target

    /** Pure: the saved form of a waiting followed download ("name|length|modified|version|label|followKey"; the key,
     *  which has '|' in it, last and whole). */
    fun waitingRecord(name: String, length: Long, modified: Long, version: Long, key: String, label: String): String =
        "$name|$length|$modified|$version|${label.replace('|', '/')}|$key"

    /** A waiting download as saved: its file name, the link's key for it, its version and label. */
    data class Waiting(val name: String, val key: String, val version: Long, val label: String)

    /**
     * Pure: the waiting download saved in [stored] ([waitingRecord]) if it may still be installed: its file is there as
     * it was saved ([length], [modified] of the file now; length -1 = no file) and it is newer than the installed
     * CoastPlay ([installed], 0 = none). Otherwise null.
     */
    fun restoredWaiting(stored: String?, length: Long, modified: Long, installed: Long): Waiting? {
        val f = stored?.split('|', limit = 6)?.takeIf { it.size == 6 } ?: return null
        val len = f[1].toLongOrNull() ?: return null
        val mod = f[2].toLongOrNull() ?: return null
        val version = f[3].toLongOrNull() ?: return null
        if (length < 0 || len != length || mod != modified || version <= installed) return null
        return Waiting(f[0], f[5], version, f[4])
    }

    /** Pure: the file name a saved record ([waitingRecord]) keeps from the start-up clean-up of orphaned downloads. */
    fun waitingName(stored: String?): String? = stored?.substringBefore('|', "")?.takeIf { it.isNotEmpty() }

    /** The followed downloads saved as waiting to install (file names), kept by the Updater's orphan clean-up. */
    fun keptFollowFiles(context: Context): Set<String> = runCatching {
        prefs(context).all.filterKeys { it.startsWith(WAITING_PREFIX) }.values.mapNotNull { waitingName(it as? String) }.toSet()
    }.getOrDefault(emptySet())

    /** What a check of the followed link does: keep the download that waits, nothing (up to date), download, or download later. */
    enum class FollowStep { KEEP_WAITING, NOTHING, DOWNLOAD, LATER }

    /**
     * Pure: what a check of the followed link does, from the link's [key] now, the download waiting for Park
     * ([waitingKey], [waitingThere]: its file is there), whether the build at the link needs nothing ([skip]: the one
     * installed, or refused), a "not newer" answer less than a day ago ([quiet]), and whether a download is due
     * ([fetchDue], see [followFetchDue]). A gate that holds a new download back never drops the one that waits: a link
     * whose headers change on every request no longer matches the waiting one's key. [brokeOff]: only the wait after a
     * download that broke off holds it back ([FOLLOW_RETRY_MS]): there is a build to get, so that is never "up to date".
     */
    fun followStep(key: String, waitingKey: String?, waitingThere: Boolean, skip: Boolean, quiet: Boolean, fetchDue: Boolean,
                   brokeOff: Boolean = false): FollowStep = when {
        waitingThere && waitingKey == key -> FollowStep.KEEP_WAITING
        skip -> FollowStep.NOTHING
        quiet || !fetchDue -> if (waitingThere) FollowStep.KEEP_WAITING else if (brokeOff && !quiet) FollowStep.LATER else FollowStep.NOTHING
        else -> FollowStep.DOWNLOAD
    }

    /**
     * Pure: whether the followed link may be downloaded now: the owner asked ([force]), or [FOLLOW_MIN_MS] since the
     * last download and [FOLLOW_RETRY_MS] since the last try ([lastTryWall]: one that failed counts too).
     */
    fun followFetchDue(nowWall: Long, lastFetchWall: Long, force: Boolean, lastTryWall: Long = 0): Boolean = force ||
        ((lastFetchWall <= 0 || nowWall - lastFetchWall !in 0 until FOLLOW_MIN_MS) &&
            (lastTryWall <= 0 || nowWall - lastTryWall !in 0 until FOLLOW_RETRY_MS))

    /** Pure: a "not newer" answer less than a day old ([notNewerAt], wall clock) holds the next look, unless the owner asked. */
    fun followQuiet(nowWall: Long, notNewerAt: Long, force: Boolean): Boolean = !force && nowWall - notNewerAt in 0 until FOLLOW_QUIET_MS

    /** Pure: what to save for the build an install screen was opened for: the link's [key] and the build's [version]. */
    fun askedKey(key: String, version: Long): String = "$version@$key"

    /**
     * Pure: whether a download with content [sha] is a build already dealt with, so it isn't parsed or offered again:
     * the one an install screen was opened for ([asked], "sha|version") and CoastPlay has at least that version now
     * ([installed]), or one refused before with the car as it is now ([refused], see [isRefused]).
     */
    fun knownBuild(sha: String, asked: String?, installed: Long, refused: String?, carState: String): Boolean {
        if (isRefused(sha, refused, carState)) return true
        val (s, v) = asked?.split('|')?.takeIf { it.size == 2 } ?: return false
        val version = v.toLongOrNull() ?: return false
        return s == sha && installed > 0 && installed >= version
    }

    /** SHA-256 (lower-case hex) of a file, read in 64 KB steps. */
    fun fileSha256(file: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp -> val buf = ByteArray(64 * 1024); while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** The sha256 of [file] if it is the download that came in last for [target] (recorded by [fetchFollowed]). */
    private fun downloadedSha(context: Context, target: String, file: File): String? =
        prefs(context).getString(followShaPref(target), null)?.split('|')?.takeIf { it.size == 2 && it[0] == file.name }?.get(1)

    /** The last archive parsed ("path|length|modified" and what Android read from it): an install reads it from here. */
    @Volatile private var parsed: Pair<String, PackageInfo?>? = null
    private fun fileId(f: File) = "${f.path}|${f.length()}|${f.lastModified()}"

    /** Android's reading of an APK (packageName, version, signatures, permissions): heavy on the head unit (the whole
     *  archive is read and verified), so a file is parsed once and the result kept for its install. */
    @Suppress("DEPRECATION")
    private fun archiveInfo(pm: PackageManager, file: File): PackageInfo? {
        val id = fileId(file)
        parsed?.takeIf { it.first == id }?.let { return it.second }
        val info = pm.getPackageArchiveInfo(file.path, PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNATURES)
        parsed = id to info
        return info
    }

    /** Pure: SHA-256 (lower-case hex, no colons) of a certificate's encoded bytes. */
    fun certSha256(encoded: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(encoded).joinToString("") { "%02x".format(it) }

    /** Pure: the pin as the server sends it, normalised. */
    fun pin(signer: String) = signer.lowercase().replace(":", "").trim()

    /**
     * Pure: why a followed download must not be installed: not signed by exactly the pinned certificate, or not newer
     * than the installed build ([installed] 0 = none). Null when it may.
     */
    fun followRefusalOf(certs: List<String>, version: Long, signer: String, installed: Long): String? = when {
        pin(signer) != MAINTAINER_CERT -> "the link's certificate isn't CoastPlay's maintainer's"
        certs.size != 1 || certs[0] != MAINTAINER_CERT -> "the download isn't signed by CoastPlay's maintainer"
        version <= installed -> "it isn't newer than the installed CoastPlay"
        else -> null
    }

    private fun followRefusal(info: PackageInfo, signer: String, installed: Long): String? {
        @Suppress("DEPRECATION")
        val certs = info.signatures?.map { certSha256(it.toByteArray()) }.orEmpty()
        return followRefusalOf(certs, versionOf(info), signer, installed)
    }

    /**
     * Pure: whether the build at the link ([key]) needs no download: it is the one an install screen was opened for
     * ([asked], from [askedKey]) and CoastPlay has at least that version now (Cancel on that screen, or leaving it,
     * installs nothing: the build is offered again), or one refused before ([refusedKey], see [isRefused]) and still
     * refused with the car's installed CoastPlay as it is now ([carState]).
     */
    fun skipFollowed(key: String, asked: String?, refusedKey: String?, installed: Long, carState: String): Boolean {
        if (isRefused(key, refusedKey, carState)) return true
        val version = asked?.substringBefore('@', "")?.toLongOrNull() ?: return false   // none, or saved without a version before
        return asked.substringAfter('@') == key && installed > 0 && installed >= version
    }

    /** Pure: what identifies one build at the link without downloading it (its date and size). */
    fun followKey(lastModified: String?, length: Long, etag: String?): String = "${etag.orEmpty()}|${lastModified.orEmpty()}|$length"

    /**
     * Checks the followed link (blocking): when the file there changed since the build installed from it, downloads it
     * into [file] and returns it with its version, ready to install, if it is CoastPlay, signed by the pinned
     * certificate and newer than what is installed. Otherwise null.
     *
     * [job] makes the progress card (InstallCenter), asked only when a download really starts; the download, the
     * checks and a refusal are reported on it. [cancelled] (the card's Cancel) stops the download; [conn] gets the
     * running connection (null when done), so a Cancel can close it at once.
     */
    fun fetchFollowed(
        context: Context, rel: org.oceanlive.nova.update.Release, dir: File,
        waiting: Pair<org.oceanlive.nova.update.Release, File>? = null,
        job: (() -> org.oceanlive.nova.update.InstallBoard.Handle)? = null,
        cancelled: () -> Boolean = { false },
        conn: (java.net.HttpURLConnection?) -> Unit = {},
        force: Boolean = false,
    ): Pair<org.oceanlive.nova.update.Release, File>? {
        val head = open(rel.url, "HEAD")
        val key = followKey(head.getHeaderField("Last-Modified"), head.contentLengthLong, head.getHeaderField("ETag"))
        head.disconnect()
        val p = prefs(context)
        val installedNow = installedVersion(context.packageManager)
        // the download waiting for Park: in memory, or (after a restart) the one saved for it
        val held = waiting?.takeIf { it.second.exists() } ?: restoreWaiting(context, rel, dir, installedNow)
        val now = System.currentTimeMillis()
        val fetched = p.getLong(followFetchedPref(rel.target), 0)
        val fetchDue = followFetchDue(now, fetched, force, p.getLong(followTriedPref(rel.target), 0))
        val step = followStep(key, held?.first?.followKey, held != null,
            skip = skipFollowed(key, p.getString(followPref(rel.target), null), p.getString(followRefusedPref(rel.target), null),
                installedNow, carState(context.packageManager)),
            // a host whose date or tag changes for the same file: after a "not newer" answer, look again a day later at most
            quiet = followQuiet(now, p.getLong(notNewerPref(rel.target), 0), force),
            // a "new" build at every look (headers that change on every request): one download per FOLLOW_MIN_MS at most
            fetchDue = fetchDue, brokeOff = !fetchDue && followFetchDue(now, fetched, force))
        when (step) {
            FollowStep.KEEP_WAITING -> return held
            FollowStep.NOTHING -> { forgetWaiting(context, rel.target); return null }   // the caller deletes what waited
            FollowStep.LATER -> error("the last download didn't finish")      // a failed check: it comes back within the hour, not in 6 h
            FollowStep.DOWNLOAD -> {}
        }
        // one file per build at the link, so a newer download never replaces one an install is reading
        val file = File(dir, "${rel.target}-follow-${Integer.toHexString(key.hashCode())}.apk")
        val c = open(rel.url, "GET")
        if (c.contentLengthLong > FOLLOW_MAX) { c.disconnect(); error("the download is too big") }
        val length = c.contentLengthLong                    // -1 when the host doesn't say: the bar has no end
        if (length > 0 && !org.oceanlive.nova.update.downloadFits(dir.usableSpace, length)) { c.disconnect(); error("not enough free space in the car") }
        p.edit().putLong(followTriedPref(rel.target), now).apply()       // it starts now: a download that breaks off counts
        val card = job?.invoke()?.also { it.downloading(0, length) }
        val tmp = File(file.path + ".part")
        conn(c)
        try {
            c.inputStream.use { inp -> tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var total = 0L
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    total += n; if (total > FOLLOW_MAX) error("the download is too big")
                    if (cancelled()) throw java.util.concurrent.CancellationException("download cancelled")
                    out.write(buf, 0, n)
                    card?.downloading(total, length)
                }
            } }
        } catch (e: Exception) { tmp.delete(); throw e } finally { conn(null) }
        if (!tmp.renameTo(file)) error("can't keep the download")
        p.edit().putLong(followFetchedPref(rel.target), System.currentTimeMillis()).apply()
        card?.verifying()
        val pm = context.packageManager
        // the same content as a build already dealt with (offered, refused): not parsed or offered again
        val sha = fileSha256(file)
        p.edit().putString(followShaPref(rel.target), "${file.name}|$sha").apply()
        if (knownBuild(sha, p.getString(followAskedShaPref(rel.target), null), installedVersion(pm),
                p.getString(followRefusedShaPref(rel.target), null), carState(pm))) {
            file.delete()
            // known by its content: remembered by the link's key too, so the next check needs no download
            p.getString(followAskedShaPref(rel.target), null)?.split('|')?.takeIf { it.size == 2 && it[0] == sha }?.get(1)?.toLongOrNull()
                ?.let { p.edit().putString(followPref(rel.target), askedKey(key, it)).apply() }
            android.util.Log.i("CoastPlayInstall", "followed link: the same build as before, nothing new")
            card?.done("Up to date ✓")
            return null
        }
        val info = archiveInfo(pm, file)
        val why = refusal(info?.packageName, CoastPlaySwap.present(pm))
            ?: followRefusal(info!!, rel.signer, installedVersion(pm))
        if (why != null) {
            file.delete()
            if (why.contains("isn't newer")) prefs(context).edit().putLong(notNewerPref(rel.target), System.currentTimeMillis()).apply()
            // the same file again later is the same answer while the car has the same CoastPlay: remember it, so it
            // isn't downloaded every check
            prefs(context).edit().putString(followRefusedPref(rel.target), refusedKey(key, why, carState(pm)))
                .putString(followRefusedShaPref(rel.target), refusedKey(sha, why, carState(pm))).apply()
            android.util.Log.i("CoastPlayInstall", "followed link: $why")
            // not newer: nothing to do, not a failure; anything else won't change on a Retry (no Retry button)
            if (why.contains("isn't newer")) card?.done("Up to date ✓") else card?.fail(why)
            return null
        }
        val v = versionOf(info!!)
        val label = info.versionName ?: v.toString()
        // kept across a restart: the next check uses it again instead of the clean-up deleting it
        p.edit().putString(followWaitingPref(rel.target), waitingRecord(file.name, file.length(), file.lastModified(), v, key, label)).apply()
        return rel.copy(version = v, label = label, size = file.length(), followKey = key) to file
    }

    /** The waiting download saved before a restart ([waitingRecord]), if its file is there and still newer than
     *  [installed]; a saved one that may not be installed any more is deleted. */
    private fun restoreWaiting(context: Context, rel: org.oceanlive.nova.update.Release, dir: File, installed: Long): Pair<org.oceanlive.nova.update.Release, File>? {
        val stored = prefs(context).getString(followWaitingPref(rel.target), null) ?: return null
        val file = waitingName(stored)?.let { File(dir, it) }
        val w = restoredWaiting(stored, if (file?.exists() == true) file.length() else -1, file?.lastModified() ?: 0, installed)
        if (w == null || file == null) { file?.delete(); forgetWaiting(context, rel.target); return null }
        return rel.copy(version = w.version, label = w.label, size = file.length(), followKey = w.key) to file
    }

    /** Nothing waits for [target] any more (installed, dropped, up to date). */
    fun forgetWaiting(context: Context, target: String) {
        prefs(context).edit().remove(followWaitingPref(target)).apply()
    }

    /** An https connection that follows redirects only to https. */
    private fun open(url: String, method: String): java.net.HttpURLConnection {
        var link = url
        repeat(6) {
            val u = java.net.URL(link)
            require(u.protocol == "https") { "only https downloads" }
            val c = u.openConnection() as java.net.HttpURLConnection
            c.instanceFollowRedirects = false
            c.requestMethod = method
            c.setRequestProperty("User-Agent", "Driftwood")   // Android's own names the screen's model and build (PRIVACY.md)
            c.connectTimeout = 20_000; c.readTimeout = 60_000
            val code = c.responseCode
            if (code in 300..399) { link = java.net.URL(u, c.getHeaderField("Location")).toString(); c.disconnect(); return@repeat }
            if (code != 200) { c.disconnect(); error("HTTP $code") }
            return c
        }
        error("too many redirects")
    }

    /**
     * Grants CoastPlay's runtime permissions and its overlay; each one on its own, failures only logged. False when the
     * car's ADB wasn't there for them.
     */
    fun grant(context: Context, pkg: String): Boolean {
        val pm = context.packageManager
        val requested = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS).requestedPermissions?.toList() }
            .getOrNull().orEmpty()
        val dangerous = { name: String ->
            runCatching {
                @Suppress("DEPRECATION")
                pm.getPermissionInfo(name, 0).protectionLevel and PermissionInfo.PROTECTION_MASK_BASE == PermissionInfo.PROTECTION_DANGEROUS
            }.getOrDefault(false)
        }
        for (cmd in grantCommands(pkg, requested, dangerous)) {
            val e = runCatching { LocalAdb.exec(cmd, 20_000) }.exceptionOrNull() ?: continue
            android.util.Log.i("CoastPlayInstall", "$cmd: ${e.message}")
            if (e is java.net.ConnectException || !LocalAdb.available()) return false      // no ADB: the rest would wait and fail too
        }
        return true
    }

    /**
     * "Display over other apps" for a CoastPlay that got its permissions before: only while nobody chose it (Android's
     * default is off). Switched off in Android's Settings it stays off.
     */
    fun grantOverlayUnlessOff(pkg: String) {
        val mode = runCatching { LocalAdb.exec("appops get $pkg SYSTEM_ALERT_WINDOW", 20_000) }.getOrNull() ?: return
        if (overlayUndecided(mode)) runCatching { LocalAdb.exec("appops set $pkg SYSTEM_ALERT_WINDOW allow", 20_000) }
    }

    /** Pure: whether `appops get` ([out]) says nobody allowed or refused the overlay yet ("No operations.", "default"). */
    fun overlayUndecided(out: String): Boolean =
        out.contains("No operations") || Regex("SYSTEM_ALERT_WINDOW:\\s*default").containsMatchIn(out)
}
