package org.oceanlive.nova.icc

import android.content.Context

/**
 * Whether the bridge may be holding the car's camera for Driftwood, and giving it back. The car's own rear camera may
 * need it at any moment, so it is treated like a view that was asked for ([SideCamera]): written down on the car before
 * it is taken, given back even when the bridge never said that it took it, tried again until the bridge has said yes,
 * and given back at the next start when Driftwood ended with it.
 *
 * Off the main thread. A start may wait for its answer for seconds; [release] from another thread doesn't wait for it.
 */
object CameraHold {
    /** The bridge's camera words ([CameraBridge]; a pretend one in tests). */
    interface Bridge {
        fun start(type: CameraBridge.Type): Answer
        fun probe(): Answer
        fun stop(): Stopped
        /** Ends a [start] or [probe] that is waiting for its answer. */
        fun abort()
    }

    /** What the bridge said. [heard] false: nothing came back, so it may still be at it. */
    class Answer(val text: String?, val heard: Boolean = true)

    enum class Stopped {
        /** The bridge says it has let go. */
        YES,
        /** No answer, or a refusal: try again. */
        NO,
        /** There is no bridge: whatever it held went with it. */
        NO_BRIDGE,
    }

    /** What a start or a probe that was given up answers. */
    const val GIVEN_UP = "The camera was closed again."
    /**
     * How long the bridge may still be working on something it never answered. It takes its commands side by side, so a
     * "stopped" from within this time may have come before the start took hold: it is asked again until the time is over.
     */
    const val UNSETTLED_MS = 25_000L
    const val QUICK_TRIES = 40
    private const val KEY = "camera_held"

    @Volatile internal var bridge: Bridge = CameraBridge
    @Volatile internal var now: () -> Long = { System.nanoTime() / 1_000_000 }
    @Volatile internal var retryMs = 1_000L
    @Volatile internal var slowMs = 30_000L
    /** Keeps "it may be held" on the car. */
    @Volatile internal var save: ((Boolean) -> Unit)? = null

    private val lock = Object()
    /** One stop at a time, and never one on its way while a start goes out: it could reach the bridge after it. */
    private val stopping = Any()
    private var wanted = false
    private var asking = 0
    private var unsettledUntil = Long.MIN_VALUE
    private var tries = 0
    private var watcher: Thread? = null
    @Volatile var held = false
        private set

    /** NovaService started (ICC): gives back what Driftwood held when it was last stopped, unless the car's screen restarted since. */
    fun atServiceStart(context: Context) {
        val c = context.applicationContext ?: context
        Thread({ runCatching { load(c); if (held) { giveBack(); watch() } } }, "camera-hold-start").apply { isDaemon = true; start() }
    }

    /** Off the main thread; once per process. */
    fun load(context: Context): Unit = synchronized(lock) {
        if (save != null) return
        val p = context.getSharedPreferences(VhalBridge.CAR_STATE_PREFS, Context.MODE_PRIVATE)
        // the bridge lives in memory only: after a restart of the car's screen there is nothing left to give back
        if (p.getString(KEY, null) == BootId.now) { held = true; unsettledUntil = now() + UNSETTLED_MS }
        save = { on -> p.edit().apply { if (on) putString(KEY, BootId.now) else remove(KEY) }.commit() }
    }

    /** Has the bridge take [type]'s pictures; null: it does. Not asked at all once [still] says no. */
    fun start(type: CameraBridge.Type, still: () -> Boolean = { true }): String? = asked(still) { bridge.start(type) }
    /** Has the bridge take one picture of each kind and say what it got. */
    fun probe(still: () -> Boolean = { true }): String? = asked(still) { bridge.probe() }

    private fun asked(still: () -> Boolean, ask: () -> Answer): String? {
        synchronized(lock) { wanted = true; held = true; asking++; save?.invoke(true) }
        var heard = true
        try {
            synchronized(stopping) { }                          // a stop on its way arrives first
            // given back by the other thread just before this: then nobody is left to give it back after
            if (!still()) synchronized(lock) { wanted = false }
            if (!synchronized(lock) { wanted }) return GIVEN_UP
            heard = false
            return ask().also { heard = it.heard }.text
        } finally {
            val over = synchronized(lock) {
                asking--
                if (!heard) unsettledUntil = now() + UNSETTLED_MS
                !wanted
            }
            // given up while it was asked: the stop sent then may have reached the bridge before this did
            if (over) { giveBack(); watch() }
        }
    }

    /** Gives the camera back, now and until the bridge has taken it. */
    fun release() {
        synchronized(lock) { wanted = false; if (!held) return; tries = 0; lock.notifyAll() }
        runCatching { bridge.abort() }
        giveBack()
        watch()
    }

    private fun giveBack(): Unit = synchronized(stopping) {
        if (synchronized(lock) { !held || wanted }) return
        val s = runCatching { bridge.stop() }.getOrDefault(Stopped.NO)
        synchronized(lock) {
            val sure = s == Stopped.NO_BRIDGE || (s == Stopped.YES && now() >= unsettledUntil)
            if (sure && asking == 0 && !wanted) { held = false; save?.invoke(false) }
        }
    }

    private fun watch(): Unit = synchronized(lock) {
        if (watcher != null || !held || wanted) return
        watcher = Thread({
            while (true) {
                val on = synchronized(lock) {
                    val wait = if (tries++ < QUICK_TRIES) retryMs else slowMs
                    if (held && !wanted) lock.wait(wait)         // a new [release] ends the wait: its own quick tries begin
                    (held && !wanted).also { if (!it) watcher = null }
                }
                if (!on) break
                giveBack()
            }
        }, "camera-hold").apply { isDaemon = true; start() }
    }

    internal fun resetForTest() = synchronized(lock) {
        bridge = CameraBridge; now = { System.nanoTime() / 1_000_000 }; retryMs = 1_000; slowMs = 30_000; save = null
        wanted = false; asking = 0; unsettledUntil = Long.MIN_VALUE; tries = 0; held = false; lock.notifyAll()
    }
}
