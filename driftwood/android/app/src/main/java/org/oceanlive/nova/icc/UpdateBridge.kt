package org.oceanlive.nova.icc

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.media.AudioManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Nova updates carried to the car by CoastPilot (phone) and CoastPlay (car), for cars without internet. CoastPilot
 * downloads and checks the APK (GET hardware.oceanlive.org/api/updates/manifest?target=…&channel=…), CoastPlay hands
 * it over, and Nova checks it again and installs it itself.
 * The owner's private channel (app-icc), once the server locks it: CoastPilot has no owner key (and must never be given
 * it), so it finds no release there, and the owner's car updates only over its own internet (Updater). Only for the
 * cars on the server's PHONE_DOWNLOAD_DEVICE_IDS is the car's device_id (below) enough to fetch its update.
 *
 * A ContentProvider (authority [AUTHORITY]) rather than broadcasts: in call() Android names the calling app
 * (Binder.getCallingUid), so only CoastPlay signed with its maintainer's certificate gets in (the car-data
 * provider's check). Anything else: SecurityException.
 *
 *   contentResolver.call(Uri.parse("content://org.oceanlive.nova.update"), "info", null, null)
 *     -> package, version_code, version_name, target, channel, signer, sdk, can_install_now, reason, max_bytes
 *        and only in the owner's build (app-icc) device_id: this car's hash, which the phone sends to the update server as
 *        X-Nova-Device. It works like a password for this car's updates: only for that server, never log it.
 *   contentResolver.call(…, "install", null, bundleOf("request_id" to …, "uri" to "content://…", "sha256" to …, "size" to …))
 *     -> status: started | not_now | failed, reason
 *   then broadcast [ACTION_RESULT] to the calling package (explicit; declare a receiver): request_id, status done | failed, reason
 *   contentResolver.call(…, "grant_usb", null, bundleOf("device" to usbDevice.deviceName))
 *     -> status: ok | failed, reason. USB access to an attached phone (Apple, or Android in accessory mode) for the
 *        calling app, through the car's ADB (the ICC can't show Android's dialog). Blocks up to ~15 s.
 *   contentResolver.call(…, "show_fisker", null, null)
 *     -> status: ok | failed, reason. Fisker's screen, as the swap button's long press opens it (the driver's choice, so
 *        the drive lock leaves it alone); in Reverse, once out of it (never over the camera). ok: the caller also gets HIDE (CoastPlaySwap.kt), even for a drive window it put
 *        up by itself. failed: nothing was done, the caller opens Fisker's app its own way.
 *   contentResolver.call(…, "show_nova", null, null)
 *     -> status: ok | failed, reason. The owner chose Nova inside CoastPlay: back to Nova, as the swap button does it (in
 *        Reverse, once out of it). In place of the broadcast CoastPlaySwap.SHOW_NOVA, which still works for the CoastPlay
 *        versions already out. failed: nothing was done (the floating buttons' service isn't running, or CoastPlay isn't
 *        the chosen app).
 *
 * The APK must come from a content provider of the calling app, readable by Nova: CoastPlay calls
 * grantUriPermission("org.oceanlive.nova", uri, FLAG_GRANT_READ_URI_PERMISSION) first. Nova copies it (at most
 * [MAX_BYTES], within [COPY_DEADLINE_MS]), checks size, SHA-256, package name, that it is newer and that it is
 * signed like the installed Nova; then opens Android's Install screen for it (the owner taps Install; never through
 * the car's ADB). Only in a real Park (the driving lock would hide the screen), not during a call, not while the car's
 * state is unknown, one at a time (a request stays pending until done, failed or 20 minutes old). "done" comes from
 * the new Nova once Android has replaced the old one (UpdatedReceiver); a declined screen sends "failed" (InstallResult).
 */
class UpdateBridge : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: throw SecurityException("no context")
        val caller = callerPackage(ctx.packageManager, Binder.getCallingUid())
            ?: throw SecurityException("Driftwood's updates are for CoastPlay only")
        val uid = Binder.getCallingUid()
        val token = Binder.clearCallingIdentity()
        try {
            return when (method) {
                "info" -> info(ctx)
                "install" -> install(ctx, caller, extras ?: Bundle())
                "show_fisker" -> showFisker { BackButtonService.showFisker(askedBy = caller) }
                "show_nova" -> showNova { BackButtonService.novaFromCoastPlay() }
                "grant_usb" -> grantUsb(ctx, uid, extras?.getString("device"))
                else -> throw IllegalArgumentException("unknown method: $method")
            }
        } finally { Binder.restoreCallingIdentity(token) }
    }

    private fun info(context: Context): Bundle {
        val (vc, vn) = ownVersion(context)
        val why = notNow(context)
        return Bundle().apply {
            putString("package", context.packageName)
            putLong("version_code", vc); putString("version_name", vn)
            putString("target", target(context)); putString("channel", org.oceanlive.nova.Prefs(context).channel)
            putString("signer", ownCert(context)); putInt("sdk", Build.VERSION.SDK_INT)
            putBoolean("can_install_now", why == null); putString("reason", why ?: "")
            putLong("max_bytes", MAX_BYTES)
            deviceIdFor(target(context), org.oceanlive.nova.update.ownDeviceHash(context))?.let { putString("device_id", it) }
        }
    }

    private fun install(context: Context, caller: String, x: Bundle): Bundle {
        fun answer(status: String, reason: String = "") = Bundle().apply { putString("status", status); putString("reason", reason) }
            .also { Log.i(TAG, "install ${x.getString(EXTRA_REQUEST_ID)}: $status $reason") }
        val id = x.getString(EXTRA_REQUEST_ID) ?: ""
        val uri = x.getString("uri")?.let(Uri::parse) ?: return answer("failed", "no uri")
        val sha = x.getString("sha256")?.lowercase() ?: return answer("failed", "no sha256")
        val size = x.getLong("size", -1)
        sizeRefusal(size)?.let { return answer("failed", it) }
        val owner = uri.authority?.let { context.packageManager.resolveContentProvider(it, 0)?.packageName }
        uriRefusal(uri.scheme, owner, caller)?.let { return answer("failed", it) }
        notNow(context)?.let { return answer("not_now", it) }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(lock) {
            if (pendingFresh(prefs.getString("caller", null), prefs.getLong("at", 0), System.currentTimeMillis()))
                return answer("not_now", "another Driftwood update is installing")
            prefs.edit().putString("caller", caller).putString("id", id).putLong("version", Long.MAX_VALUE)
                .putLong("at", System.currentTimeMillis()).commit()
        }
        work.execute { run(context.applicationContext, caller, id, uri, sha, size) }
        return answer("started")
    }

    /**
     * USB access for CoastPlay to a phone (Apple or Android Auto accessory) without Android's dialog, which the ICC
     * can't show. Blocking for up to ~15 s (the car's adbd may be restarting after the plug-in): call it off the main
     * thread. -> status ok | failed, reason.
     */
    private fun grantUsb(context: Context, uid: Int, device: String?): Bundle {
        val um = context.getSystemService(android.hardware.usb.UsbManager::class.java)
        val d = um?.deviceList?.values?.firstOrNull { it.deviceName == device }
        val why = when {
            device == null -> "no device"
            d == null -> "$device isn't attached"
            !UsbGrant.looksLikePhone(d) -> "only phones"
            else -> UsbGrant.grant(context, device, uid, waitMs = 15_000).takeIf { it != "ok" }
        }
        Log.i(TAG, "grant_usb $device to $uid: ${why ?: "ok"}")
        return Bundle().apply { putString("status", if (why == null) "ok" else "failed"); putString("reason", why ?: "") }
    }

    /** The copy, the checks and the install, off the caller's thread. Failures go to the caller as a broadcast. */
    private fun run(context: Context, caller: String, id: String, uri: Uri, sha: String, size: Long) {
        val f = File(File(context.cacheDir, "relay").apply { mkdirs() }, "nova.apk")
        fun fail(why: String) { send(context, caller, id, "failed", why); clearPending(context) }
        try {
            val got = try { copy(context, uri, f) } catch (e: Exception) {
                Log.w(TAG, "copy: ${e.message}"); return fail(copyFailure(e))
            }
            checkFile(got.first, got.second, size, sha)?.let { return fail(it) }
            @Suppress("DEPRECATION")
            val apk = context.packageManager.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNATURES)
            val (installed, _) = ownVersion(context)
            checkApk(apk?.packageName, apk?.let { versionOf(it) } ?: 0,
                apk?.signatures?.map { CoastPlayInstall.certSha256(it.toByteArray()) }.orEmpty(),
                context.packageName, installed, ownCert(context))?.let { return fail(it) }
            notNow(context)?.let { return fail("not now: $it") }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("version", versionOf(apk!!)).commit()
            // the owner taps Install; InstallResult reports a failure for this request (bridge id), the new Nova "done"
            org.oceanlive.nova.update.Updater.installWithAndroid(context, f, context.packageName, bridgeId = id)
        } catch (e: Exception) {
            fail(e.message ?: e.javaClass.simpleName)
        } finally {
            // Android's installer has its own copy by now (the install session): this one is only 70 MB of cache
            f.delete()
        }
    }

    /** Copies [uri] to [f]: size and SHA-256. Throws on any failure (too large, too slow, no read access, IO). */
    private fun copy(context: Context, uri: Uri, f: File): Pair<Long, String> =
        copyStream(context.contentResolver.openInputStream(uri) ?: error("no data"), f)

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = throw UnsupportedOperationException()

    companion object {
        const val TAG = "UpdateBridge"
        const val AUTHORITY = "org.oceanlive.nova.update"
        const val ACTION_RESULT = "org.oceanlive.nova.action.UPDATE_RESULT"
        const val EXTRA_REQUEST_ID = "request_id"
        const val PREFS = "update_bridge"
        /** The largest APK the bridge takes (Nova's ICC APKs are ~70 MB). */
        const val MAX_BYTES = 200_000_000L
        val TOO_LARGE = "larger than ${MAX_BYTES / 1_000_000} MB"
        const val COPY_DEADLINE_MS = 120_000L
        const val PENDING_MS = 20 * 60 * 1000L
        private val lock = Any()
        private val work = Executors.newSingleThreadExecutor()

        /** The calling app if it is CoastPlay signed with its maintainer's certificate, else null. */
        fun callerPackage(pm: PackageManager, uid: Int): String? =
            pm.getPackagesForUid(uid)?.firstOrNull { it in CoastPlaySwap.PACKAGES }?.takeIf { CarDataProvider.allowedUid(pm, uid) }

        /** "show_fisker": [open] asks the floating buttons' service (false: it isn't running, or Fisker's launcher is hidden or gone). */
        internal fun showFisker(open: () -> Boolean): Bundle = showBundle("show_fisker", showFiskerAnswer(open()))

        /** "show_nova": [open] asks the floating buttons' service (false: it isn't running, or CoastPlay isn't the chosen app). */
        internal fun showNova(open: () -> Boolean): Bundle = showBundle("show_nova", showNovaAnswer(open()))

        private fun showBundle(method: String, answer: Pair<String, String>): Bundle = answer.let { (status, reason) ->
            Log.i(TAG, "$method: $status $reason")
            Bundle().apply { putString("status", status); putString("reason", reason) }
        }

        /** Pure: the answer to "show_fisker" (status, reason). */
        fun showFiskerAnswer(opened: Boolean): Pair<String, String> =
            if (opened) "ok" to "" else "failed" to "Driftwood can't open Fisker's screen now"

        /** Pure: the answer to "show_nova" (status, reason). */
        fun showNovaAnswer(opened: Boolean): Pair<String, String> =
            if (opened) "ok" to "" else "failed" to "CoastPlay isn't the chosen app in Driftwood now"

        /** Pure: "device_id" in "info": this car's [hash], only for the owner's channel (a public build has none to give). */
        fun deviceIdFor(target: String, hash: String): String? =
            hash.takeIf { target == org.oceanlive.nova.update.OWNER_TARGET && Regex("[0-9a-f]{64}").matches(it) }

        /** Pure: why the APK's URI is refused: only content:// served by the calling app itself. */
        fun uriRefusal(scheme: String?, providerOwner: String?, caller: String): String? = when {
            scheme != "content" -> "the uri must be content://"
            providerOwner != caller -> "the uri must be served by $caller"
            else -> null
        }

        /**
         * Copies [i] to [f] (both closed): size and SHA-256. Throws when it is too large or takes longer than
         * [deadlineMs]: a caller that sends nothing more never lets a read return, so a timer closes the stream then.
         */
        internal fun copyStream(i: java.io.InputStream, f: File, deadlineMs: Long = COPY_DEADLINE_MS): Pair<Long, String> {
            val md = MessageDigest.getInstance("SHA-256")
            var n = 0L
            val late = java.util.concurrent.atomic.AtomicBoolean(false)
            val timer = java.util.Timer("bridge-copy", true)
            timer.schedule(object : java.util.TimerTask() {
                override fun run() { late.set(true); runCatching { i.close() } }
            }, deadlineMs)
            try {
                i.use { inp ->
                    f.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val r = inp.read(buf); if (r < 0) break
                            n += r
                            if (n > MAX_BYTES) error(TOO_LARGE)
                            if (late.get()) error("too slow")
                            md.update(buf, 0, r); o.write(buf, 0, r)
                        }
                    }
                }
            } catch (e: Exception) {
                if (late.get()) error("too slow")
                throw e
            } finally { timer.cancel() }
            if (late.get()) error("too slow")
            return n to md.digest().joinToString("") { "%02x".format(it) }
        }

        /** Pure: whether a request is still pending (another one must wait). */
        fun pendingFresh(caller: String?, at: Long, now: Long): Boolean = caller != null && now - at in 0 until PENDING_MS

        /** Pure: why an announced size is refused up front (above [MAX_BYTES]), or null. -1 = not given. */
        fun sizeRefusal(size: Long): String? = if (size > MAX_BYTES) TOO_LARGE else null

        /** Pure: the reason for a failed copy: its own message, or the read-access hint when Nova may not read the uri. */
        fun copyFailure(e: Throwable): String = when (e) {
            is SecurityException -> "can't read the file (grant Driftwood read access)"
            else -> e.message ?: e.javaClass.simpleName
        }

        /** Pure: why a copied file is refused (size when given, SHA-256), or null. */
        fun checkFile(size: Long, sha: String, expectedSize: Long, expectedSha: String): String? = when {
            expectedSize >= 0 && size != expectedSize -> "size $size, expected $expectedSize"
            !sha.equals(expectedSha, ignoreCase = true) -> "sha256 doesn't match"
            else -> null
        }

        /** Pure: why an APK is refused (not Nova, not newer, signed with another key), or null. */
        fun checkApk(pkg: String?, version: Long, certs: List<String>, ownPkg: String, installed: Long, ownCert: String): String? = when {
            pkg == null -> "not an Android app"
            pkg != ownPkg -> "the file is $pkg, not Driftwood"
            version <= installed -> "not newer than the installed Driftwood ($version <= $installed)"
            certs != listOf(ownCert) -> "signed with another key than this Driftwood"
            else -> null
        }

        /**
         * Pure: why not now (driving, a call), or null. Refused only when the car is known to be driving: a known gear
         * other than P ([gear] D, R, N) or [speedCentiKmh] above 0 (the car's driving lock covers Android's Install
         * screen then). An unknown gear (null or UNKNOWN: this ICC may never read P) with the speed 0 or unknown is fine.
         */
        fun notNowOf(gear: org.oceanlive.nova.link.Gear?, speedCentiKmh: Int?, inCall: Boolean): String? = when {
            inCall -> "during a call"
            org.oceanlive.nova.car.Driving.knownDriving(gear, speedCentiKmh) -> "driving: Driftwood installs updates in Park (tap Install on Android's screen)"
            else -> null
        }

        /** Pure: whether [gear] is a real reading (no car data, or data without the gear, isn't). */
        fun gearKnown(gear: org.oceanlive.nova.link.Gear?): Boolean = gear != null && gear != org.oceanlive.nova.link.Gear.UNKNOWN

        fun notNow(context: Context): String? {
            val mode = context.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL
            val v = org.oceanlive.nova.Hub.state.value.vehicle
            return notNowOf(v?.gear, v?.speedCentiKmh,
                mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION)
        }

        fun target(context: Context): String = context.getString(org.oceanlive.nova.R.string.update_app_target)

        @Suppress("DEPRECATION")
        fun versionOf(p: android.content.pm.PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

        fun ownVersion(context: Context): Pair<Long, String> {
            val p = context.packageManager.getPackageInfo(context.packageName, 0)
            return versionOf(p) to (p.versionName ?: "")
        }

        @Suppress("DEPRECATION")
        fun ownCert(context: Context): String = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            .signatures?.firstOrNull()?.let { CoastPlayInstall.certSha256(it.toByteArray()) } ?: ""

        private fun send(context: Context, caller: String, id: String, status: String, reason: String) {
            Log.i(TAG, "result $id: $status $reason")
            context.sendBroadcast(Intent(ACTION_RESULT).setPackage(caller)
                .putExtra(EXTRA_REQUEST_ID, id).putExtra("status", status).putExtra("reason", reason))
        }

        fun clearPending(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()

        /** The new Nova after an update (UpdatedReceiver): "done" (or "failed" if still older) to the caller. */
        fun afterUpdate(context: Context) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val caller = p.getString("caller", null) ?: return
            val (installed, name) = ownVersion(context)
            val wanted = p.getLong("version", Long.MAX_VALUE)
            if (wanted != Long.MAX_VALUE && pendingFresh(caller, p.getLong("at", 0), System.currentTimeMillis()) && caller in CoastPlaySwap.PACKAGES) {
                val ok = installed >= wanted
                send(context, caller, p.getString("id", "") ?: "", if (ok) "done" else "failed",
                    if (ok) "Driftwood $name ($installed) installed" else "Driftwood is still $installed")
            }
            clearPending(context)
        }

        /** Android's Install screen for this request ([bridgeId]) ended without installing (InstallResult). */
        fun installFailed(context: Context, bridgeId: String, why: String) {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val caller = p.getString("caller", null) ?: return
            if (p.getString("id", null) != bridgeId) return
            if (caller in CoastPlaySwap.PACKAGES) send(context, caller, bridgeId, "failed", why)
            clearPending(context)
        }
    }
}
