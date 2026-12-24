package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Settings, Car buttons, "Ambient lighting" at run time (ICC only); the decisions are AmbientLight's (pure, tested).
 * Started from NovaService: one look every AmbientLight.TICK_MS on its own thread (a cached bridge probe at most); when
 * AmbientLight.decide says so, one VhalBridge.writeAmbient (brightness, then open = 1) and, after
 * AmbientLight.CONFIRM_DELAY_MS, a read of the overhead console (FCTCRTSTS, CRTBRI) to confirm it. Never the main
 * thread, never Demo, nothing while the bridge is down, nothing when switched off (never an open 0), nothing while
 * camping mode keeps the lights off (CampingMode.holdsAmbient).
 */
object AmbientLightRunner {
    private const val TAG = "AmbientLight"
    private const val PREFS = "nova"
    private const val K_ON = AmbientLight.ON_KEY
    private const val K_BRIGHTNESS = AmbientLight.BRIGHTNESS_KEY

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(c: Context): AmbientLight.Settings = AmbientLight.sanitize(AmbientLight.Settings(
        on = prefs(c).getBoolean(K_ON, AmbientLight.DEFAULT_ON),
        brightness = prefs(c).getInt(K_BRIGHTNESS, AmbientLight.DEFAULT_BRIGHTNESS),
    ))

    /** The owner chose one of the two (here or with CoastPlay's slider): sent next to Fisker's launcher too. */
    fun saved(c: Context): Boolean = prefs(c).contains(K_ON) || prefs(c).contains(K_BRIGHTNESS)

    /** Saves [s] and sends the new brightness at once (when on, the bridge up, not Demo). */
    fun save(c: Context, s: AmbientLight.Settings) {
        val x = AmbientLight.sanitize(s)
        prefs(c).edit().putBoolean(K_ON, x.on).putInt(K_BRIGHTNESS, x.brightness).apply()
        settings = x
        poke()
    }

    private val _reading = MutableStateFlow<AmbientLight.Reading?>(null)
    /** What the overhead console last reported (null: not read yet). Shown in Settings. */
    val reading: StateFlow<AmbientLight.Reading?> = _reading

    private val lock = Any()
    private var exec: ScheduledExecutorService? = null
    @Volatile private var app: Context? = null
    @Volatile private var settings: AmbientLight.Settings? = null
    private var state = AmbientLight.State()

    private fun log(m: String) {
        runCatching { Log.i(TAG, m) }
        runCatching { DriveLog.add("Ambient lighting: $m") }
    }

    private fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    /** NovaService started (ICC): starts the looks (once per process). */
    fun start(context: Context) {
        val c = context.applicationContext
        synchronized(lock) {
            if (exec != null) return
            settings = load(c)
            app = c
            state = AmbientLight.State()
            exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ambient-light").apply { isDaemon = true } }
                .also { it.scheduleWithFixedDelay({ runCatching { tick() } }, 2_500, AmbientLight.TICK_MS, TimeUnit.MILLISECONDS) }
        }
    }

    fun stop() { synchronized(lock) { exec?.shutdownNow(); exec = null } }

    /** A setting changed: look now (on the runner's thread). */
    private fun poke() { synchronized(lock) { exec?.execute { runCatching { tick() } } } }

    /** Settings is showing: read the console once (on the runner's thread; read only, nothing sent). */
    fun refresh() {
        synchronized(lock) {
            exec?.execute { runCatching { if (!demo() && VhalBridge.available()) _reading.value = readConsole() } }
        }
    }

    /** The console's two readings (the runner's thread only). */
    private fun readConsole(): AmbientLight.Reading {
        fun int(name: String): Int? = (VhalBridge.read(name) as? VhalBridge.Result.Ok)?.value?.trim()
            ?.let { it.toIntOrNull() ?: it.toDoubleOrNull()?.toInt() }
        return AmbientLight.Reading(int(VhalBridge.WriteRules.AMBIENT_STATUS), int(VhalBridge.WriteRules.AMBIENT_BRI_STATUS))
    }

    /** One look (the runner's thread only). */
    private fun tick() {
        val cfg = settings ?: return
        val now = SystemClock.elapsedRealtime()                 // counts sleep: a long gap means the car slept
        val d = demo()
        // Fisker's launcher shown: its own setting is left alone unless the owner chose one here (FiskerLauncher.defaultMayAct)
        val saved = app?.let { saved(it) } ?: false
        val mayAct = FiskerLauncher.defaultMayAct(saved, ClimateOverlay.launcher.value)
        // camping mode switched the ambient lighting off for the night: nothing sent until it ends (then it starts afresh)
        val held = CampingMode.holdsAmbient
        val bridge = cfg.on && mayAct && !d && !held && VhalBridge.available()
        val step = synchronized(lock) {
            AmbientLight.decide(state, AmbientLight.Obs(now, bridge, cfg, d)).also { state = it.state }
        }
        val b = step.send ?: return
        val r = VhalBridge.writeAmbient(b)
        val ok = r is VhalBridge.Result.Ok
        var reading: AmbientLight.Reading? = null
        if (ok) {
            runCatching { Thread.sleep(AmbientLight.CONFIRM_DELAY_MS) }
            reading = readConsole().also { _reading.value = it }
        }
        val confirmed = ok && AmbientLight.confirms(reading, b)
        val after = synchronized(lock) { AmbientLight.sent(state, b, now, ok, reading).also { state = it } }
        if (!confirmed || step.why != AmbientLight.Why.KEEP_ALIVE) {
            val what = when {
                !ok -> r.text()
                confirmed -> "confirmed on at $b"
                else -> "not confirmed (status ${reading?.status}, brightness ${reading?.brightness}; try ${after.misses})"
            }
            log("brightness $b (${step.why?.name?.lowercase()}) -> $what")
        }
    }
}
