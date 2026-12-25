package org.oceanlive.nova.icc

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.OwnerPreview
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The stock climate page's car side (ui/StockClimateScreen.kt): what the car reads, and the presses Driftwood's other
 * climate screens don't have (climate power, SYNC, the rear seats, the rear panel's lock, the four electric vents).
 * Only through VhalBridge.writeStock, writeVent and writeClimate, with their rules: any gear, never in Demo, never on the
 * main thread, only their lists' values.
 *
 * None of the new ones has been tried in a car yet. The owner's car draws them, and they go out once its switch "New car
 * controls (untested)" is on; until then a tap says where that is ([press]). Every other build leaves each one out until
 * it has been tried ([offers]).
 *
 * Presses go out one after the other on ClimateActions' worker, at most [MAX_WRITES] writes a second in all, and two
 * vents at least [VENT_GAP_MS] apart. While one waits, a newer press of the same control takes its place.
 */
object StockClimate {
    /** What the page may offer in this build; what isn't is left out and the gap closed. */
    data class Offers(val power: Boolean, val sync: Boolean, val vents: Boolean, val rearSeats: Boolean, val rearLock: Boolean, val airbag: Boolean)

    /** Pure: [owner]: the owner's own car, where what isn't confirmed yet is tried (OwnerPreview.untriedCommands). */
    internal fun offers(owner: Boolean) = Offers(
        power = owner || ClimateControl.POWER_CONFIRMED,
        // turning SYNC on switches the climate on first, so it needs both
        sync = owner || (ClimateControl.SYNC_CONFIRMED && ClimateControl.POWER_CONFIRMED),
        vents = owner || ClimateControl.VENTS_CONFIRMED,
        rearSeats = owner || ClimateControl.REAR_SEATS_CONFIRMED,
        rearLock = owner || ClimateControl.REAR_LOCK_CONFIRMED,
        airbag = owner || ClimateControl.AIRBAG_CONFIRMED,
    )
    /**
     * Pure: [r] as a page shows it. What climate power and SYNC read when they are on nobody has seen in a car yet, so where
     * their keys aren't offered ([o]) they count as not read: the fan alone says whether the climate runs, and each side has
     * its own temperature. Read the wrong way round they would hide the vents of a climate that is on.
     */
    internal fun shown(r: Readings, o: Offers): Readings = r.copy(power = r.power.takeIf { o.power }, sync = r.sync.takeIf { o.sync })
    private val built = offers(OwnerPreview.untriedCommands)
    val offers: Offers get() = previewOffers ?: built

    /**
     * Pure: whether the passenger airbag mark is drawn where it is [offered]: until it was compared with the car's own
     * ([confirmed]), only while the owner has the new car controls switched on. The wrong way round it would say the
     * opposite of the truth with somebody in that seat.
     */
    internal fun showsAirbag(offered: Boolean, switchOn: Boolean, confirmed: Boolean = ClimateControl.AIRBAG_CONFIRMED): Boolean = offered && (confirmed || switchOn)

    /** The four air vents, as seen from the seats. */
    enum class Vent(internal val control: ClimateControl.VentControl) {
        LEFT(ClimateControl.VentControl.LEFT), MID_LEFT(ClimateControl.VentControl.MID_LEFT),
        MID_RIGHT(ClimateControl.VentControl.MID_RIGHT), RIGHT(ClimateControl.VentControl.RIGHT);

        val label: String get() = control.label
    }

    /** Where a vent points, in percent (-100 left / top, 100 right / bottom); null: not read, or closed. */
    data class VentAt(val x: Int?, val y: Int?, val closed: Boolean?)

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
    )

    private var previewReadings: StateFlow<Readings>? = null
    private var previewAirbag: StateFlow<Boolean?>? = null
    private var previewOffers: Offers? = null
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
     * One press of [key], sent when its turn comes. One of the new controls ([tried] false) on a car whose switch is off:
     * nothing is read or sent for it, and [done] hears where the switch is.
     */
    private fun press(key: Any, writes: Int, done: (VhalBridge.Result) -> Unit, tried: Boolean = true, send: () -> VhalBridge.Result) {
        if (!tried && !VhalBridge.ownerBuild()) { ClimateActions.run { done(VhalBridge.Result.Err(OwnerPreview.newControlsOff)) }; return }
        line.add(Line.Press(key, writes) {
            val r = runCatching(send).getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }
            soon()
            done(r)
        })
        pump()
    }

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

    /** How long the front defrost and SYNC may still read as before after their press. */
    private const val TOGGLE_LAG_MS = 3_000L
    @Volatile private var defrostAt = Long.MIN_VALUE / 2
    /** What that press was for: true on, false off; null: nobody knew. The car's reading says so only later. */
    @Volatile private var defrostTo: Boolean? = null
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
    fun power(on: Boolean, done: (VhalBridge.Result) -> Unit = {}) = press(ClimateControl.StockControl.POWER, if (on) 1 else 3, done, ClimateControl.POWER_CONFIRMED) {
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
        press(ClimateControl.StockControl.SYNC, if (on) 2 else 1, done, ClimateControl.SYNC_CONFIRMED && ClimateControl.POWER_CONFIRMED) {
        when (StockClimateReader.oneIsOn(read(ClimateControl.StockControl.SYNC.status))) {
            on -> return@press VhalBridge.Result.Ok(null)
            null -> return@press VhalBridge.Result.Err(NOT_READ)
            else -> if (clock() - syncAt < TOGGLE_LAG_MS) return@press VhalBridge.Result.Err(STILL_FOLLOWING)
        }
        val r = if (on) write(ClimateControl.StockControl.POWER, 1) else VhalBridge.Result.Ok(null)
        if (r.isOk) write(ClimateControl.StockControl.SYNC, 1).also { if (it.isOk) syncAt = clock() } else r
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

    /** A rear seat's heat [level], by the car's code. */
    fun rearSeat(left: Boolean, level: Int, done: (VhalBridge.Result) -> Unit = {}) {
        val c = if (left) ClimateControl.StockControl.REAR_LEFT_SEAT else ClimateControl.StockControl.REAR_RIGHT_SEAT
        press(c, 1, done, ClimateControl.REAR_SEATS_CONFIRMED) { unlessLow { write(c, ClimateControl.seatCode(level)) } }
    }

    /** The rear passengers' climate panel; [locked] null: it isn't read, so nobody knows which way a tap should go, and nothing is sent. */
    fun rearLock(locked: Boolean?, done: (VhalBridge.Result) -> Unit = {}) =
        press(ClimateControl.StockControl.REAR_LOCK, 1, done, ClimateControl.REAR_LOCK_CONFIRMED) {
            if (locked == null) VhalBridge.Result.Err(NOT_READ) else write(ClimateControl.StockControl.REAR_LOCK, if (locked) 0 else 1)
        }

    /**
     * Points [v] at [x], [y] (percent) and opens it. Call it once, when the finger lifts: nothing goes out while
     * dragging. [done] isn't called for a place that a newer one replaced before it was sent.
     */
    fun vent(v: Vent, x: Int, y: Int, done: (VhalBridge.Result) -> Unit = {}) =
        press(v, 2, done, ClimateControl.VENTS_CONFIRMED) { VhalBridge.writeVent(v.control, ClimateControl.ventCode(y), ClimateControl.ventCode(x)) }

    /** Closes [v]; [vent] opens it again. */
    fun closeVent(v: Vent, done: (VhalBridge.Result) -> Unit = {}) =
        press(v, 1, done, ClimateControl.VENTS_CONFIRMED) { VhalBridge.writeVent(v.control, null, ClimateControl.VENT_CLOSED) }

    /** Tests and previews: shows [r] and [airbag] whatever the car says, as a build that offers [offers]; null: the car again. */
    internal fun setForPreview(r: Readings?, airbag: Boolean? = null, offers: Offers? = null) {
        defrostAt = Long.MIN_VALUE / 2; defrostTo = null; syncAt = Long.MIN_VALUE / 2; line.clear()
        previewReadings = r?.let { MutableStateFlow(it) }
        previewAirbag = r?.let { MutableStateFlow(airbag) }
        previewOffers = offers
    }
}
