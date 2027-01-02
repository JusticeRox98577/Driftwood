package org.oceanlive.nova.ui

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/** The quick settings sheet's switches (Settings, Quick settings), applied live. Prefs "nova". */
object QuickSettingsPrefs {
    const val SWIPE = "qsSwipe"
    const val OVER_APPS = "qsOverApps"
    const val NOTES = "qsNotes"

    private fun p(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    private var swipeFlow: MutableStateFlow<Boolean>? = null
    private var overFlow: MutableStateFlow<Boolean>? = null

    /** "Swipe down for quick settings" (default on). */
    fun swipe(c: Context): StateFlow<Boolean> = swipeFlow ?: MutableStateFlow(p(c).getBoolean(SWIPE, true)).also { swipeFlow = it }
    /** "Over other apps" (default on; the ICC only, through the buttons service). */
    fun overApps(c: Context): StateFlow<Boolean> = overFlow ?: MutableStateFlow(p(c).getBoolean(OVER_APPS, true)).also { overFlow = it }
    fun notes(c: Context): Boolean = p(c).getBoolean(NOTES, true)

    fun setSwipe(c: Context, on: Boolean) { p(c).edit().putBoolean(SWIPE, on).apply(); (swipe(c) as MutableStateFlow).value = on }
    fun setOverApps(c: Context, on: Boolean) { p(c).edit().putBoolean(OVER_APPS, on).apply(); (overApps(c) as MutableStateFlow).value = on }
    fun setNotes(c: Context, on: Boolean) { p(c).edit().putBoolean(NOTES, on).apply(); QuickNotes.setEnabled(on) }

    /** For the screenshot tests. */
    internal fun setForPreview(swipe: Boolean) { (swipeFlow ?: MutableStateFlow(swipe).also { swipeFlow = it }).value = swipe }
}

/**
 * What the sheet's tiles and sliders switch, through the public Android APIs this app already may use. Each part says
 * when it isn't there (null), so its tile is left out or its slider shown disabled. Nothing here asks for a permission.
 */
object QuickControls {
    // Wi-Fi (icc/Wifi.kt: Android 8.1 still lets an app switch it; the car's ADB is the fallback, so off the main thread)
    fun wifiOn(c: Context): Boolean? = if (org.oceanlive.nova.icc.Wifi.available(c)) org.oceanlive.nova.icc.Wifi.isOn(c) else null
    fun wifiNetwork(c: Context): String? = org.oceanlive.nova.icc.Wifi.current(c)
    fun throughCar(c: Context): Boolean = org.oceanlive.nova.icc.WayOnline.throughCar(c)
    /** The car's hotspot; null where there is none to switch (only the Ocean's own screen) or it can't be read. */
    fun hotspot(c: Context): Boolean? = if (org.oceanlive.nova.Platform.isIcc(c)) org.oceanlive.nova.icc.Wifi.hotspot(c) else null
    /** Blocking. */
    fun setWifi(c: Context, on: Boolean) = org.oceanlive.nova.icc.Wifi.setOn(c, on)

    // Bluetooth: the adapter's own switch (BLUETOOTH_ADMIN, in the manifest up to Android 11, as icc/BtNetwork.kt uses)
    @Suppress("DEPRECATION")
    private fun adapter(): BluetoothAdapter? = runCatching { BluetoothAdapter.getDefaultAdapter() }.getOrNull()
    fun bluetoothOn(): Boolean? = adapter()?.let { a -> runCatching { a.isEnabled }.getOrNull() }
    /** The phone playing in the car, if any (media/BtDevices.kt). */
    fun bluetoothDevice(): String? = org.oceanlive.nova.media.BtDevices.paired.value.firstOrNull { it.audio }?.name
    @Suppress("DEPRECATION", "MissingPermission")
    fun setBluetooth(on: Boolean): Boolean = runCatching { adapter()?.let { if (on) it.enable() else it.disable() } == true }.getOrDefault(false)

    // Media volume: the amplifier's when the car's bridge answers (icc/AmpVolume.kt: Android's own media volume changes
    // nothing heard in the Ocean), else Android's.
    private fun audio(c: Context) = c.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    @Volatile private var lastAmp: Float? = null
    /** The call's level as last read: one reading that fails doesn't take the slider away. */
    @Volatile private var lastCall: Float? = null
    /** 0..1, or null without an audio service. Off the main thread. */
    fun volume(c: Context): Float? {
        if (org.oceanlive.nova.icc.AmpVolume.inCall(c)) return org.oceanlive.nova.icc.AmpVolume.phoneLevel()
            ?.let { QsTiles.level(it, org.oceanlive.nova.icc.AmpVolume.MAX) }?.also { lastCall = it } ?: lastCall
        lastCall = null
        if (org.oceanlive.nova.icc.VhalBridge.availableCached() == true) {
            // the level stays while the speakers are off: at its end, so that a drag doesn't turn them on at the old level
            if (org.oceanlive.nova.icc.CarButtonsRunner.speakersOff(c)) return 0f
            val r = org.oceanlive.nova.icc.VhalBridge.read(org.oceanlive.nova.icc.AmpVolume.STATUS) as? org.oceanlive.nova.icc.VhalBridge.Result.Ok
            org.oceanlive.nova.icc.AmpVolume.reading(r?.value)?.let { lastAmp = QsTiles.level(it, org.oceanlive.nova.icc.AmpVolume.MAX) }
            return lastAmp
        }
        return audio(c)?.let { a ->
            runCatching { QsTiles.level(a.getStreamVolume(AudioManager.STREAM_MUSIC), a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) }.getOrNull()
        }
    }
    /** How many steps [volume] has: the amplifier's, or Android's without the bridge. */
    fun volumeMax(c: Context): Int = if (org.oceanlive.nova.icc.VhalBridge.availableCached() == true) org.oceanlive.nova.icc.AmpVolume.MAX
        else runCatching { audio(c)?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull()?.takeIf { it > 0 } ?: org.oceanlive.nova.icc.AmpVolume.MAX
    /** What the slider was let go at, and whose volume it said it was then ([ofCall]). */
    private class Slid(val to: Float, val ofCall: Boolean)
    /** Off the main thread. A call that began or ended since: the level was meant for the other volume, and goes nowhere. */
    private fun setVolume(c: Context, slid: Slid) {
        val f = slid.to
        if (org.oceanlive.nova.icc.VhalBridge.available()) {
            org.oceanlive.nova.icc.CarButtonsRunner.slideTo(c, QsTiles.toLevel(f, org.oceanlive.nova.icc.AmpVolume.MAX), slid.ofCall)
            return
        }
        if (slid.ofCall) return
        val a = audio(c) ?: return
        runCatching { a.setStreamVolume(AudioManager.STREAM_MUSIC, QsTiles.toLevel(f, a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0) }
    }

    // The sliders' values are written off the main thread, in order and rate limited (LatestWriter): a drag gives 60 a second.
    private val sliders by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "qs-sliders").apply { isDaemon = true } } }
    private var volumeWriter: LatestWriter<Slid>? = null
    private var brightnessWriter: LatestWriter<Float>? = null
    fun slideVolume(c: Context, f: Float, ofCall: Boolean = false) {
        val app = c.applicationContext
        (volumeWriter ?: LatestWriter<Slid>(sliders, { Thread.sleep(60) }) { setVolume(app, it) }.also { volumeWriter = it }).set(Slid(f, ofCall))
    }
    /** [failed] (any thread): the level couldn't be set. */
    fun slideBrightness(c: Context, f: Float, failed: () -> Unit) {
        val app = c.applicationContext
        brightnessFailed = failed
        (brightnessWriter ?: LatestWriter<Float>(sliders, { Thread.sleep(60) }) {
            if (setBrightness(app, it)) org.oceanlive.nova.icc.ScreenLightRunner.byHand((it * 100).roundToInt()) else brightnessFailed()
        }.also { brightnessWriter = it }).set(f)
    }
    @Volatile private var brightnessFailed: () -> Unit = {}

    // Screen brightness: Android's own setting. Writing it needs WRITE_SETTINGS (Settings.System.canWrite) or, as on the
    // ICC, the WRITE_SECURE_SETTINGS permission Driftwood gives itself over the car's ADB (icc/Grants.kt). Without
    // either the slider is disabled. Automatic brightness offers the Android permission page in Park.
    fun canSetBrightness(c: Context): Boolean = runCatching {
        Settings.System.canWrite(c) ||
            c.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
    /** 0..1. */
    fun brightness(c: Context): Float? = runCatching {
        QsTiles.level(Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS), 255)
    }.getOrNull()
    /**
     * Sets the level. Android ignores the level while its automatic brightness is on, so that is switched to manual
     * first, and remembered ([WAS_AUTO]) so the slider's "Auto" can give it back ([restoreAutoBrightness]): one touch
     * of the slider must not fix the screen's brightness for good (bright by day, dazzling at night).
     */
    fun setBrightness(c: Context, f: Float): Boolean = runCatching {
        val r = c.contentResolver
        if (brightnessAuto(c) == true) {
            p(c).edit().putBoolean(WAS_AUTO, true).apply()
            Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        }
        Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, QsTiles.toLevel(f, 255).coerceAtLeast(10))
    }.getOrDefault(false)

    /** Prefs "nova": the screen was on automatic brightness before the sheet's slider first moved. */
    const val WAS_AUTO = "qsBrightnessWasAuto"
    private fun p(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** Whether Android's automatic brightness is on now (null: can't be read). */
    fun brightnessAuto(c: Context): Boolean? = runCatching {
        Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    }.getOrNull()

    /** Whether the slider offers "Auto": the sheet turned automatic brightness off, and it is still off. */
    fun canRestoreAutoBrightness(c: Context): Boolean = p(c).getBoolean(WAS_AUTO, false) && brightnessAuto(c) == false

    /** Automatic brightness back on, as it was before the slider moved. */
    fun restoreAutoBrightness(c: Context): Boolean = runCatching {
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)
    }.getOrDefault(false).also { if (it) p(c).edit().remove(WAS_AUTO).apply() }

    /** Android's automatic brightness back on, only where it was on before Driftwood first set the brightness. */
    fun giveBackAuto(c: Context) { if (runCatching { p(c).getBoolean(WAS_AUTO, false) }.getOrDefault(false)) restoreAutoBrightness(c) }

    // Do not disturb: only with notification-policy access, which Android gives the notification listener the owner
    // already allowed (Driftwood never asks for it); otherwise the tile is left out.
    private fun nm(c: Context) = c.getSystemService(NotificationManager::class.java)
    fun dndOn(c: Context): Boolean? = runCatching {
        val n = nm(c) ?: return null
        if (!n.isNotificationPolicyAccessGranted) null else n.currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
    }.getOrNull()
    fun setDnd(c: Context, on: Boolean) {
        runCatching { nm(c)?.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL) }
    }

    // Day, night or by the sun (Settings, Map): the look and the Navigate map follow it together
    fun look(): QsLook = lookOf(org.oceanlive.nova.nav.map.MapTheme.mode.value)
    fun lookOf(m: org.oceanlive.nova.nav.map.MapTheme.Mode): QsLook = when (m) {
        org.oceanlive.nova.nav.map.MapTheme.Mode.AUTO -> QsLook.AUTO
        org.oceanlive.nova.nav.map.MapTheme.Mode.DAY -> QsLook.DAY
        org.oceanlive.nova.nav.map.MapTheme.Mode.NIGHT -> QsLook.NIGHT
    }
    fun setLook(c: Context, l: QsLook) = org.oceanlive.nova.nav.map.MapTheme.set(c, when (l) {
        QsLook.AUTO -> org.oceanlive.nova.nav.map.MapTheme.Mode.AUTO
        QsLook.DAY -> org.oceanlive.nova.nav.map.MapTheme.Mode.DAY
        QsLook.NIGHT -> org.oceanlive.nova.nav.map.MapTheme.Mode.NIGHT
    })

    // Directions on the car's driver display (Settings, Driver display; the ICC only)
    fun driverDisplay(c: Context): Boolean? =
        if (org.oceanlive.nova.Platform.isIcc(c)) runCatching { org.oceanlive.nova.Prefs(c).iccClusterNav }.getOrNull() else null
    fun setDriverDisplay(c: Context, on: Boolean) = org.oceanlive.nova.icc.IccClusterNav.setEnabled(c, on)
}
