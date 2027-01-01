package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.ui.QuickControls
import org.oceanlive.nova.ui.Themes

/**
 * "Automatic brightness" at run time ([ScreenLight] decides): one reading of the car's light sensor every [ScreenLight.LOOK_MS]
 * while the screens are on. The center screen is set as the slider does it (Android's own brightness, which was all that the car's
 * launcher set for it and the climate strip); the driver display through [DriverDisplaySettings], which has rules of its own.
 *
 * On at first, and only where it is needed and can work: Fisker's launcher is gone (it does this itself), and the car has told a
 * light at least once. The driver display follows the slider also with this switched off.
 */
object ScreenLightRunner {
    private const val K_ON = "screenAuto"
    private const val K_SHIFT = "screenAutoShift"
    /** This car's sensor was seen to read more than 0: before that nothing is set, from then on its 0 can be the dark ([ScreenLight.Follow.look]). */
    private const val K_SEEN = "screenAutoSeen"
    /** So long nothing is set after the slider moved: a finger may still be on it. */
    private const val HAND_MS = 4_000L
    /** Nothing to do, or no light read yet on this car. */
    private const val FAR_MS = 10_000L

    /** What the pages show. [here]: Fisker's launcher is gone; [seen]: this car tells the light; [lux]: as read last; [level]: percent. */
    data class Shown(val on: Boolean = true, val here: Boolean = false, val seen: Boolean = false, val lux: Int? = null, val level: Int? = null,
                     /** Android lets Driftwood set the brightness. */
                     val allowed: Boolean = true) {
        /** It sets the screens now. */
        val works: Boolean get() = on && here && seen && allowed
    }
    private val state = MutableStateFlow(Shown())
    val shown: StateFlow<Shown> get() = state

    /** For the pictures of the pages. */
    internal fun setForPreview(s: Shown) { state.value = s }

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)
    private fun log(m: String) { runCatching { DriveLog.add("Brightness: $m") } }

    private val lock = Any()
    private var follow = ScreenLight.Follow()
    @Volatile private var handAt = Long.MIN_VALUE / 2
    private var thread: Thread? = null
    private val wake = Object()
    /** Each start and stop moves this on: a thread from before that missed its interrupt then ends. */
    private val runs = java.util.concurrent.atomic.AtomicInteger()

    @Synchronized fun start(context: Context) {
        if (thread?.isAlive == true) return
        val c = context.applicationContext
        val p = prefs(c)
        savedShift = p.getInt(K_SHIFT, 0)
        DriverDisplaySettings.load(c)
        synchronized(lock) { follow = ScreenLight.Follow(savedShift) }
        state.value = Shown(on = p.getBoolean(K_ON, true), seen = p.getBoolean(K_SEEN, false))
        checkedAt = Long.MIN_VALUE / 2
        val mine = runs.incrementAndGet()
        thread = Thread({
            while (runs.get() == mine && !Thread.currentThread().isInterrupted) {
                val wait = runCatching { step(c) }.getOrDefault(FAR_MS)
                try { synchronized(wake) { wake.wait(wait) } } catch (_: InterruptedException) { return@Thread }
            }
        }, "screen-light").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    @Synchronized fun stop() { runs.incrementAndGet(); thread?.interrupt(); thread = null }

    /** The switch. On again it starts from the light as it is now, with the driver's own shift. */
    fun setOn(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean(K_ON, on).apply()
        state.value = state.value.copy(on = on)
        synchronized(lock) { follow.forget() }
        handAt = Long.MIN_VALUE / 2
        log(if (on) "automatic on" else "automatic off")
        if (!on) QuickControls.giveBackAuto(c)              // Android's own, if it was on before this set the screen
        synchronized(wake) { wake.notifyAll() }
    }

    /** The driver display's own switch: it takes the center screen's level at once. */
    fun setDriverFollows(c: Context, on: Boolean) {
        DriverDisplaySettings.setFollows(c, on)
        log(if (on) "driver display follows" else "driver display left alone")
        synchronized(wake) { wake.notifyAll() }
    }

    /** The slider set the center screen to [level] percent: the curve moves there, and the driver display follows. Off the main thread. */
    fun byHand(level: Int) {
        handAt = SystemClock.elapsedRealtime()
        if (state.value.works) moved(level)
        driver(level)
    }

    private fun moved(level: Int) {
        synchronized(lock) { follow.byHand(level) }
        state.value = state.value.copy(level = level)
    }

    /** On a thread of its own, only the newest level: the car's service may take its time, and the sliders and this runner don't wait for it. */
    private val driverWriter by lazy {
        org.oceanlive.nova.ui.LatestWriter<Int>(java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "driver-display").apply { isDaemon = true } }, {}) {
            DriverDisplaySettings.send(DriverDisplaySettings.Setting.BRIGHTNESS, ScreenLight.driver(it))
        }
    }
    private fun driver(level: Int) { if (DriverDisplaySettings.here()) driverWriter.set(level) }

    @Volatile private var savedShift = 0
    /** The screens were dark at the last look. */
    private var dark = false
    private var lookAt = Long.MIN_VALUE / 2

    /** Independent of READ_LOGS. Recheck on start, after returning from Settings and while denied. */
    @Volatile private var checkedAt = Long.MIN_VALUE / 2
    fun refreshAccess() {
        synchronized(wake) { checkedAt = Long.MIN_VALUE / 2; wake.notifyAll() }
    }

    /** One look (the runner's thread); how long until the next. */
    private fun step(c: Context): Long {
        val here = CameraCross.launcherGone(ClimateOverlay.launcher.value) && !VhalBridge.demo()
        if (here != state.value.here) state.value = state.value.copy(here = here)
        if (!here) return FAR_MS
        if (!CarButtonsRunner.carOn(c)) { dark = true; return ScreenLight.LOOK_MS }
        if (dark) { dark = false; synchronized(lock) { follow.rest() } }
        if (DriverDisplaySettings.here()) {
            DriverDisplaySettings.connect(c)
            val now = SystemClock.elapsedRealtime()
            // Driftwood's own day and night, as its pages have it
            if (DriverDisplaySettings.here(DriverDisplaySettings.Setting.LOOK) && now - lookAt >= 60_000) { Themes.nightNow(c)?.let { if (DriverDisplaySettings.send(DriverDisplaySettings.Setting.LOOK, if (it) 1 else 0) == null) lookAt = now } }
        }
        val checkTime = SystemClock.elapsedRealtime()
        if (checkTime - checkedAt >= FAR_MS) {
            checkedAt = checkTime
            val allowed = QuickControls.canSetBrightness(c)
            if (allowed != state.value.allowed) {
                synchronized(lock) { follow.forget() }
                state.value = state.value.copy(allowed = allowed, level = null)
            }
        }
        // without the light the driver display has the center screen's level as it stands
        fun asItStands() { QuickControls.brightness(c)?.let { driver(Math.round(it * 100)) } }
        if (!state.value.on) { asItStands(); return ScreenLight.LOOK_MS * 2 }
        if (!state.value.allowed) { asItStands(); return FAR_MS }
        if (!VhalBridge.available()) { asItStands(); return FAR_MS }                   // a car without a bridge isn't asked for one all the time
        val lux = ScreenLight.lux((VhalBridge.read(ScreenLight.SENSOR) as? VhalBridge.Result.Ok)?.value)
        if (!state.value.seen) {
            if (lux == null || lux == 0) { asItStands(); return FAR_MS }
            prefs(c).edit().putBoolean(K_SEEN, true).apply()
            state.value = state.value.copy(seen = true)
            log("this car tells the light ($lux lux)")
        }
        val now = SystemClock.elapsedRealtime()
        // set from elsewhere meanwhile (Android's own page, another app): as if by the slider
        val at = QuickControls.brightness(c)?.let { Math.round(it * 100) }
        val ours = synchronized(lock) { follow.set }
        if (ours != null && at != null && Math.abs(at - ours) > 2 && now - handAt >= HAND_MS) moved(at)
        // the driver's own is kept once the finger is off the slider
        if (now - handAt >= HAND_MS) synchronized(lock) { follow.shift }.let { if (it != savedShift) { savedShift = it; prefs(c).edit().putInt(K_SHIFT, it).apply() } }
        val next = if (now - handAt < HAND_MS) null else synchronized(lock) { follow.look(lux, now, at, day = !org.oceanlive.nova.nav.map.MapTheme.darkOutside(c)) }
        if (next != null && !QuickControls.setBrightness(c, next / 100f)) {      // not allowed yet
            synchronized(lock) { follow.forget() }; state.value = state.value.copy(lux = lux, level = null, allowed = false); return FAR_MS
        }
        val level = next ?: synchronized(lock) { follow.set } ?: at
        state.value = state.value.copy(seen = true, lux = lux, level = level, allowed = true)
        // not while the slider moves, which sends its own: this level may be from before it; a light that isn't known changes nothing there either
        if (SystemClock.elapsedRealtime() - handAt >= HAND_MS) { if (level != null && synchronized(lock) { follow.known }) driver(level) else asItStands() }
        return ScreenLight.LOOK_MS
    }
}
