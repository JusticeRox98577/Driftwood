package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Settings, Car buttons, "Button lights" at run time (ICC only); the decisions are ButtonLights' (pure, tested).
 * Started from NovaService: one look every ButtonLights.TICK_MS on its own thread (a cached bridge probe at most),
 * and a single VhalBridge.writeBacklight when ButtonLights.decide says so. Never the main thread, never Demo, nothing
 * while the bridge is down, nothing when switched off (never a 0).
 */
object ButtonLightsRunner {
    private const val TAG = "ButtonLights"
    private const val PREFS = "nova"
    private const val K_ON = "buttonLightsOn"
    private const val K_LEVEL = "buttonLightsLevel"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(c: Context): ButtonLights.Settings = ButtonLights.sanitize(ButtonLights.Settings(
        on = prefs(c).getBoolean(K_ON, ButtonLights.DEFAULT_ON),
        level = prefs(c).getInt(K_LEVEL, ButtonLights.DEFAULT_LEVEL),
    ))

    /** Saves [s] and sends the new level at once (when on, the bridge up, not Demo). */
    fun save(c: Context, s: ButtonLights.Settings) {
        val x = ButtonLights.sanitize(s)
        prefs(c).edit().putBoolean(K_ON, x.on).putInt(K_LEVEL, x.level).apply()
        settings = x
        poke()
    }

    private val lock = Any()
    private var exec: ScheduledExecutorService? = null
    @Volatile private var app: Context? = null
    @Volatile private var settings: ButtonLights.Settings? = null
    private var state = ButtonLights.State()

    private fun log(m: String) {
        runCatching { Log.i(TAG, m) }
        runCatching { DriveLog.add("Button lights: $m") }
    }

    private fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    /** NovaService started (ICC): starts the looks (once per process). */
    fun start(context: Context) {
        val c = context.applicationContext
        synchronized(lock) {
            if (exec != null) return
            settings = load(c)
            app = c
            state = ButtonLights.State()
            exec = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "button-lights").apply { isDaemon = true } }
                .also { it.scheduleWithFixedDelay({ runCatching { tick() } }, 2_000, ButtonLights.TICK_MS, TimeUnit.MILLISECONDS) }
        }
    }

    fun stop() { synchronized(lock) { exec?.shutdownNow(); exec = null } }

    /** A setting changed: look now (on the runner's thread), without waiting out a failed send's retry. */
    private fun poke() {
        synchronized(lock) {
            state = state.copy(failedAt = null)
            exec?.execute { runCatching { tick() } }
        }
    }

    /** One look (the runner's thread only). */
    private fun tick() {
        val cfg = settings ?: return
        val now = SystemClock.elapsedRealtime()                 // counts sleep: a long gap means the car slept
        val d = demo()
        // Fisker's launcher shown: its own setting is left alone unless the owner chose one here (FiskerLauncher.defaultMayAct)
        val saved = app?.let { prefs(it).contains(K_ON) || prefs(it).contains(K_LEVEL) } ?: false
        val mayAct = FiskerLauncher.defaultMayAct(saved, ClimateOverlay.launcher.value)
        val bridge = cfg.on && mayAct && !d && VhalBridge.available()
        val step = synchronized(lock) {
            ButtonLights.decide(state, ButtonLights.Obs(now, bridge, cfg, d)).also { state = it.state }
        }
        val level = step.send ?: return
        val r = VhalBridge.writeBacklight(level)
        val ok = r is VhalBridge.Result.Ok
        synchronized(lock) { state = ButtonLights.sent(state, level, now, ok) }
        if (!ok || step.why != ButtonLights.Why.KEEP_ALIVE) log("level $level (${step.why?.name?.lowercase()}) -> ${if (ok) "sent" else r.text()}")
    }
}
