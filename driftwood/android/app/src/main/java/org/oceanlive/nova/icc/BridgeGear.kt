package org.oceanlive.nova.icc

/**
 * The car's real gear signal through the owner's VHAL bridge (VhalBridge.kt): FISKER_BUS1_VCU_GEARSIG with its
 * validity FISKER_BUS1_VCU_GEARSIGVLD, plus ESP's own speed (FISKER_BUS1_ESP_VEHSPD with FISKER_BUS1_ESP_VEHSPDVLD)
 * to check a P against. All four are in the reviewed read-only tier: read, never written.
 *
 * On a car with the bridge this is the PRIMARY Park source ([HeadUnit.bestGear]); its reading is trusted only while
 * the validity reads 1 (Valid) and the reading is fresh ([FRESH_MS]). A validity that reads anything else makes the gear
 * unknown, whatever the other sources say. Without a (fresh) reading the head unit's own logic (the car's log, then the
 * Car API, which shows "Gear unknown" rather than a false Neutral) decides, as on every car without the bridge (most
 * public cars). Unknown or invalid is never P ([HeadUnit.bridgeGear]).
 *
 * One batched, paced read of the four (one connection) every [POLL_MS], on its own thread so a slow bridge never
 * holds up the head unit's sensor poll. A missed answer doesn't take the last reading away: it counts until it is
 * [FRESH_MS] old, and a bridge that answered lately is asked again at once ([pauseMs]). Without a bridge it only asks
 * again every [ABSENT_MS] (a refused local connection: cheap).
 */
object BridgeGear {
    const val GEAR_SIG = "FISKER_BUS1_VCU_GEARSIG"
    const val GEAR_SIG_VLD = "FISKER_BUS1_VCU_GEARSIGVLD"
    const val SPEED = "FISKER_BUS1_ESP_VEHSPD"
    const val SPEED_VLD = "FISKER_BUS1_ESP_VEHSPDVLD"
    val NAMES = listOf(GEAR_SIG, GEAR_SIG_VLD, SPEED, SPEED_VLD)

    /** The head unit's sensor poll cadence: one batch of four per tick. */
    const val POLL_MS = 500L
    /** How often a car without a (working) bridge is asked again. */
    const val ABSENT_MS = 5_000L
    /** How old a reading may be and still count (a few missed polls); older: the head unit's logic decides. */
    const val FRESH_MS = 2_000L
    /** A bridge that answered this lately and is gone now is asked again every [POLL_MS]. */
    const val RECENT_MS = 60_000L

    /** One read of the four (null: not read / not a number), taken at [atMs] (SystemClock.elapsedRealtime). */
    data class Reading(val sig: Int?, val valid: Int?, val speedKmh: Double?, val speedValid: Int?, val atMs: Long)

    /** Pure: one reply as a number, or null (an error, no reply, not a number, NaN). */
    fun num(r: VhalBridge.Result?): Double? =
        (r as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }

    /**
     * Pure: a [VhalBridge.readBatch] answer for [NAMES] as a [Reading], or null when nothing in it was read (the bridge
     * didn't answer: no reading at all, so the head unit's logic decides).
     */
    fun parse(res: List<VhalBridge.Result>, atMs: Long): Reading? {
        val v = NAMES.indices.map { num(res.getOrNull(it)) }
        if (v.all { it == null }) return null
        fun int(d: Double?): Int? = d?.takeIf { it == Math.floor(it) && kotlin.math.abs(it) < 1e6 }?.toInt()
        return Reading(int(v[0]), int(v[1]), v[2], int(v[3]), atMs)
    }

    /** Pure: [r] while it is at most [FRESH_MS] old at [nowMs], else null. */
    fun freshOf(r: Reading?, nowMs: Long): Reading? = r?.takeIf { nowMs - it.atMs in 0..FRESH_MS }

    /** Pure: how long to wait while the bridge isn't there; [last]: the last reading it gave (null: none). */
    fun pauseMs(last: Reading?, nowMs: Long): Long = if (last != null && nowMs - last.atMs in 0..RECENT_MS) POLL_MS else ABSENT_MS

    @Volatile private var last: Reading? = null
    /** Whether the bridge ever answered with a reading since start (for the Drive log's source line). */
    @Volatile var seen = false
        private set
    @Volatile private var thread: Thread? = null
    @Volatile internal var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    /** The last reading while fresh, else null. Safe on any thread. */
    fun fresh(): Reading? = freshOf(last, clock())

    /** Tests: a reading as if just polled (null clears it). */
    internal fun setForTest(r: Reading?) { last = r; seen = r != null }

    @Synchronized fun start() {
        if (thread != null) return
        thread = kotlin.concurrent.thread(name = "bridge-gear", isDaemon = true) { loop() }
    }

    @Synchronized fun stop() {
        thread?.interrupt(); thread = null
        last = null
    }

    private fun loop() {
        val props = NAMES.mapNotNull { VhalProps.byName[it] }
        if (props.size != NAMES.size) return            // not in the readable list: nothing is ever read
        try {
            while (!Thread.currentThread().isInterrupted) {
                if (!VhalBridge.available()) { Thread.sleep(pauseMs(last, clock())); continue }
                val t0 = clock()
                val r = parse(VhalBridge.readBatch(props), t0)
                if (r != null) { last = r; seen = true }
                val spent = clock() - t0
                if (spent < POLL_MS) Thread.sleep(POLL_MS - spent)
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            runCatching { android.util.Log.w("BridgeGear", "gear signal poll stopped", e) }
        } finally {
            last = null
        }
    }

    /** Pure: the gear signal and its validity only (no speed: a log line with it would change on every tick). */
    fun describeSignal(r: Reading?): String =
        if (r == null) "not read" else "sig=${r.sig ?: "?"} (${HeadUnit.gearSigName(r.sig)}) vld=${r.valid ?: "?"}"

    /** Pure: the bridge reading's gear as [HeadUnit] decodes it, for logs. */
    fun describe(r: Reading?): String =
        if (r == null) "not read" else "sig=${r.sig ?: "?"} (${HeadUnit.gearSigName(r.sig)}) vld=${r.valid ?: "?"} " +
            "esp=${r.speedKmh?.let { "%.1f".format(java.util.Locale.ROOT, it) } ?: "?"}/${r.speedValid ?: "?"}"
}
