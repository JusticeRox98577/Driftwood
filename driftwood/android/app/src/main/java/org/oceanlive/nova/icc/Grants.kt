package org.oceanlive.nova.icc

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Process
import android.util.Log
import kotlin.concurrent.thread
import org.oceanlive.nova.perf.CompilePolicy
import org.oceanlive.nova.perf.PerfMath

/**
 * Keeps the permissions Nova was given through ADB. An update can drop them (seen on the Ocean's ICC:
 * READ_LOGS gone after 11 -> 12), and then the battery values from Fisker's log stop. At start, if the
 * head unit's ADB answers and READ_LOGS is missing, Nova grants them again and restarts once, parked and left alone (a
 * new permission's group only applies to a fresh process). At most once per app version, so it can't loop. The first
 * time it gives itself everything the tour's "Setting up" page names; after that only what the car data needs, so what
 * the owner switched off (location, notification access) stays off.
 */
object Grants {
    private const val TAG = "Grants"

    /**
     * The setup's "Try again" (blocking): grants now, whatever was tried before, and says what Android answered if
     * READ_LOGS is still missing. When it worked, Nova restarts once so the permission applies. [all] false: only what the
     * car data and the car's settings need (Car buttons, "Keys over other apps"), nothing the owner may have switched off.
     */
    fun grantNow(context: Context, all: Boolean = true): String? {
        val app = context.applicationContext
        val bridge = runCatching { BridgeSetup.ensureStarted(app) }.getOrDefault(false)   // start the bridge if it's installed
        val adb = LocalAdb.available()
        if (!bridge && !adb) return "The car's ADB didn't answer."
        val pkg = app.packageName
        val out = StringBuilder()
        runGrants(app, if (all) commands(pkg) else carDataCommands(pkg), out, adb)   // the bridge's system shell first, then the car's adbd
        val listed = if (adb) runCatching { LocalAdb.exec("dumpsys package $pkg | grep -i 'read_logs'", 20_000).trim() }
            .getOrElse { "" } else ""
        DriveLog.add("permissions: " + out.toString().replace('\n', ' ') + "| dumpsys: " + listed.replace('\n', ' ').ifEmpty { "nothing" })
        val granted = listed.contains("granted=true") ||
            app.checkSelfPermission("android.permission.READ_LOGS") == PackageManager.PERMISSION_GRANTED
        if (!granted) return "Android didn't grant it. " + out.lineSequence().firstOrNull().orEmpty().take(150) +
            (if (listed.isNotEmpty()) " | Android lists: " + listed.take(120) else "")
        // the whole list was given now: from here on [ensure] only puts back what the car data needs
        if (all) app.getSharedPreferences("grants", Context.MODE_PRIVATE).let { p -> if (!p.contains("tried")) p.edit().putString("tried", "set-up").commit() }
        restart(app)
        return null
    }

    /** Pure: what the car data and the car's settings need: put back whenever an update dropped them. */
    fun carDataCommands(pkg: String) = listOf(
        "pm grant $pkg android.permission.READ_LOGS",
        "pm grant $pkg android.permission.DUMP",
        "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS",
    )

    /**
     * Pure: everything the set-up gives Driftwood, once (the tour's "Setting up" page says so; "Try again" there asks
     * for it too). The phone's call state isn't here: it comes with the microphone ([grantMic]).
     */
    fun commands(pkg: String) = carDataCommands(pkg) + listOf(
        "pm grant $pkg android.permission.PACKAGE_USAGE_STATS",
        "pm grant $pkg android.permission.ACCESS_FINE_LOCATION",
        "pm grant $pkg android.permission.ACCESS_COARSE_LOCATION",
        "cmd notification allow_listener $pkg/org.oceanlive.nova.media.MediaListener",
    )

    /** Pure: a plain pm/cmd grant line as a bridge "SH" line. The only builder of an "SH grant" line in the app. */
    private fun sh(cmd: String) = "SH $cmd"

    /**
     * Pure: the complete, fixed set of "SH" lines the vehicle-data bridge may run for Driftwood ([pkg] is Driftwood's
     * own package). Every one is a `pm grant`/`cmd notification` for Driftwood itself, built only from [pkg] and the
     * hardcoded permission lists above: there is no other input, so the bridge's system shell can never run anything
     * else from here. [VhalBridge.grant] refuses any line not in this set. Checked in FiskerLauncherTest.
     */
    fun bridgeGrantLines(pkg: String): Set<String> =
        (commands(pkg) + "pm grant $pkg $MIC" + "pm grant $pkg $PHONE" + if (org.oceanlive.nova.phone.Calls.OFFERED) PHONE_BOOK.map { "pm grant $pkg $it" } else emptyList()).map(::sh).toSet()

    /**
     * Runs each of [cmds] (plain pm/cmd lines) once: through the bridge's system shell first (it survives the car's
     * adbd closing and can grant what the plain shell can't), then, for any the bridge didn't run, through the car's
     * adbd. Appends one line per command to [out]. Off the main thread. [adb]: whether the car's adbd answered.
     */
    private fun runGrants(app: Context, cmds: List<String>, out: StringBuilder, adb: Boolean) {
        val pkg = app.packageName
        VhalBridge.ownPackage = pkg
        val allow = bridgeGrantLines(pkg)
        for (c in cmds) {
            val line = sh(c)
            val viaBridge = line in allow && runCatching { VhalBridge.grant(line) }.getOrDefault(false)
            val how = when {
                viaBridge -> "bridge ok"
                !adb -> "no adb"
                else -> runCatching { LocalAdb.exec("$c 2>&1; echo rc=$?", 20_000).trim() }.getOrElse { "failed: ${it.message}" }
            }
            out.append(c.substringAfterLast('.').substringAfterLast(' ')).append(": ").append(how.replace('\n', ' ')).append('\n')
        }
    }

    /** Back in a second as a fresh process, so a new permission (or freshly compiled code) applies. */
    private fun restart(app: Context) {
        // the tap that started this is a while ago, and the new process opens Driftwood before it can read the gear
        while (org.oceanlive.nova.car.Driving.reversing(org.oceanlive.nova.Hub.state.value.vehicle)) Thread.sleep(500)
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return
        val pi = PendingIntent.getActivity(app, 7, launch, PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        app.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC, System.currentTimeMillis() + 1500, pi)
        Process.killProcess(Process.myPid())
    }

    /**
     * Location for Navigate (blocking: off the main thread), over the car's ADB, without restarting Driftwood (Android
     * checks location per request). Returns null when it worked, or why not ("no ADB" when the car's ADB doesn't
     * answer: the caller then asks Android's own permission dialog).
     */
    fun grantLocation(context: Context): String? {
        val app = context.applicationContext
        if (org.oceanlive.nova.nav.GpsStatus.hasPermission(app)) return null
        // only the head unit has a local ADB (elsewhere asking it would just wait 12 s before Android's dialog)
        if (!runCatching { org.oceanlive.nova.Platform.isIcc(app) }.getOrDefault(false)) return NO_ADB
        val pkg = app.packageName
        // the bridge's system shell first (it stays open); only if it isn't there do we need the car's adbd
        if (runCatching { VhalBridge.available() }.getOrDefault(false)) {
            VhalBridge.ownPackage = pkg
            for (p in listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION"))
                runCatching { VhalBridge.grant(sh("pm grant $pkg $p")) }
            if (org.oceanlive.nova.nav.GpsStatus.hasPermission(app)) { DriveLog.add("location: bridge"); return null }
        }
        // one short try on adbd: the driver is waiting on the button, and Android's dialog follows when it doesn't answer
        if (!runCatching { LocalAdb.answersNow() }.getOrDefault(false)) return NO_ADB
        val out = listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION").joinToString(" ") { p ->
            runCatching { LocalAdb.exec("pm grant ${app.packageName} $p 2>&1", 20_000).trim() }.getOrElse { it.message.orEmpty() }
        }.trim()
        DriveLog.add("location: " + out.ifEmpty { "granted" })
        return if (org.oceanlive.nova.nav.GpsStatus.hasPermission(app)) null else "Android didn't grant it" + (if (out.isNotEmpty()) ": ${out.take(200)}" else ".")
    }

    /** [grantLocation]'s answer when the car's ADB doesn't answer. */
    const val NO_ADB = "The car's ADB didn't answer."

    /** The phone's contacts and its last calls, for the Phone page (phone/PhoneBook.kt); only in a build that has the page. */
    val PHONE_BOOK = listOf(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_CALL_LOG)

    /** The Phone page's reading of names and last calls is allowed; without it calls still work, with numbers. */
    fun phoneBookGranted(c: Context): Boolean = PHONE_BOOK.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /**
     * What the Phone page reads (blocking: off the main thread), as [grantLocation]: through the bridge, then the car's ADB,
     * without a restart. Null when it worked, else why not; [NO_ADB]: the caller asks Android's own question.
     */
    fun grantPhone(context: Context): String? {
        val app = context.applicationContext
        fun missing() = (PHONE_BOOK + PHONE).filter { app.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (!org.oceanlive.nova.phone.Calls.OFFERED || missing().isEmpty()) return null
        val pkg = app.packageName
        if (runCatching { VhalBridge.available() }.getOrDefault(false)) {
            VhalBridge.ownPackage = pkg
            for (p in missing()) runCatching { VhalBridge.grant(sh("pm grant $pkg $p")) }
            if (missing().isEmpty()) return null
        }
        if (!runCatching { LocalAdb.answersNow() }.getOrDefault(false)) return if (phoneBookGranted(app)) null else NO_ADB
        for (p in missing()) runCatching { LocalAdb.exec("pm grant $pkg $p 2>&1", 20_000) }
        return if (phoneBookGranted(app)) null else "Android didn't grant it."
    }

    /** The microphone, for voice commands (voice/VoiceEngine.kt). Needs no restart: Android checks it per recording. */
    const val MIC = "android.permission.RECORD_AUDIO"

    fun micGranted(context: Context) = context.checkSelfPermission(MIC) == PackageManager.PERMISSION_GRANTED

    /** The phone's call state, granted with the microphone: Nova leaves the microphone mute alone during a call. */
    const val PHONE = "android.permission.READ_PHONE_STATE"

    fun phoneGranted(context: Context) = context.checkSelfPermission(PHONE) == PackageManager.PERMISSION_GRANTED

    /**
     * Grants the microphone over the car's ADB (blocking: off the main thread). Returns null when it worked, or why not.
     * Used by the setup's Permissions step, Settings, Voice and [ensureMic].
     */
    fun grantMic(context: Context): String? {
        val app = context.applicationContext
        if (micGranted(app) && phoneGranted(app)) return null
        val pkg = app.packageName
        if (runCatching { VhalBridge.available() }.getOrDefault(false)) {   // the bridge's system shell first
            VhalBridge.ownPackage = pkg
            for (p in listOf(PHONE, MIC)) runCatching { VhalBridge.grant(sh("pm grant $pkg $p")) }
            if (micGranted(app)) { org.oceanlive.nova.voice.VoiceEngine.refresh(app); DriveLog.add("microphone: bridge"); return null }
        }
        if (!runCatching { LocalAdb.available() }.getOrDefault(false)) return if (micGranted(app)) null else "The car's ADB didn't answer."
        // the call state is best effort: only the microphone's answer is reported
        if (!phoneGranted(app)) runCatching { LocalAdb.exec("pm grant ${app.packageName} $PHONE", 20_000) }
        if (micGranted(app)) return null
        val out = runCatching { LocalAdb.exec("pm grant ${app.packageName} $MIC 2>&1", 20_000).trim() }.getOrElse { it.message.orEmpty() }
        DriveLog.add("microphone: " + out.ifEmpty { "granted" })
        org.oceanlive.nova.voice.VoiceEngine.refresh(app)
        return if (micGranted(app)) null else "Android didn't grant it" + (if (out.isNotEmpty()) ": ${out.take(200)}" else ".")
    }

    /**
     * At start: voice commands are on (the owner switched them on) but the microphone isn't granted (a Nova from before voice, or an update that
     * dropped it): grant it, at most once per app version, without restarting Nova.
     */
    fun ensureMic(context: Context) {
        val app = context.applicationContext
        if ((micGranted(app) && phoneGranted(app)) || !org.oceanlive.nova.ui.VoicePrefs.enabled(app)) return
        val prefs = app.getSharedPreferences("grants", Context.MODE_PRIVATE)
        val version = runCatching { @Suppress("DEPRECATION") app.packageManager.getPackageInfo(app.packageName, 0).versionCode.toString() }.getOrDefault("?")
        if (prefs.getString("micTried", null) == version) return
        thread(name = "grant-mic", isDaemon = true) {
            if (!runCatching { LocalAdb.available() }.getOrDefault(false)) return@thread
            prefs.edit().putString("micTried", version).apply()
            grantMic(app)
        }
    }

    fun ensure(context: Context) {
        val app = context.applicationContext
        if (app.checkSelfPermission("android.permission.READ_LOGS") == PackageManager.PERMISSION_GRANTED) return
        val prefs = app.getSharedPreferences("grants", Context.MODE_PRIVATE)
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName + "/" +
            @Suppress("DEPRECATION") app.packageManager.getPackageInfo(app.packageName, 0).versionCode }.getOrDefault("?")
        if (prefs.getString("tried", null) == version) return
        thread(name = "grants", isDaemon = true) {
            val bridge = runCatching { BridgeSetup.ensureStarted(app) }.getOrDefault(false)   // cold install: bring the bridge up first
            val adb = LocalAdb.available()
            if (!bridge && !adb) return@thread
            val first = !prefs.contains("tried")
            prefs.edit().putString("tried", version).commit()
            runGrants(app, if (first) commands(app.packageName) else carDataCommands(app.packageName), StringBuilder(), adb)
            // refused: a restart would change nothing
            if (app.checkSelfPermission("android.permission.READ_LOGS") != PackageManager.PERMISSION_GRANTED) {
                Log.i(TAG, "READ_LOGS still not granted: no restart"); return@thread
            }
            restartWhenSafe(app, "permissions: restarting once so they apply")
        }
    }

    /**
     * Frees memory once per car start, in Park: closes the background processes of the apps the owner installed
     * (`am kill` per third-party app, which Android only does where it is safe: nothing on screen or playing).
     * Never Fisker's, Harman's, TomTom's, Bluetooth or Android's own processes: the old `am kill-all` closed Fisker's
     * navigation and voice services too, which made Fisker's app crash and the car's Bluetooth restart (owner's car,
     * 2026-12-08), nor the apps the owner starts with the car ([keepRunning]). Settings, Nova while driving, can turn it
     * off. The gear often comes a while after the start: waits for it up to [FREE_GEAR_WAIT_MS]; still unknown: not done.
     */
    fun freeMemoryOnStart(context: Context) {
        val app = context.applicationContext
        val p = app.getSharedPreferences("nova", Context.MODE_PRIVATE)
        if (!p.getBoolean("freeMemoryOnStart", true) || p.getString("freedBootId", null) == BootId.now) return
        thread(name = "free-memory", isDaemon = true) {
            val until = android.os.SystemClock.elapsedRealtime() + FREE_GEAR_WAIT_MS
            while (!gearKnown() && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(2_000)
            if (!shouldFreeMemory(parkedNow(), p.getString("freedBootId", null), BootId.now)) return@thread
            p.edit().putString("freedBootId", BootId.now).apply()
            if (runCatching { LocalAdb.available() }.getOrDefault(false))
                runCatching { LocalAdb.exec(freeMemoryCommand(app.packageName, keepRunning(app)), 60_000) }
        }
    }

    private const val FREE_GEAR_WAIT_MS = 120_000L

    /** The apps the owner starts with the car (icc/StartWithCar.kt): meant to keep running. */
    fun keepRunning(context: Context): Set<String> =
        runCatching { StartWithCar.load(context).let { c -> c.entries.filter { it.on }.map { it.pkg } + listOfNotNull(c.front) }.toSet() }.getOrDefault(emptySet())

    /** Pure: in Park, and not yet done since this car start ([lastBoot], [boot]: Android's boot ids). */
    fun shouldFreeMemory(parked: Boolean, lastBoot: String?, boot: String): Boolean = parked && lastBoot != boot

    /** Pure: the shell command: `am kill` for every app the owner installed, except Nova, the voice (eSpeak) and [keep]. */
    fun freeMemoryCommand(nova: String, keep: Set<String> = emptySet()): String {
        val skip = (listOf(nova, "com.reecedunn.espeak") + keep.filter { BackgroundClose.safePackage(it) }).distinct().joinToString("|")
        return "for p in \$(pm list packages -3 | cut -d: -f2); do case \"\$p\" in $skip) ;; *) am kill \"\$p\";; esac; done"
    }

    /** Where the detached compile writes its output on the head unit (shell user's temp folder). */
    private const val COMPILE_LOG = "/data/local/tmp/nova-compile.txt"

    private const val COMPILE_ALL_LOG = "/data/local/tmp/nova-compile-all.log"
    /**
     * Pure: "Speed up all apps": every installed app compiled, one after the other, started the same way (detached, all
     * its streams off the ADB connection). A second tap while it runs shows how far it is, the first one after it
     * finished shows the result, and only then does another start it again.
     */
    fun compileAllCommand(log: String = COMPILE_ALL_LOG): String =
        "L=$log; P=\$(sed -n 's/^RUNNING //p' \$L 2>/dev/null | head -1); " +
            "if [ -n \"\$P\" ] && [ -d /proc/\$P ] && ! grep -q '^FINISHED' \$L; then echo 'Still running:'; cat \$L; " +
            "elif grep -q '^FINISHED' \$L 2>/dev/null && ! grep -q '^SHOWN' \$L; then cat \$L; echo SHOWN >>\$L; " +
            "else nohup sh -c 'echo RUNNING \$\$; for p in \$(pm list packages -3 | cut -d: -f2); do " +
            "echo \"\$p: \$(cmd package compile -m speed \$p | tail -1)\"; done; echo FINISHED' </dev/null >\$L 2>&1 & " +
            "echo 'Started: every app is being compiled in the background (a few minutes). Tap again to see how far it is.'; fi"

    /**
     * Pure: the shell command that compiles [pkg] fully ahead of time, detached, so it needs no open ADB command. All
     * three of its streams are moved off the ADB connection (stdin too): on Android 8 the shell gives the command the
     * connection as stdin, stdout and stderr, and a background command holding any of them keeps the ADB command open
     * until the compile ends, so the start would time out.
     */
    fun compileCommand(pkg: String): String = "nohup cmd package compile -m speed $pkg </dev/null >$COMPILE_LOG 2>&1 &"

    /**
     * Compiles Nova fully ahead of time once per version, and makes it count (docs/speed-plan.md, item 1). Android 8
     * otherwise compiles an app bit by bit over days, so right after an update Nova runs partly interpreted.
     *  - Waits until the car has been parked (or standing still with no gear known) for 3 minutes without a break.
     *  - Starts `cmd package compile -m speed` detached and reads Android's own compile state every 30 s until it
     *    says `speed` (not "Success" from a command left waiting): the one ADB connection ([LocalAdb.exec] is
     *    synchronized) stays free for everything else meanwhile, and no time-out can lose the result. No `-f`: a
     *    fresh install is at a lower filter, so this compiles; a repeat on an already compiled app is a quick no-op.
     *  - Android only uses the new code in a new process, and Nova (the home screen) rarely ends, so it then
     *    restarts once, parked and with the screen left alone for 2 minutes ([CompilePolicy.mayRestart]: Home blinks
     *    back within a few seconds, nothing playing or recording is cut off); a car start that ends the process
     *    first does the same job.
     * The time it took is logged (tag Grants and the drive log) and kept for Settings, Developer tools, Performance.
     */
    fun compileOncePerVersion(context: Context) {
        val app = context.applicationContext
        val p = app.getSharedPreferences("nova", Context.MODE_PRIVATE)
        @Suppress("DEPRECATION") val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionCode }.getOrDefault(0)
        synchronized(this) {
            if (p.getInt("compiledVersion", -1) == version || compiling) return
            compiling = true
        }
        thread(name = "compile", isDaemon = true, priority = Thread.MIN_PRIORITY) {
            try {
                // no local ADB: it can never compile, so don't wait through the drive for nothing (nothing is recorded,
                // so a car that gains ADB later still compiles at a later start)
                if (!runCatching { LocalAdb.answersNow() }.getOrDefault(false)) return@thread
                // the car must stand for CompilePolicy.QUIET_MS without a break (checked every 15 s), not just read P once
                var stillSince = 0L
                while (true) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val still = CompilePolicy.stillNow(parkedNow(), gearKnown(), speedKmh())
                    if (!still) stillSince = 0L else if (stillSince == 0L) stillSince = now
                    if (CompilePolicy.mayStart(p.getInt("compiledVersion", -1), version, parkedNow(), gearKnown(), speedKmh(),
                            if (stillSince == 0L) 0L else now - stillSince)) break
                    Thread.sleep(15_000)
                }
                if (!runCatching { LocalAdb.available() }.getOrDefault(false)) return@thread
                val result = compileNow(app)
                if (!result.done) return@thread
                p.edit().putInt("compiledVersion", version).apply()
                // nothing new to load when Android had already compiled it before this process started
                if (result.ran) restartWhenSafe(app, "compile: restarting once to use the compiled code")
            } finally { compiling = false }
        }
    }

    @Volatile var compiling = false
        private set

    /**
     * The Performance panel's "Compile now": only in Park (the compile loads the car's computer for minutes) and never
     * alongside the automatic one ([compiling]). Blocking; off the main thread.
     */
    fun compileFromPanel(context: Context): CompileResult {
        if (!parkedNow()) return CompileResult(false, false, 0, "only in Park")
        synchronized(this) {
            if (compiling) return CompileResult(false, false, 0, "a compile is already running")
            compiling = true
        }
        try { return compileNow(context) } finally { compiling = false }
    }

    /** What a compile did: [done] Android reports `speed` now; [ran] Nova started the compile (it wasn't already). */
    data class CompileResult(val done: Boolean, val ran: Boolean, val seconds: Long, val note: String)

    /**
     * Compiles now (blocking, minutes at most; off the main thread). Also the Performance panel's "Compile now". Saves
     * the outcome in prefs ("compileNote") for the panel.
     */
    fun compileNow(context: Context): CompileResult {
        val app = context.applicationContext
        val pkg = app.packageName
        val p = app.getSharedPreferences("nova", Context.MODE_PRIVATE)
        // only Nova's few lines of the dump (polled every 30 s; the whole dump lists every app on the car)
        fun state() = runCatching { LocalAdb.exec("dumpsys package dexopt | grep -F -A12 '[$pkg]'", 30_000) }.getOrDefault("")
        val before = PerfMath.compileFilter(state(), pkg)
        if (PerfMath.fullyCompiled(before)) return CompileResult(true, false, 0, "already compiled ($before)").also { save(p, it) }
        val started = android.os.SystemClock.elapsedRealtime()
        runCatching { LocalAdb.exec(compileCommand(pkg), 15_000, retry = false) }
            .onFailure { return CompileResult(false, false, 0, "couldn't start: ${it.message}").also { r -> save(p, r) } }
        var filter: String? = before
        // up to 20 minutes: the plan's guess for the Atom is 0.5 to 3+ minutes; nobody has measured it yet
        for (i in 0 until 40) {
            Thread.sleep(30_000)
            filter = PerfMath.compileFilter(state(), pkg)
            if (PerfMath.fullyCompiled(filter)) break
            val out = runCatching { LocalAdb.exec("cat $COMPILE_LOG 2>/dev/null", 10_000) }.getOrDefault("")
            if (out.contains("Failure") || out.contains("Error")) { filter = null; break }
        }
        val secs = (android.os.SystemClock.elapsedRealtime() - started) / 1000
        val done = PerfMath.fullyCompiled(filter)
        val r = CompileResult(done, done, secs, if (done) "compiled to $filter in $secs s (was ${before ?: "?"})" else "not finished after $secs s (now ${filter ?: "?"})")
        Log.i(TAG, "compile: ${r.note}")
        DriveLog.add("compile: ${r.note}")
        save(p, r)
        return r
    }

    private fun save(p: android.content.SharedPreferences, r: CompileResult) =
        p.edit().putString("compileNote", r.note).putLong("compileAt", System.currentTimeMillis()).apply()

    /**
     * Restarts Nova once, at the first moment [CompilePolicy.mayRestart] allows (checked every 30 s, given up after
     * 12 hours: by then the car has normally been switched off and Nova started fresh anyway).
     */
    private fun restartWhenSafe(app: Context, why: String) {
        val until = android.os.SystemClock.elapsedRealtime() + 12 * 3600_000L
        while (android.os.SystemClock.elapsedRealtime() < until) {
            Thread.sleep(30_000)
            val v = org.oceanlive.nova.Hub.state.value.vehicle
            val ok = CompilePolicy.mayRestart(
                parked = org.oceanlive.nova.car.Driving.parked(v),
                novaInFront = org.oceanlive.nova.update.NovaFront.activityResumed,
                idleMs = android.os.SystemClock.elapsedRealtime() - org.oceanlive.nova.perf.Perf.lastTouchAt,
                dashcamRecording = org.oceanlive.nova.dashcam.DashcamRecorder.recordingNow,
                overlayShowing = DriveOverlay.showing,
                guiding = org.oceanlive.nova.nav.NavSession.ui.value.guidance != null,
                voiceOpen = org.oceanlive.nova.ui.VoiceUi.panel.value.open,
                installing = org.oceanlive.nova.update.InstallCenter.jobs.value.isNotEmpty(),
                audioPlaying = org.oceanlive.nova.bb.InApp.active,
                staying = CampingMode.active || DogMode.active,
                inCall = org.oceanlive.nova.phone.Calls.live,
            )
            if (ok) {
                DriveLog.add(why)
                Log.i(TAG, why)
                restart(app)
                return
            }
        }
    }

    private fun parkedNow() = org.oceanlive.nova.car.Driving.parked(org.oceanlive.nova.Hub.state.value.vehicle)
    private fun gearKnown() = org.oceanlive.nova.Hub.state.value.vehicle?.gear.let { it != null && it != org.oceanlive.nova.link.Gear.UNKNOWN }
    private fun speedKmh(): Double? = org.oceanlive.nova.Hub.state.value.vehicle?.speedKmh

    /** Fisker's voice engines (Amazon Polly, Alexa's) refuse every other app; an app that speaks then crashes at start. */
    private val LOCKED_VOICES = setOf("com.aws.pollyttsengine", "com.tomtom.ivi.fisker.product.fiskerapp")
    /** Free voice engines other apps may use, best first (from the Store). */
    val FREE_VOICES = listOf("com.reecedunn.espeak", "com.github.olga_yakovleva.rhvoice.android")

    /** Engines any app may use: when one of these is the default, the owner's choice stays. */
    private val OPEN_VOICES = FREE_VOICES.toSet() + "com.google.android.tts"

    /**
     * Pure: the voice engine to make the default, or null to leave it. Fisker's cars ship different locked engines by
     * software version (Polly on 2.2/2.6, others on 2.0), so: switch whenever the default isn't an engine other apps can
     * use (and is still installed), and a free one is.
     */
    fun voiceToUse(current: String?, installed: Set<String>): String? =
        if (current != null && current in OPEN_VOICES && (current in installed || current !in FREE_VOICES)) null
        else FREE_VOICES.firstOrNull { it in installed }

    /**
     * Makes a free voice engine the default when Fisker's locked one is (otherwise navigation apps like Organic Maps and
     * ABRP crash at start). Runs at start; cheap when nothing needs changing.
     */
    fun ensureVoice(context: Context) {
        val app = context.applicationContext
        val current = android.provider.Settings.Secure.getString(app.contentResolver, "tts_default_synth")
        val installed = FREE_VOICES.filter { runCatching { app.packageManager.getPackageInfo(it, 0) }.isSuccess }.toSet()
        val pick = voiceToUse(current, installed) ?: return
        thread(name = "voice", isDaemon = true) {
            if (runCatching { LocalAdb.available() }.getOrDefault(false))
                runCatching { LocalAdb.exec("settings put secure tts_default_synth $pick", 15_000) }
        }
    }
}
