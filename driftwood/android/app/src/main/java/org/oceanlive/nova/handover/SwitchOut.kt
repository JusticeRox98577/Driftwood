package org.oceanlive.nova.handover

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.oceanlive.nova.BuildConfig
import org.oceanlive.nova.Hub
import org.oceanlive.nova.icc.CoastPlayInstall
import org.oceanlive.nova.icc.LocalAdb
import org.oceanlive.nova.update.InstallCenter
import org.oceanlive.nova.update.InstallKind
import org.oceanlive.nova.update.InstallPhase
import org.oceanlive.nova.update.Release
import org.oceanlive.nova.update.Updater
import org.oceanlive.nova.update.installJobId
import org.oceanlive.nova.update.isUpdateServer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * Test Nova's side of the move to public Nova (docs/nova-switch.md, "Contract for the Nova side", test Nova): only in
 * the owner's test build (BuildConfig.NOVA_ICC_TEST), only when the update server's app-icc answer says this car isn't
 * the owner's ("switch"), never on Nova OS (Nova in the system image), and only in Park. On Switch: downloads and checks
 * public Nova, gets and installs Nova Switch, prepares it through the car's ADB when that is there, writes the APK and
 * the allow-listed settings into files/switch/ and hands them to Nova Switch, which does the rest.
 */
object SwitchOut {
    private const val TAG = "SwitchOut"
    private const val PREFS = "nova_switch"
    private const val OFFER = "offer"
    private const val OFFER_AT = "offerAt"
    private const val LATER = "laterUntil"
    /** The owner's own car, marked by hand (Developer tools): a switch from the server is ignored here. */
    private const val OWNER_OVERRIDE = "ownerOverride"
    /** Test Nova made Nova Switch the car's home ([HOME_WAS]: Nova was the home before); see [repairHome]. */
    private const val HOME_HANDED = "homeHandedOver"
    private const val HOME_WAS = "homeWasNova"
    /** An offer counts this long after the check that made it (checks run every 6 hours). */
    private const val OFFER_FRESH_MS = 48L * 60 * 60 * 1000
    /** Nova Switch has long copied the settings this long after they were written. */
    private const val HAND_OVER_MS = 60L * 60 * 1000

    /** What the card shows. [offer]: the public Nova offered (null: none). [busy]: the move is running; [line]: what it does now. */
    data class State(val offer: PublicManifest? = null, val laterUntil: Long = 0, val busy: Boolean = false,
                     val line: String? = null, val error: String? = null, val confirm: Boolean = false,
                     val ownerOverride: Boolean = false)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    @Volatile private var loaded = false
    /** Nova Switch has the hand-over and may still be reading the files. */
    @Volatile private var handedOver = false

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads a saved offer (so the card doesn't wait for the next check after a restart). */
    fun load(context: Context) {
        if (loaded || !BuildConfig.NOVA_ICC_TEST) return
        loaded = true
        val p = prefs(context)
        val at = p.getLong(OFFER_AT, 0)
        val now = System.currentTimeMillis()
        val offer = if (at > 0 && now - at in 0..OFFER_FRESH_MS)
            runCatching { PublicManifest.fromJson(org.json.JSONObject(p.getString(OFFER, null) ?: "")) }.getOrNull() else null
        _state.update { it.copy(offer = offer, laterUntil = p.getLong(LATER, 0), ownerOverride = p.getBoolean(OWNER_OVERRIDE, false)) }
        val app = context.applicationContext
        // left by a move that was cut short: the settings (some are private) don't stay lying around
        thread(name = "nova-switch-clean", isDaemon = true) {
            synchronized(this) { if (!_state.value.busy) runCatching { clearSettings(app, olderThanMs = HAND_OVER_MS) } }
        }
        thread(name = "nova-switch-home", isDaemon = true) { runCatching { repairHome(app) } }
    }

    /** Whether this car is marked as the owner's own (Developer tools). Defence in depth: the server decides first. */
    fun ownerOverride(context: Context): Boolean = prefs(context).getBoolean(OWNER_OVERRIDE, false)

    /** Marks (or unmarks) this car as the owner's own: then a switch from the server is ignored and the card never shows. */
    fun setOwnerOverride(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(OWNER_OVERRIDE, on).apply()
        _state.update { it.copy(ownerOverride = on, offer = if (on) null else it.offer, confirm = false) }
        if (on) { prefs(context).edit().remove(OFFER).remove(OFFER_AT).apply(); clearWhenIdle(context) }
        Log.i(TAG, "owner override ${if (on) "on" else "off"}")
    }

    /**
     * Test Nova's start: if it made Nova Switch the car's home and Nova Switch no longer serves as home (removed, or its
     * home entry off: "Not now", a refused hand-over), Nova becomes the home again when it was before
     * (SwitchDecision.restoreHome). Runs on its own thread (the car's ADB).
     */
    private fun repairHome(c: Context) {
        val p = prefs(c)
        val handed = p.getBoolean(HOME_HANDED, false)
        if (!handed) return
        val helper = installedInfo(c, SwitchPins.HELPER) != null
        val alias = helper && aliasEnabled(c)
        val isHome = runCatching { org.oceanlive.nova.icc.Setup.novaIsHome(c) }.getOrDefault(false)
        if (SwitchDecision.restoreHome(handed, p.getBoolean(HOME_WAS, false), isHome, helper, alias)) {
            val err = org.oceanlive.nova.icc.Setup.makeNovaHome(c)
            Log.i(TAG, "home given back to Nova: ${err ?: "done"}")
            if (err != null) return       // tried again at the next start
        }
        if (SwitchDecision.homeSettled(handed, helper, alias)) p.edit().remove(HOME_HANDED).remove(HOME_WAS).apply()
    }

    /** Whether Nova Switch's home entry is on (it is off in its manifest until test Nova or Nova Switch turns it on). */
    private fun aliasEnabled(c: Context): Boolean = runCatching {
        c.packageManager.getComponentEnabledSetting(android.content.ComponentName.unflattenFromString(SwitchPins.HOME_ALIAS)!!) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(true)   // unreadable: treated as in use, so the home is left alone

    /**
     * Each app-icc check's answer ([body]; Updater.check). A "switch" with a good public Nova makes (or keeps) the offer;
     * any other answer withdraws it, so the owner's car (never sent a switch) never has one.
     */
    fun onCheck(context: Context, body: String) {
        if (!BuildConfig.NOVA_ICC_TEST) return
        load(context)
        var m = SwitchOffer.parse(body)?.takeIf { SwitchOffer.problem(it, Build.VERSION.SDK_INT, ::isUpdateServer) == null }
        val p = prefs(context)
        if (m != null && p.getBoolean(OWNER_OVERRIDE, false)) {
            Log.i(TAG, "switch ignored: owner override")
            m = null
        }
        if (m == null) {
            if (_state.value.offer != null || p.contains(OFFER)) {
                p.edit().remove(OFFER).remove(OFFER_AT).apply()
                _state.update { it.copy(offer = null) }
                clearWhenIdle(context)
            }
            return
        }
        p.edit().putString(OFFER, m.toJson().toString()).putLong(OFFER_AT, System.currentTimeMillis()).apply()
        val offered = m
        _state.update { it.copy(offer = offered) }
    }

    /** Whether Nova is part of the system image here (Nova OS): then there is nothing to move. */
    fun systemApp(context: Context): Boolean = isSystemApp(context.applicationInfo.flags)

    /** What the card does now (gear and speed from Nova's own car data). */
    fun card(context: Context, s: State = _state.value, now: Long = System.currentTimeMillis()): SwitchCard {
        val v = realVehicle(Hub.state.value.vehicle)
        return SwitchDecision.card(BuildConfig.NOVA_ICC_TEST, systemApp(context), s.offer != null, v?.gear, v?.speedCentiKmh, s.laterUntil, now,
            s.ownerOverride)
    }

    private fun parked(): Boolean = realVehicle(Hub.state.value.vehicle).let { SwitchDecision.parked(it?.gear, it?.speedCentiKmh) }

    /** [v], or nothing while it is only the Demo car: its Park says nothing about the real one (Demo.gearIsSample). */
    internal fun realVehicle(v: org.oceanlive.nova.link.Vehicle?): org.oceanlive.nova.link.Vehicle? = v.takeUnless { org.oceanlive.nova.Demo.gearIsSample }

    /** "Later": the card comes back the next day. */
    fun later(context: Context) {
        val until = SwitchDecision.laterUntil(System.currentTimeMillis())
        prefs(context).edit().putLong(LATER, until).apply()
        _state.update { it.copy(laterUntil = until, error = null, line = null, confirm = false) }
        clearWhenIdle(context)
    }

    /** "Switch": asks once more ([State.confirm]) before anything is installed or removed. */
    fun askConfirm() {
        _state.update { if (it.busy || it.offer == null) it else it.copy(confirm = true, error = null) }
    }

    /** "Cancel" on the second question: back to the card. */
    fun cancelConfirm() { _state.update { it.copy(confirm = false) } }

    /** "Yes, switch now": runs the move on its own thread. */
    fun start(context: Context) {
        val app = context.applicationContext
        synchronized(this) {
            val s = _state.value
            if (s.busy || s.offer == null || s.ownerOverride) return
            _state.update { it.copy(busy = true, confirm = false, error = null, line = "Getting ready…") }
            handedOver = false
        }
        thread(name = "nova-switch", isDaemon = true) {
            val err = runCatching { run(app) }.getOrElse { it.message ?: it.javaClass.simpleName }
            if (err != null) Log.i(TAG, "move stopped: $err")
            handedOver = err == null
            if (err != null) runCatching { clearSettings(app) }
            _state.update { it.copy(busy = false, error = err, line = if (err == null) "Driftwood Switch takes over now." else null) }
            if (_state.value.offer == null) clearWhenIdle(app)      // the offer went while the move was running
        }
    }

    private fun line(s: String) { _state.update { it.copy(line = s) } }

    /** The move. Null when Nova Switch has the hand-over, else what went wrong (in words for the car's screen). */
    private fun run(c: Context): String? {
        val m = _state.value.offer ?: return SwitchFinish.NO_OFFER
        if (!BuildConfig.NOVA_ICC_TEST || systemApp(c) || ownerOverride(c)) return "This Driftwood can't be moved."
        if (!parked()) return SwitchFinish.PARK_FIRST
        val dir = File(c.filesDir, SwitchPins.DIR).apply { mkdirs() }
        // 1. public Nova, downloaded and checked
        val apk = File(dir, "nova-public.apk")
        if (!(apk.exists() && ApkCheck.sameFile(m.sha256, m.size, sha256(apk), apk.length()))) {
            line("Downloading the public Driftwood…")
            download(m.url, apk, m.size, m.sha256) { b -> line("Downloading the public Driftwood… ${b * 100 / m.size} %") }
        }
        line("Checking the public Driftwood…")
        val pub = archive(c, apk)
        ApkCheck.publicNova(pub?.packageName, pub?.let(::certs), pub?.let(::code) ?: 0)?.let { apk.delete(); return "The public Driftwood download was refused: $it." }
        // 2. Nova Switch: bundled with this build, or from the update server
        val helperDir = File(c.filesDir, "switch-helper").apply { mkdirs() }
        val helperApk = File(helperDir, "novaswitch.apk")
        line("Getting Driftwood Switch…")
        helperFile(c, helperApk)?.let { return it }
        val hp = archive(c, helperApk) ?: return "Driftwood Switch couldn't be read."
        // 3. install it (Android's install screen) unless the same or a newer one is there
        val installed = installedInfo(c, SwitchPins.HELPER)
        if (installed != null && ApkCheck.helper(installed.packageName, certs(installed), code(installed)) != null)
            return "A different Driftwood Switch is installed. Remove it first."
        if (installed == null || code(installed) < code(hp)) {
            if (!parked()) return SwitchFinish.PARK_FIRST
            line("Tap Install on Android's screen")
            installHelper(c, helperApk)?.let { return it }
        }
        val now = installedInfo(c, SwitchPins.HELPER)
        if (now == null || ApkCheck.helper(now.packageName, certs(now), code(now)) != null) return "Driftwood Switch didn't install."
        helperApk.delete()
        // 4. through the car's ADB, when it answers: install permission and speed first; Nova Switch as the home screen
        //    only last, after every check that could still stop the move (SwitchFinish), right before the hand-over
        if (!parked()) return SwitchFinish.PARK_FIRST
        line("Preparing Driftwood Switch…")
        val adb = runCatching { LocalAdb.available() }.getOrDefault(false)
        val settings = File(dir, "settings.json")
        return SwitchFinish.run(object : SwitchFinish.Steps {
            override fun prepare() { if (adb) adbAll(SwitchPins.PREP_COMMANDS) }
            // 5. the settings (allow-list only) next to the APK, then the hand-over
            override fun writeSettings() { settings.writeText(exportSettings(c).toString()) }
            override fun parked() = this@SwitchOut.parked()
            override fun offered() = _state.value.offer != null && !ownerOverride(c)
            override fun makeHelperHome(): Boolean {
                if (!adb) return false
                val wasHome = runCatching { org.oceanlive.nova.icc.Setup.novaIsHome(c) }.getOrDefault(false)
                prefs(c).edit().putBoolean(HOME_HANDED, true).putBoolean(HOME_WAS, wasHome).commit()
                adbAll(SwitchPins.HOME_COMMANDS)
                return true
            }
            override fun handOver() { line("Starting Driftwood Switch…"); this@SwitchOut.handOver(c, apk, settings, m.sha256) }
            override fun restoreNovaHome() {
                // Nova Switch's home entry off again (as Nova Switch itself does when no move is running), then Nova as
                // home if it was; otherwise the car's home is what it was before (Fisker's).
                runCatching { LocalAdb.exec("pm disable ${SwitchPins.HOME_ALIAS}", 15_000) }
                val err = if (prefs(c).getBoolean(HOME_WAS, false)) org.oceanlive.nova.icc.Setup.makeNovaHome(c) else null
                Log.i(TAG, "home given back: ${err ?: "done"}")
                if (err == null) prefs(c).edit().remove(HOME_HANDED).remove(HOME_WAS).apply()   // else: again at the next start
            }
        })
    }

    private fun adbAll(cmds: List<String>) {
        for (cmd in cmds) runCatching { LocalAdb.exec(cmd, 15_000) }
            .onFailure { Log.i(TAG, "adb step failed: ${cmd.substringBefore(' ')}") }
    }

    /** The settings document (SwitchSettings) from this Nova's own prefs. */
    fun exportSettings(c: Context) = SwitchSettings.export { file, key ->
        c.getSharedPreferences(file, Context.MODE_PRIVATE).all[key]
    }

    /** Starts Nova Switch with the hand-over, exactly as docs/nova-switch.md says (item 0 the APK, item 1 the settings). */
    private fun handOver(c: Context, apk: File, settings: File, sha256: String) {
        val apkUri = FileProvider.getUriForFile(c, SwitchPins.FILES_AUTHORITY, apk)
        val jsonUri = FileProvider.getUriForFile(c, SwitchPins.FILES_AUTHORITY, settings)
        val i = Intent(SwitchPins.START).setPackage(SwitchPins.HELPER)
            .putExtra(SwitchPins.EXTRA_SHA256, sha256)
            .putExtra(SwitchPins.EXTRA_SIZE, apk.length())
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        i.clipData = ClipData.newRawUri("apk", apkUri).apply { addItem(ClipData.Item(jsonUri)) }
        c.startActivity(i)
    }

    /**
     * Puts a checked Nova Switch APK (Ocean Live's certificate, ApkCheck.helper) in [to]: the one bundled with this build,
     * else the update server's. Null when it worked.
     */
    private fun helperFile(c: Context, to: File): String? {
        val bundled = runCatching { c.assets.open(SwitchPins.HELPER_ASSET).use { inp -> to.outputStream().use { inp.copyTo(it) } } }.isSuccess
        if (bundled && helperProblem(c, to) == null) return null
        to.delete()
        return runCatching {
            val q = "${Updater.BASE}/api/updates?target=${SwitchPins.HELPER_TARGET}&have=0&channel=stable"
            val rel = Release.parse(get(q), Updater.BASE) ?: return "Driftwood Switch isn't available yet. Try again later."
            if (rel.size <= 0 || rel.size > SwitchPins.MAX_HELPER_BYTES || !isUpdateServer(rel.url)) return "Driftwood Switch isn't available yet. Try again later."
            download(rel.url, to, rel.size, rel.sha256) {}
            helperProblem(c, to)?.let { to.delete(); return "Driftwood Switch was refused: $it." }
            null
        }.getOrElse { "Couldn't get Driftwood Switch: ${it.message}" }
    }

    private fun helperProblem(c: Context, f: File): String? =
        archive(c, f).let { ApkCheck.helper(it?.packageName, it?.let(::certs), it?.let(::code) ?: 0) }

    /** Installs Nova Switch through Android's install screen and waits for the answer. Null when it is installed. */
    private fun installHelper(c: Context, f: File): String? {
        val id = installJobId(SwitchPins.HELPER, c.packageName) ?: return "Driftwood Switch didn't install."
        val job = InstallCenter.start("Driftwood Switch", InstallKind.OTHER, id = id, detail = "Moves this car to the public Driftwood")
        val since = System.currentTimeMillis()
        runCatching { Updater.installWithAndroid(c, f, SwitchPins.HELPER, jobId = id) }.onFailure {
            job.fail("Couldn't start the install: ${it.message}")
            return "Couldn't start the install of Driftwood Switch."
        }
        job.waitingForYou()
        org.oceanlive.nova.icc.AppInstaller.followAndroid(c, SwitchPins.HELPER, job, since)
        val until = System.currentTimeMillis() + 25 * 60_000L
        while (System.currentTimeMillis() < until) {
            Thread.sleep(1_000)
            when (val p = InstallCenter.job(id)?.phase) {
                is InstallPhase.Done -> return null
                is InstallPhase.Failed -> return "Driftwood Switch wasn't installed (${p.message})."
                null -> return if (installedInfo(c, SwitchPins.HELPER) != null) null else "Driftwood Switch wasn't installed."
                else -> Unit
            }
        }
        return "Android's install screen wasn't finished."
    }

    /** Removes the hand-over files (the offer is gone, or the move was put off). */
    fun clearFiles(c: Context) {
        runCatching { File(c.filesDir, SwitchPins.DIR).deleteRecursively() }
        runCatching { File(c.filesDir, "switch-helper").deleteRecursively() }
    }

    /** [clearFiles] off the main thread (a full APK can take a moment), unless a move is running or was just handed over. */
    private fun clearWhenIdle(context: Context) {
        val c = context.applicationContext
        // [start] takes the same lock: a move that begins now finds the files gone, never half gone
        thread(name = "nova-switch-clear", isDaemon = true) {
            synchronized(this) { if (!_state.value.busy && !handedOver) clearFiles(c) }
        }
    }

    /** Removes only the settings written for Nova Switch, at least [olderThanMs] old. */
    private fun clearSettings(c: Context, olderThanMs: Long = 0) {
        val f = File(File(c.filesDir, SwitchPins.DIR), "settings.json")
        if (f.exists() && (olderThanMs == 0L || System.currentTimeMillis() - f.lastModified() !in 0..olderThanMs)) f.delete()
    }

    /* ---- small helpers ---- */

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 60_000
        c.instanceFollowRedirects = false
        if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
        return c.inputStream.use { it.readBytes() }.decodeToString()
    }

    /** Downloads [url] into [f]: exactly [size] bytes with SHA-256 [sha256], or nothing is kept. */
    private fun download(url: String, f: File, size: Long, sha256: String, progress: (Long) -> Unit) {
        if (!isUpdateServer(url)) throw IllegalStateException("not Ocean Live's update server")
        val tmp = File(f.path + ".part")
        val md = MessageDigest.getInstance("SHA-256")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000; c.readTimeout = 60_000
        c.instanceFollowRedirects = false
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            if (c.contentLengthLong >= 0 && c.contentLengthLong != size) throw IllegalStateException("the download has the wrong size")
            var total = 0L
            var shown = -1L
            c.inputStream.use { inp -> tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    total += n
                    if (total > size) throw IllegalStateException("the download is bigger than stated")
                    md.update(buf, 0, n); out.write(buf, 0, n)
                    if (total * 20 / size != shown) { shown = total * 20 / size; progress(total) }
                }
            } }
            val sum = md.digest().joinToString("") { "%02x".format(it) }
            if (!ApkCheck.sameFile(sha256, size, sum, tmp.length())) throw IllegalStateException("the download is damaged")
            f.delete()
            if (!tmp.renameTo(f)) throw IllegalStateException("can't keep the download")
        } catch (e: Exception) { tmp.delete(); throw e } finally { runCatching { c.disconnect() } }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { inp -> val buf = ByteArray(64 * 1024); while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun archive(c: Context, f: File): PackageInfo? =
        if (!f.exists()) null else runCatching { c.packageManager.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNATURES) }.getOrNull()

    @Suppress("DEPRECATION")
    private fun installedInfo(c: Context, pkg: String): PackageInfo? =
        runCatching { c.packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNATURES) }.getOrNull()

    @Suppress("DEPRECATION")
    fun certs(p: PackageInfo): List<String>? = p.signatures?.map { CoastPlayInstall.certSha256(it.toByteArray()) }

    @Suppress("DEPRECATION")
    fun code(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
}
