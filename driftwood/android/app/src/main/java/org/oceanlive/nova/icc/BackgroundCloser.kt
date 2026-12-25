package org.oceanlive.nova.icc

import android.app.ActivityManager
import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import java.util.concurrent.Executors

/**
 * The Android side of Settings, "Close apps in the background" ([BackgroundClose] has the rules and the timers).
 * BackButtonService tells it each app that comes to the front ([onFront]); the app that left gets a timer, cancelled
 * if it comes back in time. When a timer runs out, every exclusion is checked again (on Driftwood's closer thread),
 * then the app is closed: ActivityManager.killBackgroundProcesses first, and only if it is still running,
 * `am force-stop` through the car's ADB when that answers (never a pm command). Each close goes to the Drive log.
 */
object BackgroundCloser {
    private const val PREFS = "bg_close"
    private const val KEY_ON = "on"
    private const val KEY_DELAY = "delayMs"
    private const val KEY_KEEP = "keepPlaying"
    private const val KEY_EXCEPTIONS = "exceptions"

    private val book = BackgroundClose.Book()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "bg-close").apply { isDaemon = true } }

    // ---- settings ----

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(c: Context): BackgroundClose.Config {
        val p = prefs(c)
        return BackgroundClose.Config(
            on = p.getBoolean(KEY_ON, false),
            delayMs = BackgroundClose.delayOrDefault(p.getLong(KEY_DELAY, BackgroundClose.DEFAULT_DELAY_MS)),
            keepPlaying = p.getBoolean(KEY_KEEP, true),
            exceptions = p.getStringSet(KEY_EXCEPTIONS, null).orEmpty().toSet(),
        )
    }

    fun save(c: Context, config: BackgroundClose.Config) {
        prefs(c).edit().putBoolean(KEY_ON, config.on).putLong(KEY_DELAY, BackgroundClose.delayOrDefault(config.delayMs))
            .putBoolean(KEY_KEEP, config.keepPlaying)
            .putStringSet(KEY_EXCEPTIONS, HashSet(config.exceptions.take(BackgroundClose.MAX_EXCEPTIONS))).apply()
        if (!config.on) book.clear()
    }

    // ---- timers ----

    /** An app came to the front (BackButtonService, main thread): the app it replaced gets its timer. */
    fun onFront(c: Context, pkg: String) {
        val config = runCatching { load(c) }.getOrNull() ?: return
        val now = SystemClock.elapsedRealtime()
        val started = book.onFront(pkg, now, c.packageName, config.exceptions)
        if (!config.on || started == null) { if (!config.on) book.clear(); return }
        val app = c.applicationContext
        val delay = config.delayMs
        main.postDelayed({ worker.execute { runCatching { expire(app, started, delay) } } }, delay)
    }

    /** The timer for [pkg] ran out (closer thread). */
    private fun expire(c: Context, pkg: String, delayMs: Long) {
        val now = SystemClock.elapsedRealtime()
        val config = load(c)
        if (!config.on) { book.clear(); return }
        // a newer timer (the app came back and left again) runs out by itself later
        if (!book.due(pkg, now, delayMs)) return
        if (!book.allowed(pkg, now)) { book.drop(pkg); return }
        val facts = facts(c, pkg)
        val keep = BackgroundClose.keep(pkg, config, facts)
        if (keep != null) {
            book.drop(pkg)
            keep.log?.let { DriveLog.add("Kept ${label(c, pkg)} open in the background ($it)") }
            return
        }
        val leftAtWall = System.currentTimeMillis() - (now - (book.leftAt(pkg) ?: now))
        book.closing(pkg, now)
        close(c, pkg, config.delayMs, leftAtWall)
    }

    private fun close(c: Context, pkg: String, delayMs: Long, leftAtWall: Long) {
        val name = label(c, pkg)
        DriveLog.add(when (shut(c, pkg) { BackgroundClose.backgroundConfirmed(usage(c, pkg, leftAtWall), leftAtWall) } ?: return) {
            Shut.CLOSED, Shut.TOLD -> BackgroundClose.closedLine(name, delayMs)
            Shut.NO_ADB -> "Couldn't close $name (the car's ADB didn't answer)"
            Shut.RUNS -> "Couldn't fully close $name (still running; the car's ADB isn't answering)"
        })
    }

    /** How closing an app ended; [TOLD]: Android was asked, and doesn't say whether it did. */
    private enum class Shut { CLOSED, TOLD, NO_ADB, RUNS }

    /** Closes [pkg]; null: it came to the front meanwhile, so it stays. [inBackground]: whether it surely isn't in front, where Android doesn't tell what runs. */
    private fun shut(c: Context, pkg: String, inBackground: () -> Boolean): Shut? {
        val am = c.getSystemService(ActivityManager::class.java) ?: return null
        runCatching { am.killBackgroundProcesses(pkg) }
        Thread.sleep(1500)
        // the front may have changed meanwhile: never force-stop an app the owner just opened again
        if (book.front == pkg || BackButtonService.frontPackage == pkg) return null
        val alive = processes(c)?.let { list -> list.any { pkg in it.pkgList.orEmpty() } }
        // Android hides other apps' processes from Driftwood (alive null): the car's ADB is used only when Android's
        // usage events confirm the app really is in the background (never a window on the other display or a dialog)
        val confirmed = alive != null || inBackground()
        val adb = if (alive == false || !confirmed) false else BackgroundClose.safePackage(pkg) && runCatching { LocalAdb.answersNow() }.getOrDefault(false)
        var next = BackgroundClose.afterKill(alive, adb, confirmed)
        if (next == BackgroundClose.Next.CHECK_WITH_ADB) {
            val pid = runCatching { LocalAdb.exec("pidof $pkg", 5000, waitMs = 2000, retry = false).trim() }.getOrDefault("")
            next = if (pid.isEmpty()) BackgroundClose.Next.DONE else BackgroundClose.Next.FORCE_STOP
        }
        return when (next) {
            BackgroundClose.Next.DONE -> if (alive == null && !adb) Shut.TOLD else Shut.CLOSED
            BackgroundClose.Next.FORCE_STOP ->
                if (runCatching { LocalAdb.exec("am force-stop $pkg", 10_000, waitMs = 3000, retry = false); true }.getOrDefault(false)) Shut.CLOSED else Shut.NO_ADB
            else -> Shut.RUNS
        }
    }

    // ---- "Close" on an app's icon ----

    /** Why [pkg] would stay open after a tap on "Close" (BackgroundClose.staysOpen); null: it closes. Off the main thread. */
    fun staysOpen(c: Context, pkg: String): String? = runCatching { BackgroundClose.staysOpen(pkg, load(c), facts(c, pkg)) }.getOrDefault(BackgroundClose.NEEDED)

    /**
     * Closes [pkg] now, as the driver asked (hold its icon in Apps), also with the timer switched off; [done] gets the words for
     * it, on the main thread. The same way and the same apps that stay as with the timer.
     */
    fun closeNow(c: Context, pkg: String, name: String, done: (String) -> Unit) {
        val app = c.applicationContext
        worker.execute {
            val words = runCatching {
                staysOpen(app, pkg) ?: run {
                    book.closing(pkg, SystemClock.elapsedRealtime())
                    val now = System.currentTimeMillis()
                    // Driftwood's own page is in front, not only its floating window over that app; else Android's record of today says so
                    val shut = shut(app, pkg) { BackButtonService.frontPackage == app.packageName || BackgroundClose.backgroundConfirmed(usage(app, pkg, now - TODAY_MS), now) }
                    BackgroundClose.closedWords(name, when (shut) { Shut.CLOSED -> true; Shut.TOLD -> null; null -> return@run "$name is on the screen again"; else -> false })
                        .also { DriveLog.add("$it (asked for in Apps)") }
                }
            }.getOrElse { "Couldn't close $name" }
            main.post { done(words) }
        }
    }
    private const val TODAY_MS = 12 * 3_600_000L

    // ---- facts ----

    /** [pkg]'s last move to the front / to the background (UsageStatsManager), or null without usage access. */
    @Suppress("DEPRECATION")
    private fun usage(c: Context, pkg: String, leftAtWall: Long): BackgroundClose.Usage? = runCatching {
        val ops = c.getSystemService(android.app.AppOpsManager::class.java) ?: return null
        val mode = ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), c.packageName)
        val granted = mode == android.app.AppOpsManager.MODE_ALLOWED || (mode == android.app.AppOpsManager.MODE_DEFAULT &&
            c.checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED)
        if (!granted) return null
        val usm = c.getSystemService(android.app.usage.UsageStatsManager::class.java) ?: return null
        val end = System.currentTimeMillis()
        val events = usm.queryEvents(minOf(leftAtWall, end) - 30 * 60_000L, end) ?: return null
        val e = android.app.usage.UsageEvents.Event()
        var fg: Long? = null; var bg: Long? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.packageName != pkg) continue
            when (e.eventType) {
                android.app.usage.UsageEvents.Event.MOVE_TO_FOREGROUND -> fg = e.timeStamp
                android.app.usage.UsageEvents.Event.MOVE_TO_BACKGROUND -> bg = e.timeStamp
            }
        }
        BackgroundClose.Usage(fg, bg)
    }.getOrNull()

    /** Other apps' processes, or null when Android shows Driftwood only its own (it then can't tell). */
    private fun processes(c: Context): List<ActivityManager.RunningAppProcessInfo>? {
        val list = runCatching { c.getSystemService(ActivityManager::class.java)?.runningAppProcesses }.getOrNull() ?: return null
        val others = list.any { p -> p.pkgList.orEmpty().any { !BackgroundClose.isDriftwood(it, c.packageName) } }
        return if (others) list else null
    }

    private fun facts(c: Context, pkg: String): BackgroundClose.Facts {
        val pm = c.packageManager
        val app = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()?.let {
            BackgroundClose.AppInfo(it.flags and ApplicationInfo.FLAG_SYSTEM != 0, it.flags and ApplicationInfo.FLAG_PERSISTENT != 0, it.sourceDir)
        }
        val home = runCatching {
            pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
        }.getOrNull()?.takeIf { it != "android" }
        val am = c.getSystemService(AudioManager::class.java)
        val importance = processes(c)?.filter { pkg in it.pkgList.orEmpty() }?.minOfOrNull { it.importance }
        val coast = if (BackButtonService.coastActive()) CoastPlaySwap.PACKAGES.toSet() else emptySet()
        return BackgroundClose.Facts(
            nova = c.packageName,
            front = BackButtonService.frontPackage,
            home = home,
            imes = imes(c),
            accessibility = packagesOf(secure(c, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)),
            app = app,
            playing = playing(c),
            musicActive = runCatching { am?.isMusicActive == true }.getOrDefault(false),
            lastMedia = org.oceanlive.nova.media.Media.now.value?.takeIf { it.playing }?.packageName,
            ongoing = ongoing(c),
            inCall = runCatching { am?.mode == AudioManager.MODE_IN_CALL || am?.mode == AudioManager.MODE_IN_COMMUNICATION }.getOrDefault(false) ||
                runCatching { c.getSystemService(android.telephony.TelephonyManager::class.java)?.callState != android.telephony.TelephonyManager.CALL_STATE_IDLE }
                    .getOrDefault(false),
            startWithCar = runCatching { StartWithCar.load(c).entries.filter { it.on }.map { it.pkg }.toSet() }.getOrDefault(emptySet()) + coast,
            importance = importance,
        )
    }

    private fun secure(c: Context, key: String): String = runCatching { Settings.Secure.getString(c.contentResolver, key) }.getOrNull().orEmpty()

    private fun packagesOf(flat: String): Set<String> =
        flat.split(':').mapNotNull { s -> s.trim().takeIf { it.isNotEmpty() }?.let { ComponentName.unflattenFromString(it)?.packageName ?: it.substringBefore('/') } }.toSet()

    /** The default keyboard and every enabled one ("pkg/cls;subtype;subtype:pkg2/cls2"). */
    private fun imes(c: Context): Set<String> =
        packagesOf(secure(c, Settings.Secure.DEFAULT_INPUT_METHOD)) +
            packagesOf(secure(c, Settings.Secure.ENABLED_INPUT_METHODS).split(':').joinToString(":") { it.substringBefore(';') })

    /** Apps whose media session plays, or null when Driftwood may not read sessions (no notification access). */
    private fun playing(c: Context): Set<String>? = runCatching {
        c.getSystemService(MediaSessionManager::class.java)!!.getActiveSessions(org.oceanlive.nova.media.Media.component(c))
            .filter { val s = it.playbackState?.state; s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING }
            .map { it.packageName }.toSet()
    }.getOrNull()

    /** Apps with an ongoing navigation / foreground-service notification, or null without notification access. */
    private fun ongoing(c: Context): Set<String>? {
        val l = org.oceanlive.nova.ui.QuickNotes.activeListener() ?: return null
        return runCatching {
            l.activeNotifications.orEmpty().filter { sbn ->
                val n = sbn.notification
                n != null && BackgroundClose.ongoingKeeps(n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0, sbn.isOngoing, n.category)
            }.map { it.packageName }.toSet()
        }.getOrNull()
    }

    private fun label(c: Context, pkg: String): String = runCatching {
        c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)
}
