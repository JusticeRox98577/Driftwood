package org.oceanlive.nova.icc

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException

/**
 * Injects the bridge DEX into the OTA installer process via JDWP, giving it system-level
 * car permissions. Replaces the separate injector app — Driftwood does the injection itself.
 */
object BridgeInject {
    private const val TAG = "DWINJECT"
    private const val OTA_PKG = "com.fisker.fiskerotainstaller"
    private const val OTA_SVC = "$OTA_PKG/.LocalSWUpdateService"
    private const val OTA_ACT = "$OTA_PKG/.MainActivity"
    private const val DEX_REMOTE = "/sdcard/Download/driftwood-bridge.dex"
    private const val BRIDGE_CLASS = "com.oceanlive.Bridge"
    private const val OLD_INJECTOR = "org.oceanlive.injector"

    private val busyState = MutableStateFlow(false)
    /** While it runs, Fisker's updater may come to the front for a moment: nothing opens a window then. */
    val busy: StateFlow<Boolean> get() = busyState

    /** Pure: what puts Driftwood ([pkg]) back in front of the updater. Not the Home key: without a default home app Android asks for one. */
    internal fun backCommand(pkg: String) = "am start --activity-no-animation -n $pkg/org.oceanlive.nova.ui.MainActivity"

    @Synchronized
    fun run(ctx: Context): String {
        busyState.value = true
        try { return inject(ctx) } finally { busyState.value = false }
    }

    private fun inject(ctx: Context): String {
        val adb = MiniAdb()
        // the bridge only starts while Driftwood is in front, so that is where to go back to
        var opened = false
        try {
            adb.connect()
            Log.i(TAG, "adbd connected")

            adb.shell("rm -f /sdcard/Download/fisker-ota.zip")

            val dex = loadDex(ctx) ?: return "error: bridge.dex not available"
            adb.push(dex, DEX_REMOTE)
            Log.i(TAG, "pushed dex (${dex.size} bytes)")

            adb.shell("am force-stop $OTA_PKG")
            Thread.sleep(500)

            var pid = pidOf(adb)
            if (pid == null) {
                adb.shell("am startservice -n $OTA_SVC")
                pid = waitPid(adb)
            }
            if (pid == null) {
                opened = true
                adb.shell("am start --activity-no-animation -n $OTA_ACT")
                pid = waitPid(adb)
                adb.shell(backCommand(ctx.packageName))
            }
            if (pid == null) return "failed: OTA process did not start"
            Log.i(TAG, "OTA pid $pid")

            var result = ""
            var injected = false
            var lastErr: Exception? = null
            for (attempt in 1..12) {
                try {
                    val (jin, jout) = adb.openStream("jdwp:$pid")
                    try {
                        result = Jdwp(jin, jout).inject(DEX_REMOTE, BRIDGE_CLASS)
                        injected = true
                    } finally {
                        try { jout.close() } catch (_: Exception) {}
                    }
                    break
                } catch (e: Exception) {
                    lastErr = e
                    Log.i(TAG, "jdwp attempt $attempt: ${e.message}")
                    Thread.sleep(800)
                }
            }
            if (!injected) throw (lastErr ?: IOException("jdwp inject failed after retries"))
            Log.i(TAG, result)

            if (opened) adb.shell(backCommand(ctx.packageName))

            val probe = adb.shell("echo \"LIST V\" | toybox nc -w 2 127.0.0.1 8899")
            Log.i(TAG, "probe: ${probe.trim()}")
            return if (probe.contains("OK listed")) "bridge up" else "injected, probe: ${probe.trim()}"
        } catch (e: Exception) {
            Log.e(TAG, "inject failed", e)
            return "error: ${e.message}"
        } finally {
            adb.close()
        }
    }

    fun loadDex(ctx: Context): ByteArray? {
        runCatching {
            ctx.assets.open("bridge/bridge.dex").use { return it.readBytes() }
        }
        val file = File(ctx.filesDir, "bridge/bridge.dex")
        if (file.exists()) return file.readBytes()
        return null
    }

    fun hasDex(ctx: Context): Boolean {
        if (runCatching { ctx.assets.open("bridge/bridge.dex").use { true } }.getOrDefault(false)) return true
        return File(ctx.filesDir, "bridge/bridge.dex").exists()
    }

    fun saveDex(ctx: Context, bytes: ByteArray) {
        val dir = File(ctx.filesDir, "bridge")
        dir.mkdirs()
        File(dir, "bridge.dex").writeBytes(bytes)
    }

    fun removeOldInjector(ctx: Context) {
        val installed = runCatching { ctx.packageManager.getPackageInfo(OLD_INJECTOR, 0); true }.getOrDefault(false)
        if (!installed) return
        runCatching {
            val adb = MiniAdb()
            adb.connect(5000)
            adb.shell("pm uninstall $OLD_INJECTOR")
            adb.close()
        }
        Log.i(TAG, "removed old injector app")
    }

    private fun pidOf(adb: MiniAdb): String? {
        val out = adb.shell("pidof $OTA_PKG").trim()
        if (out.isEmpty()) return null
        return out.split(Regex("\\s+")).first()
    }

    private fun waitPid(adb: MiniAdb, tries: Int = 12): String? {
        for (i in 0 until tries) {
            val p = pidOf(adb)
            if (p != null) return p
            Thread.sleep(500)
        }
        return null
    }
}
