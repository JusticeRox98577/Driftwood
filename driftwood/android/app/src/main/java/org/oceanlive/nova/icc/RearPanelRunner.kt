package org.oceanlive.nova.icc

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Answers the rear passengers' climate panel (icc/RearPanel.kt) where Fisker's launcher, which did it, is gone: it shows the driver's
 * temperature, the fan and the rear seats' heat, and its buttons do what Driftwood's own do, by the same paths and limits. Any gear,
 * as those; never in Demo. A locked panel, or one that
 * is off, changes nothing. Two threads: a tap there is as short as 0.2 s, so nothing may hold up the one that looks for it (a first
 * version, which connected anew for each look and read the climate in between, missed nearly every second tap in the car).
 */
object RearPanelRunner {
    /** From one look at the buttons to the next, and while somebody uses them; a look takes about 50 ms. */
    private const val TICK_MS = 110L
    private const val BUSY_MS = 80L
    private const val BUSY_FOR_MS = 15_000L
    /** The panel off, locked, or the climate as it was. */
    private const val LOOK_MS = 2_000L
    /** Just after a press the car's readings follow within a second. */
    private const val SOON_MS = 500L
    private const val SOON_FOR_MS = 3_000L
    private const val FAR_MS = 10_000L

    private var thread: Thread? = null
    private val runs = java.util.concurrent.atomic.AtomicInteger()
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "rear-panel-show").apply { isDaemon = true } }
    private val writing = AtomicBoolean()
    /** What the panel was given last; the writer's, cleared by the loop. */
    private val shown = java.util.concurrent.ConcurrentHashMap<RearPanel.Out, Double>()
    @Volatile private var now = RearPanel.Readings()
    @Volatile private var soonUntil = 0L

    @Synchronized fun start(context: Context) {
        if (thread?.isAlive == true) return
        val c = context.applicationContext; val mine = runs.incrementAndGet(); val run = Run(mine)
        thread = Thread({ try { while (runs.get() == mine) Thread.sleep(runCatching { look(c, run) }.getOrElse { gone(FAR_MS, run) }) } catch (_: InterruptedException) {} finally { run.kept.close() } }, "rear-panel")
            .apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1; start() }
    }
    @Synchronized fun stop() { runs.incrementAndGet(); thread?.interrupt(); thread = null }

    /** One thread's: its connection and what it saw. A stopped one, still busy, leaves the next one's alone. */
    private class Run(val id: Int) {
        val kept = VhalBridge.Kept()
        val presses = RearPanel.Presses()
        val raw = IntArray(LOOKED); val replies = arrayOfNulls<String>(LOOKED)
        var failed = 0
        val current get() = runs.get() == id
    }
    private val BUTTONS = RearPanel.Button.entries.size
    /** The buttons, then the panel's message, power and lock: a panel locked just now takes no press. */
    private val LOOKED = BUTTONS + 3
    private val buttons by lazy { VhalBridge.prepareBatch((RearPanel.Button.entries.map { it.prop } + RearPanel.readProps(false).take(3)).map { VhalProps.byName.getValue(it) }) }
    @Volatile private var lookedAt = Long.MIN_VALUE / 2
    @Volatile private var pressedAt = Long.MIN_VALUE / 2

    private fun gone(wait: Long, run: Run): Long { if (!run.current) return 0; run.presses.reset(); shown.clear(); now = RearPanel.Readings(); lookedAt = Long.MIN_VALUE / 2; run.kept.close(); return wait }

    /** One look; how long until the next. */
    private fun look(c: Context, run: Run): Long {
        if (!CameraCross.launcherGone(ClimateOverlay.launcher.value) || VhalBridge.demo()) return gone(FAR_MS, run)
        if (!CarButtonsRunner.carOn(c) || !VhalBridge.available()) return gone(LOOK_MS, run)
        val at = SystemClock.elapsedRealtime()
        if (at - lookedAt >= if (at < soonUntil) SOON_MS else LOOK_MS) readClimate(c, at, run)
        // no such panel in this car, or it is silent (a fuse, a hung one): given everything again when it is back
        if (now.heard == false) return gone(FAR_MS, run)
        if (!now.answers) { run.presses.reset(); return SOON_MS }
        val batch = buttons ?: return FAR_MS
        val raw = run.raw
        val got = if (run.kept.works) run.kept.read(batch, run.replies, raw) else VhalBridge.readBatchInto(batch, run.replies, raw)
        // a dropped connection is opened again at once, a bridge that is away is given time
        if (got <= 0) { run.presses.reset(); return if (++run.failed <= 2) 20 else SOON_MS }
        run.failed = 0
        if (!run.current) return 0
        if (!RearPanel.mayPress(raw[BUTTONS], raw[BUTTONS + 1], raw[BUTTONS + 2])) { run.presses.reset(); return SOON_MS }
        val seen = SystemClock.elapsedRealtime()
        run.presses.tick(raw, seen) { b, repeat -> press(c, b, repeat) }
        return ((if (seen - pressedAt <= BUSY_FOR_MS) BUSY_MS else TICK_MS) - (seen - at)).coerceAtLeast(1)
    }

    /** What the car reads, on the other thread, and what the panel shows of it. One at a time. */
    private fun readClimate(c: Context, at: Long, run: Run) {
        if (!writing.compareAndSet(false, true)) return
        lookedAt = at
        writer.execute {
            try {
                val got = VhalBridge.readBatch(RearPanel.readProps(rhd(c)).map { VhalProps.byName.getValue(it) })
                    .map { (it as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull() }
                if (!run.current) return@execute
                val r = RearPanel.readings(got)
                if (r.on != now.on) shown.clear()
                if (r.heard != null) now = r
                if (r.heard == true) show(c, r)
            } catch (_: Exception) {} finally { writing.set(false) }
        }
    }

    private fun rhd(c: Context) = DriveSide.flow(c).value == true
    private fun fahrenheit() = runCatching {
        org.oceanlive.nova.cluster.Units.fahrenheit(org.oceanlive.nova.cluster.ClusterConfig.settings.value.units) }.getOrDefault(false)

    /** The writer's thread. What was just pressed is shown at once: the car's own readings follow later. */
    private fun show(c: Context, r: RearPanel.Readings) {
        val ahead = r.copy(temp = CarButtonsRunner.sentTemp(!rhd(c)) ?: r.temp, fan = CarButtonsRunner.sentFan() ?: r.fan,
            seatLeft = seatSent[true].fresh()?.let(ClimateControl::seatCode) ?: r.seatLeft, seatRight = seatSent[false].fresh()?.let(ClimateControl::seatCode) ?: r.seatRight)
        for ((o, v) in RearPanel.shows(ahead, fahrenheit())) if (shown[o] != v) { if (VhalBridge.writeRear(o, v).isOk) shown[o] = v else return }
    }

    private fun press(c: Context, b: RearPanel.Button, repeat: Boolean) {
        val at = SystemClock.elapsedRealtime()
        pressedAt = at; soonUntil = at + SOON_FOR_MS; lookedAt = at - SOON_MS + 200     // looked at as soon as it is sent
        if (!repeat) DriveLog.add("Rear panel: ${b.name.lowercase().replace('_', ' ')}")
        val driver = !rhd(c)
        when (b) {
            RearPanel.Button.WARMER -> CarButtonsRunner.temp(driver, +1, repeat)
            RearPanel.Button.COOLER -> CarButtonsRunner.temp(driver, -1, repeat)
            RearPanel.Button.FAN_UP -> CarButtonsRunner.fan(+1, repeat)
            RearPanel.Button.FAN_DOWN -> CarButtonsRunner.fan(-1, repeat)
            RearPanel.Button.LOUDER -> CarButtonsRunner.volume(+1, repeat) { v, m -> ClimateOverlay.volumeShown(v, m) }
            RearPanel.Button.QUIETER -> CarButtonsRunner.volume(-1, repeat) { v, m -> ClimateOverlay.volumeShown(v, m) }
            RearPanel.Button.SEAT_LEFT -> seat(true)
            RearPanel.Button.SEAT_RIGHT -> seat(false)
            RearPanel.Button.AIR_LEFT -> air(-1)
            RearPanel.Button.AIR_RIGHT -> air(+1)
        }
    }

    /** What a seat or the air direction was just set to: a quick second tap goes on from there, not from a reading that lags. */
    private class Sent(val value: Int, val at: Long)
    private val seatSent = java.util.concurrent.ConcurrentHashMap<Boolean, Sent>()
    @Volatile private var airSent: Sent? = null
    private fun Sent?.fresh(): Int? = this?.takeIf { SystemClock.elapsedRealtime() - it.at in 0..CarButtons.PENDING_MS }?.value

    private fun seat(left: Boolean) {
        val level = seatSent[left].fresh() ?: ClimateControl.seatLevel(if (left) now.seatLeft else now.seatRight) ?: return
        val next = ClimatePages.seatNext(level)
        seatSent[left] = Sent(next, SystemClock.elapsedRealtime())
        StockClimate.rearSeat(left, next) { r -> if (!r.isOk) { seatSent.remove(left); DriveLog.add("Rear panel: seat heat: ${(r as? VhalBridge.Result.Err)?.message}") } }
    }

    private fun air(dir: Int) {
        val next = RearPanel.nextAir(airSent.fresh()?.let { it - 1 } ?: now.air, dir) ?: return
        airSent = Sent(next, SystemClock.elapsedRealtime())
        val mine = runs.get()
        writer.execute { if (runs.get() != mine) return@execute; val r = runCatching { VhalBridge.writeRear(RearPanel.Out.AIR, next.toDouble()) }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }; if (!r.isOk) { airSent = null; DriveLog.add("Rear panel: air direction: ${(r as? VhalBridge.Result.Err)?.message}") } }
    }
}
