package org.oceanlive.nova.icc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The stock climate page's car side (ui/StockClimateScreen.kt): what the car reads, and the presses Driftwood's other
 * climate screens don't have (climate power, SYNC, the rear seats, the rear panel's lock, the four electric vents).
 * Only through VhalBridge.writeStock, writeVent and writeClimate, with their rules: any gear, never in Demo, never on the
 * main thread, only their lists' values.
 *
 * After each power or SYNC press the car's own reading
 * is looked at, and a press that changed nothing says so ([follow]). A car that doesn't report one of them hasn't got it, and
 * its key isn't drawn ([offers]).
 *
 * Presses go out one after the other on ClimateActions' worker, at most [MAX_WRITES] writes a second in all, and two
 * vents at least [VENT_GAP_MS] apart. While one waits, a newer press of the same control takes its place.
 */
object StockClimate {
    /** Which of the controls the car may lack it has; the key of one it hasn't is left out and the gap closed. */
    data class Offers(val power: Boolean, val sync: Boolean, val rearLeft: Boolean, val rearRight: Boolean, val rearLock: Boolean) {
        companion object {
            val ALL = Offers(power = true, sync = true, rearLeft = true, rearRight = true, rearLock = true)
            /** Before the car has said anything: what belongs to every climate, and nothing of what depends on the trim. */
            val FIRST = Offers(power = true, sync = true, rearLeft = false, rearRight = false, rearLock = false)
        }
    }

    /**
     * What the car has said about each of them since Driftwood started; the one place that decides what is offered. One whose
     * reading came once stays: a look that misses it doesn't take its key away under the finger. Climate power and SYNC are
     * there from the start and go when the car has answered [LOOKS] times without them; the rear seats' heat and the rear
     * panel, which not every trim has, come with their first reading. The panel's 0 is "locked", and may as well be all that a
     * car without one ever says: after [LOOKS_LOCK] presses that changed nothing its key goes, until a 1 was read once.
     */
    internal class CarHas {
        private val seen = java.util.EnumSet.noneOf(ClimateControl.StockControl::class.java)
        private var unlocked = false
        private var stuck = 0
        private val missed = java.util.EnumMap<ClimateControl.StockControl, Int>(ClimateControl.StockControl::class.java)

        /** One answer of the car, by the names that were asked for (null: nothing came for that one). A car that said nothing at all says nothing about its controls either. */
        @Synchronized fun heard(raw: Map<String, String?>): Offers {
            if (raw.values.any { it != null }) for (c in ClimateControl.StockControl.entries) if (c.status in raw) {
                if (StockClimateReader.says(c, raw[c.status])) seen += c else missed[c] = (missed[c] ?: 0) + 1
            }
            if (StockClimateReader.lockedOf(raw[ClimateControl.StockControl.REAR_LOCK.status]) == false) unlocked = true
            return now()
        }

        /** A press on the rear panel's lock went out, and its reading stayed as it was. */
        @Synchronized fun lockStayed(): Offers { stuck++; return now() }

        private fun now(): Offers {
            fun there(c: ClimateControl.StockControl) = c in seen || (missed[c] ?: 0) < LOOKS
            return Offers(there(ClimateControl.StockControl.POWER), there(ClimateControl.StockControl.SYNC), ClimateControl.StockControl.REAR_LEFT_SEAT in seen,
                ClimateControl.StockControl.REAR_RIGHT_SEAT in seen, ClimateControl.StockControl.REAR_LOCK in seen && (unlocked || stuck < LOOKS_LOCK))
        }
        companion object { const val LOOKS = 3; const val LOOKS_LOCK = 2 }
    }
    @Volatile private var has = CarHas()
    private val offersNow = MutableStateFlow(Offers.FIRST)
    val offers: StateFlow<Offers> get() = previewOffers ?: offersNow
    /** The page's reader and the lower screen's strip tell here what each of their requests brought. */
    internal fun heard(raw: Map<String, String?>) { offersNow.value = has.heard(raw) }

    /**
     * Pure: the climate is off. A fan that runs, or an A/C that is on, says more than the switch's own reading ([power]), which
     * nobody has compared with a car yet: read the wrong way round it would hide the vents of a climate that is on.
     */
    fun off(power: Boolean?, fan: Int?, ac: Boolean?): Boolean = power == false && (fan ?: 0) == 0 && ac != true

    /**
     * Pure: whether the climate runs, for every key that switches it: what the key shows, and a tap asks for the other. The
     * switch's reading alone isn't enough ([off]): where it says off while the fan blows, a tap has to switch off. Null: not
     * read, so nobody knows which way and nothing is sent.
     */
    fun runs(power: Boolean?, fan: Int?, ac: Boolean?): Boolean? = when {
        power == null -> null
        power -> true
        fan != null -> fan > 0
        else -> ac == true
    }

    /** The four air vents, as seen from the seats. */
    enum class Vent(internal val control: ClimateControl.VentControl) {
        LEFT(ClimateControl.VentControl.LEFT), MID_LEFT(ClimateControl.VentControl.MID_LEFT),
        MID_RIGHT(ClimateControl.VentControl.MID_RIGHT), RIGHT(ClimateControl.VentControl.RIGHT);

        val label: String get() = control.label
    }

    /** Where a vent points, in percent (-100 left / top, 100 right / bottom); null: not read, or closed. */
    data class VentAt(val x: Int?, val y: Int?, val closed: Boolean?)
    internal val ventMemory = VentMemory()

    /**
     * The car's own readings, so that they are right after a press on the car's own buttons too; null: not read lately.
     * Seats are levels, 0 off, 1 low .. 3 high, from the car's codes. A vent that wasn't read at all isn't in [vents].
     */
    data class Readings(val power: Boolean? = null, val sync: Boolean? = null, val ac: Boolean? = null, val auto: Boolean? = null, val recirc: Boolean? = null,
        val frontDefrost: Boolean? = null, val rearDefrost: Boolean? = null, val wheel: Boolean? = null, val airflow: Int? = null, val driverC: Double? = null,
        val passengerC: Double? = null, val fan: Int? = null, val driverSeat: Int? = null, val passengerSeat: Int? = null, val rearLeftSeat: Int? = null,
        val rearRightSeat: Int? = null, val rearLocked: Boolean? = null, val vents: Map<Vent, VentAt> = emptyMap())

    // ---- reading ----

    /** Time since boot, which a time sync never moves (replaceable in tests). */
    @Volatile internal var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    private val wake = Object()
    private var woken = false
    private val reader = StockClimateReader(
        readBatch = { VhalBridge.readBatch(it) },
        now = { clock() },
        launch = { r -> Thread(r, "stock-climate").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start() },
        sleep = { ms -> synchronized(wake) { if (!woken) wake.wait(ms); woken = false } },
        heard = { raw ->
            heard(raw)
            if (!previewing && !VhalBridge.demo()) for (v in Vent.entries) {
                val c = v.control
                if (c.leftRightStatus !in raw) continue
                StockClimateReader.ventOf(raw[c.upDownStatus], raw[c.leftRightStatus])?.let {
                    ventMemory.update(v, it, clock())
                }
            }
        },
    )

    private var previewReadings: StateFlow<Readings>? = null
    private var previewAirbag: StateFlow<Boolean?>? = null
    private var previewOffers: StateFlow<Offers>? = null
    internal val previewing: Boolean get() = previewReadings != null

    val readings: StateFlow<Readings> get() = previewReadings ?: reader.run { forgetOld(); readings }
    /** The passenger airbag mark: true ON, false OFF, null: show nothing. Read only. */
    val airbag: StateFlow<Boolean?> get() = previewAirbag ?: reader.airbag

    /** Reads while the handle is open (ui/StockReadings.kt). */
    fun subscribe(): AutoCloseable = reader.page().also { wakeReader() }
    fun subscribeAirbag(): AutoCloseable = reader.mark().also { wakeReader() }

    private fun wakeReader() = synchronized(wake) { woken = true; wake.notifyAll() }

    /** Reads again shortly: call it after a press that went another way (A/C, the fan, a temperature); ours do it themselves. */
    fun soon() { later(SOON_MS) { reader.soon(); wakeReader() } }
    /** How long the car takes to follow a press. */
    private const val SOON_MS = 700L

    private val timer by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "stock-climate-later").apply { isDaemon = true } } }
    private fun later(ms: Long, job: () -> Unit) { runCatching { timer.schedule({ runCatching(job) }, ms, TimeUnit.MILLISECONDS) } }

    // ---- pressing ----

    /** At most so many writes in any second, all of them together. */
    const val MAX_WRITES = 4
    const val VENT_GAP_MS = 400L

    /**
     * What waits to be sent, with its times ([now]). Pure but for that. One press per control ([key]): a newer one takes
     * the older one's place in the line, whose answer is then never given.
     */
    internal class Line(private val now: () -> Long) {
        /** [writes]: how many commands it may send (at most [MAX_WRITES]). */
        class Press(val key: Any, val writes: Int, val send: () -> Unit)

        private val waiting = LinkedHashMap<Any, Press>()
        private val sentAt = ArrayDeque<Long>()
        private var ventAt = Long.MIN_VALUE / 2

        @Synchronized fun add(p: Press) { waiting[p.key] = p }
        /** Nothing waits and nothing was sent (tests). */
        @Synchronized fun clear() { waiting.clear(); sentAt.clear(); ventAt = Long.MIN_VALUE / 2 }

        /** The next press that may go now (counted as sent), or how long until one may; null: nothing waits. */
        @Synchronized fun next(): Pair<Press?, Long>? {
            if (waiting.isEmpty()) return null
            val t = now()
            while (sentAt.isNotEmpty() && t - sentAt.first() >= 1_000) sentAt.removeFirst()
            var wait = Long.MAX_VALUE
            for (p in waiting.values) {
                val vent = p.key is Vent
                // room for all of its writes: the oldest ones that are in the way have to be a second old
                val over = sentAt.size + p.writes - MAX_WRITES
                val rate = if (over <= 0) 0L else sentAt[minOf(over, sentAt.size) - 1] + 1_000 - t
                val need = maxOf(rate, if (vent) ventAt + VENT_GAP_MS - t else 0L)
                if (need <= 0) {
                    waiting.remove(p.key)
                    repeat(p.writes) { sentAt.addLast(t) }
                    if (vent) ventAt = t
                    return p to 0L
                }
                wait = minOf(wait, need)
            }
            return null to wait
        }
    }

    private val line = Line { clock() }

    /**
     * One press of [key], sent when its turn comes. [follows]: what the car reads for it now, true: as it was pressed, null: it
     * doesn't say; with it [done] hears how that went ([follow]), without it only whether the car took the command.
     */
    private fun press(key: Any, writes: Int, done: (VhalBridge.Result) -> Unit, follows: (() -> Boolean?)? = null, send: () -> VhalBridge.Result) {
        if (key == ClimateControl.Control.AIRFLOW || key == ClimateControl.StockControl.POWER || key == ClimateControl.Control.AUTO)
            ClimateActions.supersedeDirection()
        val mine = presses.merge(key, 1, Int::plus)
        line.add(Line.Press(key, writes) {
            val r = runCatching(send).getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }
            soon()
            val until = System.nanoTime() + followMostMs * 1_000_000
            if (follows == null || !r.isOk) done(r) else follow(FOLLOW_LOOKS) { looks ->
                // a slow bridge gets fewer looks, not more time
                val left = if (System.nanoTime() >= until) 0 else looks
                if (presses[key] != mine) return@follow true                       // pressed again meanwhile: that one is looked at
                val now = follows()
                val end = if (now == true) r else if (left > 0) null else VhalBridge.Result.Err(if (now == null) NOT_SAID else NOT_FOLLOWED)
                end?.let(done)
                end != null
            }
        })
        pump()
    }

    /** How often each control was pressed. */
    private val presses = java.util.concurrent.ConcurrentHashMap<Any, Int>()
    /** The car gets five seconds to show what a press did. */
    @Volatile internal var followMs = 500L
    private const val FOLLOW_LOOKS = 10
    @Volatile internal var followMostMs = 6_000L
    /** What a press says that the car took without its reading changing, and one it says nothing about. */
    internal const val NOT_FOLLOWED = "sent, but the car shows no change"
    internal const val NOT_SAID = "sent, but the car doesn't say whether it did it"

    /** [look] every [followMs] until it is over; it hears how many looks are left. */
    private fun follow(looks: Int, look: (Int) -> Boolean) { later(followMs) { if (!look(looks - 1)) follow(looks - 1, look) } }

    /** Sends what may go now, on ClimateActions' worker; the rest when its time has come (the worker isn't kept waiting). */
    private fun pump(): Unit = ClimateActions.run {
        while (true) {
            val (p, wait) = line.next() ?: break
            if (p == null) { later(wait) { pump() }; break }
            runCatching { p.send() }
        }
    }

    private fun write(c: ClimateControl.StockControl, value: Int) = VhalBridge.writeStock(c, value)
    private fun read(status: String): String? = (VhalBridge.read(status) as? VhalBridge.Result.Ok)?.value
    /** Climate power and SYNC as the car reads them right now. */
    private fun reads(c: ClimateControl.StockControl): Boolean? = StockClimateReader.oneIsOn(read(c.status))

    /** How long AUTO, the front defrost and SYNC may still read as before after their press. */
    private const val TOGGLE_LAG_MS = 3_000L
    @Volatile private var defrostAt = Long.MIN_VALUE / 2
    /** What that press was for: true on, false off; null: nobody knew. The car's reading says so only later. */
    @Volatile private var defrostTo: Boolean? = null
    @Volatile private var autoAt = Long.MIN_VALUE / 2
    @Volatile private var syncAt = Long.MIN_VALUE / 2

    /**
     * Pure: whether its toggle goes out to end it, as it reads now ([on]) and [sinceMs] after the last time one did: right
     * after that "on" may still be the old reading, unless that one was to switch it on ([to]).
     */
    internal fun endsDefrost(on: Boolean?, sinceMs: Long, to: Boolean? = false): Boolean = on == true && (sinceMs >= TOGGLE_LAG_MS || to == true)

    /** The front defrost's toggle just went out from somewhere else (ClimateActions), with the car reading [was] before it (null: not known). */
    internal fun defrostPressed(was: Boolean?) {
        val now = clock()
        // a second one before the car has followed the first goes back again, whatever it reads
        defrostTo = (if (now - defrostAt < TOGGLE_LAG_MS) defrostTo ?: was else was)?.not()
        defrostAt = now
    }

    /** What a press says when the control's state isn't known, and a guess could do the opposite. */
    internal const val NOT_READ = "not read yet"
    internal const val STILL_FOLLOWING = "one moment, the car is still following the last tap"

    /**
     * Switches the front defrost off (worker thread). Its press is a toggle and its reading lags: read now, and never
     * sent twice within [TOGGLE_LAG_MS], which would switch it on again. Not read: nothing is sent for it.
     */
    private fun endDefrost(): VhalBridge.Result {
        val on = ClimatePages.onOff(read(LiveCatalog.CLIMATE_STATUS.getValue(ClimateControl.Control.FRONT_DEFROST)))
        if (!endsDefrost(on, clock() - defrostAt, defrostTo)) return VhalBridge.Result.Ok(null)
        return VhalBridge.writeClimate(ClimateControl.Control.FRONT_DEFROST, 1).also { if (it.isOk) { defrostAt = clock(); defrostTo = false } }
    }

    /** Climate power. Off, with the front defrost on: the defrost is switched off first. */
    fun power(on: Boolean, done: (VhalBridge.Result) -> Unit = {}) = press(ClimateControl.StockControl.POWER, if (on) 1 else 3, done, { reads(ClimateControl.StockControl.POWER)?.let { it == on } }) {
        val r = if (on) VhalBridge.Result.Ok(null) else endDefrost()
        if (r.isOk) write(ClimateControl.StockControl.POWER, if (on) 1 else 2) else r
    }

    /**
     * The air direction [mode] (ClimateControl.Control.AIRFLOW): with the front defrost on,
     * that ends first; null: only that. One press as a whole, so that a quick second tap can't switch the defrost on again.
     */
    fun airflow(mode: Int?, done: (VhalBridge.Result) -> Unit = {}) =
        press(ClimateControl.Control.AIRFLOW, if (readings.value.frontDefrost == false) 2 else 4, done) {
            val r = endDefrost()
            if (r.isOk && mode != null) VhalBridge.writeClimate(ClimateControl.Control.AIRFLOW, mode) else r
        }

    /**
     * SYNC: its command is a toggle, so nothing goes out when the car already reads [on], when it isn't read at all (it
     * could go the wrong way), or within [TOGGLE_LAG_MS] of the last one (two quick taps would end where they began). On
     * also switches the climate on.
     */
    fun sync(on: Boolean, done: (VhalBridge.Result) -> Unit = {}) =
        press(ClimateControl.StockControl.SYNC, if (on) 2 else 1, done, { reads(ClimateControl.StockControl.SYNC)?.let { it == on } }) {
        when (reads(ClimateControl.StockControl.SYNC)) {
            on -> return@press VhalBridge.Result.Ok(null)
            null -> return@press VhalBridge.Result.Err(NOT_READ)
            else -> if (clock() - syncAt < TOGGLE_LAG_MS) return@press VhalBridge.Result.Err(STILL_FOLLOWING)
        }
        val r = if (on) write(ClimateControl.StockControl.POWER, 1) else VhalBridge.Result.Ok(null)
        if (r.isOk) write(ClimateControl.StockControl.SYNC, 1).also { if (it.isOk) syncAt = clock() } else r
    }

    /** A fan hold requests AUTO on, never AUTO off. A normal AUTO press already includes the power-on marker. */
    fun autoOn(fanStopped: Boolean, done: (VhalBridge.Result) -> Unit) {
        val auto = ClimateControl.Control.AUTO
        fun active() = ClimatePages.onOff(read(LiveCatalog.CLIMATE_STATUS.getValue(auto)))
        fun running() = reads(ClimateControl.StockControl.POWER)
            ?: ClimatePages.intOf(read(LiveCatalog.FAN), 0..7)?.let { it > 0 }
        press(auto, 2, done, { active()?.let { if (it) running() else false } }) {
            when (active()) {
                null -> VhalBridge.Result.Err(NOT_READ)
                true -> if (running() == true && !fanStopped) VhalBridge.Result.Ok(null)
                    else write(ClimateControl.StockControl.POWER, 1)
                false -> if (clock() - autoAt < TOGGLE_LAG_MS) VhalBridge.Result.Err(STILL_FOLLOWING)
                    else VhalBridge.writeClimate(auto, 1).also { if (it.isOk) autoAt = clock() }
            }
        }
    }

    /** The car's battery-low level: at [BATTERY_LOW] nothing goes out for a seat. */
    private const val BATTERY_LEVEL = "FISKER_BUS1_BCM_APPLIANCECLSLVL"
    private const val BATTERY_LOW = 3

    /** [send], for a seat: not while the car saves its battery (not read: as if it doesn't). */
    private fun unlessLow(send: () -> VhalBridge.Result): VhalBridge.Result =
        if (ClimatePages.intOf(read(BATTERY_LEVEL), Int.MIN_VALUE..Int.MAX_VALUE) == BATTERY_LOW) VhalBridge.Result.Err("not now, the car is saving its battery")
        else send()

    /** A front seat's heat [level], 0 off, 1 low .. 3 high: the same press as on Driftwood's other climate screens, which was tried in the car. */
    fun frontSeat(driver: Boolean, level: Int, done: (VhalBridge.Result) -> Unit = {}) {
        val c = if (driver) ClimateControl.Control.DRIVER_SEAT_HEAT else ClimateControl.Control.PASSENGER_SEAT_HEAT
        val l = level.coerceIn(0, 3)
        press(c, 2, done) { unlessLow { VhalBridge.writeClimate(c, l) }.also { if (it.isOk) ClimateActions.noteSeat(driver, l) } }
    }

    private val rearSent = MutableStateFlow<Map<Boolean, Int>>(emptyMap())
    /** The level last sent to each rear seat (left true), kept also when the car showed no change (StockClimateLogic.rearSeat). */
    val rearSeats: StateFlow<Map<Boolean, Int>> get() = rearSent

    /** A rear seat's heat [level], by the car's code. */
    fun rearSeat(left: Boolean, level: Int, done: (VhalBridge.Result) -> Unit = {}) {
        val c = if (left) ClimateControl.StockControl.REAR_LEFT_SEAT else ClimateControl.StockControl.REAR_RIGHT_SEAT
        val code = ClimateControl.seatCode(level)
        press(c, 1, done, { ClimatePages.intOf(read(c.status), 1..4)?.let { it == code } }) {
            // without a clear answer it may have gone out all the same
            unlessLow { write(c, code) }.also { if (it !is VhalBridge.Result.Err || VhalBridge.unanswered(it.message)) rearSent.value += (left to level.coerceIn(0, 3)) }
        }
    }

    /** The rear passengers' climate panel; [locked] null: it isn't read, so nobody knows which way a tap should go, and nothing is sent. */
    fun rearLock(locked: Boolean?, done: (VhalBridge.Result) -> Unit = {}) =
        press(ClimateControl.StockControl.REAR_LOCK, 1, { r -> if ((r as? VhalBridge.Result.Err)?.message == NOT_FOLLOWED) offersNow.value = has.lockStayed(); done(r) }, { StockClimateReader.lockedOf(read(ClimateControl.StockControl.REAR_LOCK.status))?.let { it == locked } }) {
            if (locked == null) VhalBridge.Result.Err(NOT_READ) else write(ClimateControl.StockControl.REAR_LOCK, if (locked) 0 else 1)
        }

    /**
     * Points [v] at [x], [y] (percent) and opens it. Call it once, when the finger lifts: nothing goes out while
     * dragging. [done] isn't called for a place that a newer one replaced before it was sent.
     */
    fun vent(v: Vent, x: Int, y: Int, done: (VhalBridge.Result) -> Unit = {}) =
        press(v, 2, done) {
            VhalBridge.writeVent(v.control, ClimateControl.ventCode(y), ClimateControl.ventCode(x)).also {
                if (it.isOk && !previewing) ventMemory.update(v, VentAt(x, y, false), clock(), sent = true)
            }
        }

    /** Closes [v]; [vent] opens it again. */
    fun closeVent(v: Vent, done: (VhalBridge.Result) -> Unit = {}) =
        press(v, 1, done) {
            VhalBridge.writeVent(v.control, null, ClimateControl.VENT_CLOSED).also {
                if (it.isOk && !previewing) ventMemory.update(v, VentAt(null, null, true), clock(), sent = true)
            }
        }

    /** Tests and previews: shows [r] and [airbag] whatever the car says, as a car that has [offers] (null: what [r] says); [r] null: the car again. */
    internal fun setForPreview(r: Readings?, airbag: Boolean? = null, offers: Offers? = null) {
        defrostAt = Long.MIN_VALUE / 2; defrostTo = null; syncAt = Long.MIN_VALUE / 2; autoAt = Long.MIN_VALUE / 2; line.clear(); presses.clear(); rearSent.value = emptyMap()
        previewReadings = r?.let { MutableStateFlow(it) }
        previewAirbag = r?.let { MutableStateFlow(airbag) }
        previewOffers = (offers ?: r?.let { Offers.FIRST.copy(rearLeft = it.rearLeftSeat != null, rearRight = it.rearRightSeat != null, rearLock = it.rearLocked != null) })?.let { MutableStateFlow(it) }
        has = CarHas(); offersNow.value = Offers.FIRST
    }
}
