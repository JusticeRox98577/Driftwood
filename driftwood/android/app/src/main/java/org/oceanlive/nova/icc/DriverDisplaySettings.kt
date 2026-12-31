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
 * The brightness was seen to follow in a car, all ten steps (2026-12-30), and has a switch of its own ([follows]), on at first. The look
 * wasn't seen yet: the owner's own car only. Neither in Demo, and never while Fisker's launcher is there, which sends its own. Call,
 * number and steps are those of Fisker's launcher in ICC49.
 *
 * Driftwood neither starts nor stops that service (it carries the display's whole connection): it waits until the car runs it.
 */
object DriverDisplaySettings {
    enum class Setting(internal val number: Int, internal val values: IntRange, val label: String) {
        /** The display's step, of 10; as the center screen has it, and never below the first of these ([ScreenLight.driver]). */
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

    private const val K_FOLLOWS = "driverDisplayFollows"
    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    /** The switch: the driver display follows the center screen's brightness. */
    private val following = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** The same for a page, which may be open before it is read. */
    val followsFlow: kotlinx.coroutines.flow.StateFlow<Boolean> get() = following
    var follows: Boolean
        get() = following.value
        internal set(v) { following.value = v }
    fun load(c: Context) { follows = prefs(c).getBoolean(K_FOLLOWS, true) }
    /** Off again, the display keeps the step it has. */
    fun setFollows(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(K_FOLLOWS, on).apply()
        follows = on
        forget()                                                  // on again: sent anew, whatever it was given before
    }

    private fun may(s: Setting): Boolean = owner() || s == Setting.BRIGHTNESS && follows

    /** Whether this build and car set [s] of the driver display at all. */
    fun here(s: Setting = Setting.BRIGHTNESS): Boolean = may(s) && !demo() && launcherGone()

    /** What the switch's page says about it now. */
    fun status(): String = when {
        !launcherGone() -> "Fisker's launcher is still there and sets the driver display itself"
        !follows -> "Off"
        binder == null -> "The car's display service doesn't answer yet"
        else -> last(Setting.BRIGHTNESS)?.let { "Driver display: step $it of 10" } ?: "Move the brightness slider"
    }

    /**
     * The page and the switch look at this on the main thread, while [send] may wait for the car's service on another: so there is
     * no lock around it but [send]'s own.
     */
    private val sent = java.util.concurrent.ConcurrentHashMap<Setting, Int>()
    /** Moves on with each [forget]: what a send from before it says is no longer noted. */
    private val round = java.util.concurrent.atomic.AtomicInteger()
    private val sending = Any()
    /** What the display was last given, or null. Never waits. */
    fun last(s: Setting): Int? = sent[s]

    /** Sets [s] to [value], once per change; null when it went out or stands already, else why not. Off the main thread. */
    fun send(s: Setting, value: Int): String? = synchronized(sending) {
        check(s, value, may(s), demo(), launcherGone())?.let { return it }
        if (sent[s] == value) return null
        val mine = round.get()
        if (!runCatching { out(SET, s.number, value) }.getOrDefault(false)) return "the driver display doesn't answer"
        sent[s] = value
        if (mine != round.get()) sent.remove(s, value)            // forgotten meanwhile: sent anew the next time
        return null
    }

    private fun forget() { round.incrementAndGet(); sent.clear() }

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
        out = ::transact; follows = false; forget()
    }
}
