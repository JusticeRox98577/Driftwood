package org.oceanlive.nova.icc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import org.oceanlive.nova.OwnerPreview

/**
 * The driver display's brightness and its day or night look, through the car's own setting service for that display. With Fisker's
 * launcher hidden nobody sends them any more. ONLY these two ever go out, with the values of [Setting]: the numbers beside them in
 * the same service switch warning lights, show test pictures or reset the display. So there is no way to name another number here,
 * and [send] is the only place that talks to that service (DriverDisplaySettingsTest).
 *
 * Not seen to work in a car yet, and a display that is too dark hides the speed: the owner's own car only, never in Demo, and never
 * while Fisker's launcher is there, which sends its own.
 *
 * Driftwood neither starts nor stops that service (it carries the display's whole connection): it waits until the car runs it.
 */
object DriverDisplaySettings {
    enum class Setting(internal val number: Int, internal val values: IntRange, val label: String) {
        /** The display's step, 1 to 10; only those of [ScreenLight.DRIVER_STEPS], which can be read in daylight. */
        BRIGHTNESS(33099, ScreenLight.DRIVER_STEPS, "brightness"),
        /** 0 day, 1 night. */
        LOOK(33102, 0..1, "day or night"),
    }

    /** Pure: null when [s] may be set to [value] now, otherwise why not. */
    fun check(s: Setting, value: Int, owner: Boolean, demo: Boolean, launcherGone: Boolean): String? = when {
        demo -> "not in Demo"
        !owner -> "not tried in a car yet"
        !launcherGone -> "Fisker's launcher sets it itself"
        value !in s.values -> "${s.label} $value isn't one of its values"
        else -> null
    }

    private const val PACKAGE = "com.harman.ethernetapp"
    private const val SERVICE = "com.harman.ethernetapp.ETHClusterSettingService"
    private const val TOKEN = "com.harman.ethernetapp.IClusterSetting"
    /** The service's one call that takes a setting's number and its value. */
    private const val SET = 1

    /** The owner's own car (replaceable in tests). */
    @Volatile internal var owner: () -> Boolean = { OwnerPreview.untriedCommands }
    @Volatile internal var demo: () -> Boolean = { VhalBridge.demo() }
    @Volatile internal var launcherGone: () -> Boolean = { CameraCross.launcherGone(ClimateOverlay.launcher.value) }
    /** The way out: the service's number for the call, and the two whole numbers; false: nobody there. Replaced in tests. */
    @Volatile internal var out: (call: Int, number: Int, value: Int) -> Boolean = ::transact

    /** Whether this build and car set the driver display at all. */
    fun here(): Boolean = owner() && !demo() && launcherGone()

    private val sent = java.util.EnumMap<Setting, Int>(Setting::class.java)
    /** What the display was last given, or null. */
    @Synchronized fun last(s: Setting): Int? = sent[s]

    /** Sets [s] to [value], once per change; null when it went out or stands already, else why not. Off the main thread. */
    @Synchronized fun send(s: Setting, value: Int): String? {
        check(s, value, owner(), demo(), launcherGone())?.let { return it }
        if (sent[s] == value) return null
        if (!runCatching { out(SET, s.number, value) }.getOrDefault(false)) return "the driver display doesn't answer"
        sent[s] = value
        return null
    }

    @Synchronized private fun forget() = sent.clear()

    // ---- the service ----

    @Volatile private var binder: IBinder? = null
    private var asked = false
    private val connection = object : ServiceConnection {
        // a display that starts again has forgotten both
        override fun onServiceConnected(n: ComponentName, b: IBinder) { forget(); binder = b }
        override fun onServiceDisconnected(n: ComponentName) { binder = null }
    }

    /** Listens for the car's service, once (no flag: it is never started for this, and never ends with it). */
    fun connect(context: Context) {
        if (asked) return
        asked = runCatching {
            context.applicationContext.bindService(Intent(SERVICE).setClassName(PACKAGE, SERVICE), connection, 0)
        }.getOrDefault(false)
    }

    private fun transact(call: Int, number: Int, value: Int): Boolean {
        val b = binder ?: return false
        val data = Parcel.obtain(); val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(TOKEN); data.writeInt(number); data.writeInt(value)
            b.transact(call, data, reply, 0).also { reply.readException() }
        } finally { data.recycle(); reply.recycle() }
    }

    internal fun resetForTest() {
        owner = { OwnerPreview.untriedCommands }; demo = { VhalBridge.demo() }; launcherGone = { CameraCross.launcherGone(ClimateOverlay.launcher.value) }
        out = ::transact; forget()
    }
}
