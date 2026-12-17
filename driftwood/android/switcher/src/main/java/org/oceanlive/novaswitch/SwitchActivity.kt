package org.oceanlive.novaswitch

import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.oceanlive.novaswitch.logic.Action
import org.oceanlive.novaswitch.logic.ApkCheck
import org.oceanlive.novaswitch.logic.ApkExpected
import org.oceanlive.novaswitch.logic.ApkFacts
import org.oceanlive.novaswitch.logic.ApkVerdict
import org.oceanlive.novaswitch.logic.CallerCheck
import org.oceanlive.novaswitch.logic.Flow
import org.oceanlive.novaswitch.logic.Pins
import org.oceanlive.novaswitch.logic.SettingsFilter
import org.oceanlive.novaswitch.logic.Step
import org.oceanlive.novaswitch.logic.hex
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * The one screen. Test Nova starts it (in Park) with the public Nova APK and the settings (see [handOver]); then, one
 * big button at a time: remove the test Nova, install the public one (by itself), open it, finish.
 * Nothing is removed until the public APK is here and checked, and Android's own screens ask before every change.
 * Words on screen are fixed, plain lines; technical details only go to the log.
 */
class SwitchActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var store: Store
    private lateinit var status: TextView
    private lateinit var error: TextView
    private lateinit var button: Button
    private lateinit var second: Button
    @Volatile private var busy = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        store = Store(this)
        CarSpeed.connect(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(64, 64, 64, 64)
            setBackgroundColor(Color.rgb(8, 14, 24))
        }
        val title = TextView(this).apply {
            text = "Moving to the regular Driftwood (formerly Nova)"
            textSize = 36f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            textSize = 22f; setTextColor(Color.rgb(170, 190, 210)); gravity = Gravity.CENTER; setPadding(0, 32, 0, 16)
        }
        error = TextView(this).apply {
            textSize = 20f; setTextColor(Color.rgb(255, 170, 120)); gravity = Gravity.CENTER; setPadding(0, 0, 0, 32)
        }
        button = Button(this).apply { textSize = 26f; setPadding(64, 28, 64, 28) }
        second = Button(this).apply { textSize = 18f; setPadding(48, 16, 48, 16) }
        root.addView(title); root.addView(status); root.addView(error); root.addView(button)
        root.addView(second, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 32 })
        setContentView(root)
        if (b == null) handOver(intent)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        handOver(i)
    }

    override fun onResume() {
        super.onResume()
        if (!busy) render()
    }

    @Deprecated("Activity result API is fine on API 27")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        // Android's uninstall screen closed and test Nova is still there: the person cancelled. What else counts is
        // what is installed now: render() checks that (and installs by itself once test Nova is gone).
        if (req == REQ_REMOVE && Pm.installed(this, Pins.NOVA) != null && store.step == Step.REMOVING_TEST)
            store.step = Flow.onRemoveCancelled(store.step)
    }

    // ---- step 0: Nova hands over the APK and the settings ----

    /**
     * From test Nova: ClipData item 0 = the public Nova APK, item 1 (optional) = the settings JSON, both
     * content://[Pins.NOVA_FILES] URIs with FLAG_GRANT_READ_URI_PERMISSION; extras [EXTRA_SHA256] and [EXTRA_SIZE].
     * This activity is exported, so anyone can send this: nothing is taken (or replaced, or wiped) unless the APK URI
     * passes [CallerCheck.sourceOk] (content scheme, exactly test Nova's FileProvider, served by the installed,
     * non-system Nova signed with a pinned test certificate). Then the APK must pass its own checks (hash, package,
     * Ocean Live's certificate, version) and the settings the same source check and the allow-list.
     */
    private fun handOver(i: Intent?) {
        if (i == null) return
        val clip = i.clipData
        val apkUri = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri ?: i.data ?: return
        val settingsUri = clip?.takeIf { it.itemCount > 1 }?.getItemAt(1)?.uri
        val sha = i.getStringExtra(EXTRA_SHA256) ?: ""
        val size = i.getLongExtra(EXTRA_SIZE, -1)
        if (!Flow.acceptsHandover(store.step)) { Log.w(TAG, "hand-over ignored in step ${store.step}"); return }
        if (!fromTestNova(apkUri)) { Log.w(TAG, "hand-over ignored: the APK doesn't come from the pinned test Nova ($apkUri)"); return }
        work("Checking the new Driftwood…") {
            val facts = Pm.facts(this)
            if (facts.novaSystem) { store.lastError = "Driftwood is part of this car's system. There is nothing to move."; return@work }
            if (facts.novaPresent && facts.novaPublic) { store.lastError = "The regular Driftwood is already installed."; return@work }
            val why = takeApk(apkUri, ApkExpected(sha, size))
            if (why != null) { Log.w(TAG, "APK refused: $why"); store.lastError = HANDOVER_FAILED; return@work }
            store.expectedSha = sha.lowercase(); store.expectedSize = size
            if (store.step == Step.NEW) store.wipeSettings()     // nothing left over from an earlier, unfinished run
            settingsUri?.let { takeSettings(it) }                // replaces the staged settings only with a new, valid set
            store.lastError = null
            store.step = Flow.onHandedOver(store.step)
        }
    }

    /** [CallerCheck.sourceOk] for [uri]: who serves it is asked from Android, not from the intent. */
    private fun fromTestNova(uri: Uri): Boolean {
        val auth = uri.authority
        if (auth == null || !CallerCheck.uriOk(uri.scheme, auth)) return false
        val owner = packageManager.resolveContentProvider(auth, 0)?.packageName
        val pi = owner?.let { Pm.installed(this, it) }
        return CallerCheck.sourceOk(uri.scheme, uri.authority, owner, Pm.certs(pi), Pm.isSystem(pi), Pm.testCerts, Pm.lenient)
    }

    /** Copies the APK in and checks it. Null when it is the public Nova, else why not (and nothing is kept). */
    private fun takeApk(uri: Uri, want: ApkExpected): String? {
        if (want.size <= 0 || want.size > Pins.MAX_APK_BYTES) return "wrong size $want"
        val tmp = File(filesDir, "incoming.apk")
        try {
            val input = contentResolver.openInputStream(uri) ?: return "no stream"
            input.use { copyCapped(it, tmp, want.size + 1) }
        } catch (e: Exception) { tmp.delete(); return "read failed: $e" }
        val why = check(tmp, want)
        if (why != null) { tmp.delete(); return why }
        store.apk.delete()
        if (!tmp.renameTo(store.apk)) { tmp.delete(); return "rename failed" }
        return null
    }

    /** Null when [f] passes [ApkCheck] for [want]. */
    private fun check(f: File, want: ApkExpected): String? {
        if (!f.exists()) return "The file is missing."
        val sha = FileInputStream(f).use { sha256(it) }
        val pi = Pm.archive(this, f.path)
        val facts = ApkFacts(sha, f.length(), pi?.packageName, Pm.certs(pi), pi?.let { Pm.versionCode(it) } ?: -1)
        return (ApkCheck.verify(want, facts) as? ApkVerdict.Refused)?.why
    }

    /** Takes the settings from [uri] when it passes the same source check as the APK; keeps the staged ones otherwise. */
    private fun takeSettings(uri: Uri) {
        if (!fromTestNova(uri)) { Log.w(TAG, "settings not taken: not from the pinned test Nova ($uri)"); return }
        val raw = try {
            contentResolver.openInputStream(uri)?.use { readCapped(it, SettingsFilter.MAX_BYTES) }
        } catch (e: Exception) { Log.w(TAG, "settings not read: $e"); null } ?: return
        val clean = SettingsFilter.filter(raw) ?: run { Log.w(TAG, "settings not a settings document"); return }
        store.putSettings(clean.toString())
    }

    // ---- the screen ----

    private fun render() {
        store.expireSettings()
        val facts = Pm.facts(this)
        val before = store.step
        val step = Flow.reconcile(before, facts)
        if (step != before) store.step = step
        Pm.setHome(this, Flow.homeOn(step, facts))
        GapService.sync(this, Flow.watch(step))
        val moving = CarSpeed.moving(this)
        if (step == Step.TEST_REMOVED && store.autoInstall && facts.canInstall && !moving) {
            store.autoInstall = false
            install(); return
        }
        error.text = store.lastError ?: ""
        error.visibility = if (store.lastError.isNullOrEmpty()) View.GONE else View.VISIBLE
        second.visibility = View.GONE
        button.isEnabled = true
        when (Flow.next(step, facts)) {
            Action.WAIT_FOR_NOVA -> if (facts.novaPresent) {
                status.text = "Nothing to do yet.\nOpen Driftwood and tap \"$CARD\". Driftwood opens this screen again when everything is ready."
                primary("Open Driftwood") { openNova() }
            } else {
                status.text = "There is no Driftwood or Nova on this car, so there is nothing to move.\nYou can remove Driftwood Switch."
                primary("Remove Driftwood Switch") { store.wipeAll(); askAndroidToRemove(Pins.SELF, REQ_REMOVE_SELF) }
            }
            Action.ALLOW_INSTALLS -> {
                status.text = "$INTRO\n\nFirst, Android needs your OK for Driftwood Switch to install Driftwood.\n" +
                    "On the next screen turn on \"Allow from this source\". Then tap Driftwood's Back button to come back here."
                primary("Open the setting") { openUnknownSources(inGap = false) }
                secondary("Not now") { openNova() }
            }
            Action.ALLOW_INSTALLS_IN_GAP -> {
                status.text = "Android doesn't let Driftwood Switch install Driftwood at the moment.\n" +
                    "On the next screen turn on \"Allow from this source\". Driftwood Switch comes back by itself as soon as it is on."
                primary("Open the setting") { openUnknownSources(inGap = true) }
            }
            Action.REMOVE_TEST -> {
                status.text = "$INTRO\n\nStep 1 of 2: remove the test copy of Nova.\n" +
                    "Android asks \"Do you want to uninstall this app?\". Tap OK. Driftwood Switch then carries on by itself."
                if (moving) parkFirst() else primary("Remove the test copy") { removeTest() }
                secondary("Not now") { openNova() }
            }
            Action.INSTALL_PUBLIC -> {
                status.text = "Step 2 of 2: install the regular Driftwood. Stay in Park.\n" +
                    "Android asks \"Do you want to install this application?\". Tap Install."
                val c = confirm
                when {
                    moving -> parkFirst()
                    c != null && sessionOpen() -> primary("Show the install screen again") { startActivity(c.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    else -> primary("Install Driftwood") { install() }
                }
            }
            Action.OPEN_NOVA -> {
                val hasSettings = store.readSettings() != null
                status.text = if (hasSettings) "The regular Driftwood is installed.\nTap Open Driftwood. It picks up your settings when it starts."
                    else "The regular Driftwood is installed.\nTap Open Driftwood."
                primary("Open Driftwood") { openNova() }
                secondary("Finish") { finish(withSettings = hasSettings) }
            }
            Action.FINISH -> {
                status.text = (if (step == Step.HANDED_OVER && store.settingsDelivered) "All done. The regular Driftwood is installed and has your settings."
                    else "All done. The regular Driftwood is installed.") +
                    "\nTap Finish to remove Driftwood Switch. Android asks once more: tap OK."
                primary("Finish") { finish(withSettings = false) }
                secondary("Open Driftwood") { openNova() }
            }
            Action.BLOCKED_SYSTEM -> {
                status.text = "Driftwood is built into this car's system, so it can't be moved from here. Nothing was changed."
                primary("Close") { finishAndRemoveTask() }
            }
            Action.BLOCKED_OTHER -> {
                status.text = "This car has a different Driftwood (not the test copy, and not the regular Driftwood from Ocean Live). " +
                    "Driftwood Switch doesn't change it. Nothing was changed."
                primary("Close") { finishAndRemoveTask() }
            }
        }
    }

    private fun parkFirst() {
        error.text = "Put the car in Park to continue."
        error.visibility = View.VISIBLE
        primary("Try again") { render() }
    }

    private fun primary(label: String, on: () -> Unit) { button.text = label; button.setOnClickListener { on() } }
    private fun secondary(label: String, on: () -> Unit) { second.text = label; second.visibility = View.VISIBLE; second.setOnClickListener { on() } }

    private fun work(say: String, job: () -> Unit) {
        if (busy) return
        busy = true
        status.text = say
        button.isEnabled = false
        second.visibility = View.GONE
        Thread({
            try { job() } catch (e: Exception) { Log.w(TAG, "failed", e); store.lastError = "Something went wrong. Tap the button to try again." }
            finally { main.post { busy = false; render() } }
        }, "nova-switch").start()
    }

    // ---- the steps ----

    /**
     * The "install unknown apps" page for this app. Before the gap Nova's floating Back button leads back here; in the
     * gap [GapService] brings this screen back as soon as the switch is on.
     */
    private fun openUnknownSources(inGap: Boolean) {
        val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
        if (i.resolveActivity(packageManager) != null) { startActivity(i); return }
        store.lastError = "In Android Settings go to: Apps, Special app access, Install unknown apps, Driftwood Switch, and turn on Allow. " +
            if (inGap) "Driftwood Switch comes back by itself." else "Then tap Driftwood's Back button to come back here."
        val s = Intent(Settings.ACTION_SETTINGS)
        if (s.resolveActivity(packageManager) != null) startActivity(s)
        else startActivity(Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings")))
    }

    private fun removeTest() {
        val pi = Pm.installed(this, Pins.NOVA)
        // only the pinned test Nova: never Ocean Live's, never one that is part of the system image, never another one
        if (pi == null || Pm.isSystem(pi) || ApkCheck.isPublic(Pm.certs(pi)) || !Pm.isTestNova(this, pi)) { render(); return }
        if (CarSpeed.moving(this)) { render(); return }
        // the kept APK must still be the checked public Nova before the only working Nova goes
        work("Checking the new Driftwood once more…") {
            val why = check(store.apk, ApkExpected(store.expectedSha, store.expectedSize))
            if (why != null) { Log.w(TAG, "kept APK refused: $why"); store.lastError = KEPT_APK_BAD_BEFORE; return@work }
            store.lastError = null
            store.autoInstall = true
            store.step = Flow.onRemoveRequested(store.step)
            main.post { askAndroidToRemove(Pins.NOVA, REQ_REMOVE) }
        }
    }

    private fun askAndroidToRemove(pkg: String, req: Int) {
        val uri = Uri.parse("package:$pkg")
        val un = Intent(Intent.ACTION_UNINSTALL_PACKAGE, uri).putExtra(Intent.EXTRA_RETURN_RESULT, true)
        val del = Intent(Intent.ACTION_DELETE, uri)
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
        try {
            when {
                un.resolveActivity(packageManager) != null -> startActivityForResult(un, req)
                del.resolveActivity(packageManager) != null -> startActivityForResult(del, req)
                else -> {
                    store.lastError = if (pkg == Pins.NOVA) "On the next screen tap Uninstall, then OK. Driftwood Switch comes back by itself."
                        else "On the next screen tap Uninstall, then OK."
                    startActivity(details)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "uninstall screen", e)
            if (pkg == Pins.NOVA && store.step == Step.REMOVING_TEST) store.step = Flow.onRemoveCancelled(store.step)
            store.lastError = "Android's uninstall screen didn't open. Tap the button to try again."
            render()
        }
    }

    private fun install() {
        if (!Pm.canInstall(this) || CarSpeed.moving(this)) { render(); return }
        work("Opening Android's install screen…") {
            val why = check(store.apk, ApkExpected(store.expectedSha, store.expectedSize))
            if (why != null) { Log.w(TAG, "kept APK refused: $why"); store.lastError = KEPT_APK_BAD_IN_GAP; return@work }
            store.lastError = null
            commit(store.apk)
            store.step = Flow.onInstallStarted(store.step)
        }
    }

    private fun sessionOpen(): Boolean {
        val id = store.session
        return id != -1 && packageManager.packageInstaller.getSessionInfo(id) != null
    }

    /** One PackageInstaller session for org.oceanlive.nova only; Android's install screen asks the person. */
    private fun commit(f: File) {
        val pi = packageManager.packageInstaller
        val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        p.setAppPackageName(Pins.NOVA)
        p.setSize(f.length())
        val old = store.session
        store.session = -1
        if (old != -1) runCatching { pi.abandonSession(old) }
        confirm = null
        val id = pi.createSession(p)
        try {
            pi.openSession(id).use { s ->
                FileInputStream(f).use { input ->
                    s.openWrite("nova.apk", 0, f.length()).use { out ->
                        input.copyTo(out, 64 * 1024)
                        s.fsync(out)
                    }
                }
                val cb = PendingIntent.getBroadcast(this, id, Intent(this, InstallResult::class.java), PendingIntent.FLAG_UPDATE_CURRENT)
                store.session = id
                s.commit(cb.intentSender)
            }
        } catch (e: Exception) {
            store.session = -1
            runCatching { pi.abandonSession(id) }
            throw e
        }
        // the APK stays until Finish: if the install is cancelled or the public Nova is removed, it is tried again
    }

    private fun openNova() { Pm.openNova(this) }

    /** Wipes everything kept here and asks Android to remove Nova Switch itself (one OK). */
    private fun finish(withSettings: Boolean) {
        if (withSettings && error.tag != "warned") {
            error.tag = "warned"
            error.text = "Driftwood hasn't picked up your settings yet. Tap Finish again to drop them, or open Driftwood first."
            error.visibility = View.VISIBLE
            return
        }
        store.wipeAll()
        store.step = Flow.onFinish(store.step)
        Pm.setHome(this, false)
        GapService.sync(this, false)
        askAndroidToRemove(Pins.SELF, REQ_REMOVE_SELF)
    }

    companion object {
        const val ACTION_START = "org.oceanlive.novaswitch.START"
        const val EXTRA_SHA256 = "org.oceanlive.novaswitch.SHA256"
        const val EXTRA_SIZE = "org.oceanlive.novaswitch.SIZE"
        private const val REQ_REMOVE = 1
        private const val REQ_REMOVE_SELF = 2
        /** The name of test Nova's card that starts the move (the same in test Nova and docs/nova-switch.md). */
        const val CARD = "Move to the regular Driftwood (formerly Nova)"
        private const val INTRO = "This car has a test copy of Nova (now called Driftwood) that no longer gets updates. This moves it to the regular " +
            "Driftwood from Ocean Live, and your basic settings come with it. The car stays usable. Stay in Park: it takes about 2 minutes."
        private const val HANDOVER_FAILED = "Driftwood Switch couldn't take the new Driftwood from your Driftwood. Nothing was changed.\n" +
            "Open Driftwood and tap \"$CARD\" to try again."
        private const val KEPT_APK_BAD_BEFORE = "The saved copy of the new Driftwood didn't pass its check. Nothing was changed.\n" +
            "Open Driftwood and tap \"$CARD\" to try again."
        private const val KEPT_APK_BAD_IN_GAP = "The saved copy of the new Driftwood didn't pass its check, so it wasn't installed.\n" +
            "Please contact Ocean Live at oceanlive.org."
        private const val TAG = "NovaSwitch"
        /** Android's install confirm screen for the open session, shown again if the person left it. */
        @Volatile var confirm: Intent? = null

        /** Brings this screen up (from a receiver or the gap watch). */
        fun show(c: android.content.Context) {
            runCatching { c.startActivity(Intent(c, SwitchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
        }

        fun sha256(input: InputStream): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n <= 0) break; md.update(buf, 0, n) }
            return md.digest().hex()
        }

        /** Copies at most [max] bytes (more fails the size check later). */
        fun copyCapped(input: InputStream, to: File, max: Long) {
            to.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf); if (n <= 0) break
                    total += n
                    if (total > max) throw IOException("file bigger than promised")
                    out.write(buf, 0, n)
                }
            }
        }

        /** The whole stream as UTF-8, or null when it is longer than [max] bytes. */
        fun readCapped(input: InputStream, max: Int): String? {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf); if (n <= 0) break
                if (out.size() + n > max) return null
                out.write(buf, 0, n)
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }
    }
}
