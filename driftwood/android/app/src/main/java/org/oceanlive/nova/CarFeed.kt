package org.oceanlive.nova

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.NovaState

/** Which reader a value on the screens came from, in the "Both" mode ([Source.HEAD_UNIT_OBD]). */
enum class FieldSource { HEAD_UNIT, OBD }

/**
 * Pure: merges the head unit's readings (icc/HeadUnit.kt) and the OBD adapter's (obd/Obd.kt) field by field, so
 * both feed the screens at once. Tested (CarMergerTest).
 *
 * The rules:
 * - Each field comes whole from one reader: a value is never mixed with the other reader's or converted (both
 *   readers already publish the same units: the signal names and units of car/Signals.kt CarKeys, and NovaState).
 * - The head unit wins every field it has while its readings are fresh (speed, gear, ignition, battery %, range,
 *   odometer, the car maker's log values). The adapter fills what the head unit lacks (pack temperature, charging,
 *   and whatever the head unit's last reading left out).
 * - A few fields are better from the adapter, which reads them at the source, and the head unit only fills them
 *   while the adapter has none: the 12 V (the battery management's own reading, where the head unit only has the
 *   audio amplifier's supply) and the pack power (the head unit's is the charge rate it logged, latched until the
 *   next line, never the pack's power; except with its mark, CarKeys.POWER_IS_PACK, from icc/BackgroundCar.kt).
 * - Range and its "estimated" mark, and power and its mark, come together from one reader ([GROUPS]).
 * - The head unit can't tell charging from parked: its "parked" with the adapter's "charging" reads as charging.
 * - A reader's values count while its last reading is fresh ([headUnitFreshMs], [obdFreshMs]; stamped with a clock
 *   that never jumps, see [CarFeed.clock]); a field its last
 *   reading left out is gone at once (the adapter publishes nothing while it isn't reading the car). A field whose
 *   preferred reader went quiet is taken over by the other, and handed back as soon as the preferred one is back.
 * - The head unit can also mark single fields stale while its readings keep coming (the car's log values once its
 *   log reader stopped reading, HeadUnit.logStaleKeys): the adapter takes those over when it has them; when it
 *   doesn't, the head unit's last value stays, as with the car's own data alone.
 */
class CarMerger(
    /** The head unit is polled every 500 ms: 10 s without a reading means it stopped. */
    private val headUnitFreshMs: Long = 10_000L,
    /** An adapter read cycle can take tens of seconds with slow answers (each read has a 4 s timeout). */
    private val obdFreshMs: Long = 60_000L,
) {
    data class Merged(val state: NovaState, val signals: Map<String, Double>, val from: Map<String, FieldSource>)

    private data class Feed(val state: NovaState, val signals: Map<String, Double>, val at: Long, val stale: Set<String> = emptySet())

    private var headUnit: Feed? = null
    private var obd: Feed? = null

    /** [stale]: fields of [signals] the head unit still has but no longer keeps fresh (see the class comment). */
    fun headUnit(state: NovaState, signals: Map<String, Double>, now: Long, stale: Set<String> = emptySet()): Merged {
        headUnit = Feed(state, signals, now, stale)
        return merge(now)
    }

    fun obd(state: NovaState, signals: Map<String, Double>, now: Long): Merged {
        obd = Feed(state, signals, now)
        return merge(now)
    }

    fun reset() { headUnit = null; obd = null }

    /** A negative age (a clock that went back) counts as stale: a reader that stopped must never stay fresh. */
    private fun Feed?.fresh(limit: Long, now: Long): Feed? = this?.takeIf { now - it.at in 0..limit }

    fun merge(now: Long): Merged {
        val hu = headUnit.fresh(headUnitFreshMs, now)
        val ob = obd.fresh(obdFreshMs, now)
        val sig = HashMap<String, Double>()
        val from = HashMap<String, FieldSource>()

        fun feedOf(s: FieldSource) = if (s == FieldSource.HEAD_UNIT) hu else ob
        fun other(s: FieldSource) = if (s == FieldSource.HEAD_UNIT) FieldSource.OBD else FieldSource.HEAD_UNIT
        fun has(s: FieldSource, key: String) = feedOf(s)?.signals?.containsKey(key) == true
        /**
         * The reader [key] comes from: the preferred one if it has it fresh, else the other if it has it fresh, else
         * whichever has it at all (a stale value only when neither has a fresh one), else none.
         */
        fun pick(key: String): FieldSource? {
            val first = if (key in OBD_FIRST) FieldSource.OBD else FieldSource.HEAD_UNIT
            val order = listOf(first, other(first))
            return order.firstOrNull { has(it, key) && key !in feedOf(it)!!.stale } ?: order.firstOrNull { has(it, key) }
        }

        val keys = (hu?.signals?.keys.orEmpty() + ob?.signals?.keys.orEmpty())
        val grouped = GROUPS.flatten().toSet()
        for (key in keys) {
            if (key in grouped) continue
            val s = pick(key) ?: continue
            sig[key] = feedOf(s)!!.signals.getValue(key)
            from[key] = s
        }
        for (group in GROUPS) {
            val s = pick(group.first()) ?: continue
            val f = feedOf(s)!!.signals
            for (k in group) f[k]?.let { sig[k] = it; from[k] = s }
        }
        if (from[CarKeys.DRIVE_STATE] == FieldSource.HEAD_UNIT && sig[CarKeys.DRIVE_STATE] == 0.0 && ob?.signals?.get(CarKeys.DRIVE_STATE) == 2.0) {
            sig[CarKeys.DRIVE_STATE] = 2.0
            from[CarKeys.DRIVE_STATE] = FieldSource.OBD
        }

        // The state: gear, speed and ignition only from the head unit (the adapter has none); the 12 V from the adapter first.
        // The head unit's gear/speed/ignition only while its own link is up (it has speed, gear or the log's gear):
        // its Car API can be bound yet poll nothing, and the screens then use the adapter's words (top bar, Home).
        val base = hu?.state ?: NovaState()
        val vehicle = hu?.state?.takeIf { it.linkUp }?.vehicle
        if (vehicle != null) from[VEHICLE] = FieldSource.HEAD_UNIT
        val obd12 = ob?.state?.status
        val status = obd12 ?: hu?.state?.status
        if (status != null) from[V12] = if (obd12 != null) FieldSource.OBD else FieldSource.HEAD_UNIT
        val state = base.copy(
            linkUp = hu?.state?.linkUp == true || ob?.state?.linkUp == true,
            vehicle = vehicle,
            status = status,
        )
        return Merged(state, sig, from)
    }

    companion object {
        /** Pseudo keys in [Merged.from] for the state's fields: the 12 V, and gear/speed/ignition. */
        const val V12 = "@12v"
        const val VEHICLE = "@vehicle"

        /** Fields the adapter reads at the source: it comes first for these (see the class comment). */
        val OBD_FIRST = setOf(CarKeys.POWER_KW, CarKeys.HV_TEMP)

        /** Fields that only make sense together: each group comes whole from the reader of its first key. */
        val GROUPS = listOf(listOf(CarKeys.RANGE_KM, CarKeys.RANGE_ESTIMATED), listOf(CarKeys.POWER_KW, CarKeys.POWER_IS_PACK))
    }
}

/**
 * Where the head unit and the OBD adapter hand their readings. With one of them chosen, straight to Hub as before;
 * in the "Both" mode ([Source.HEAD_UNIT_OBD], set by CarSource) through [CarMerger], with each field's reader in
 * [from] for the screens' "via OBD" tags.
 */
object CarFeed {
    /**
     * The merge's clock: time since boot, which a time sync never moves (the wall clock can jump back and keep a
     * reader that stopped "fresh", or forward and make both stale at once).
     */
    private fun clock(): Long = android.os.SystemClock.elapsedRealtime()

    @Volatile private var combined = false
    private val merger = CarMerger()

    private val _from = MutableStateFlow<Map<String, FieldSource>>(emptyMap())
    /** Each field's reader in the "Both" mode (CarKeys names, plus [CarMerger.V12] and [CarMerger.VEHICLE]); empty otherwise. */
    val from: StateFlow<Map<String, FieldSource>> = _from.asStateFlow()

    /** The head unit's own last gear/speed (while its link was up) and when, on [clock]; Demo never writes here. */
    @Volatile private var headUnitVehicle: Pair<org.oceanlive.nova.link.Vehicle, Long>? = null

    /** The head unit's last real vehicle reading and its [android.os.SystemClock.elapsedRealtime] time (VhalBridge's Park rule). */
    fun lastHeadUnitVehicle(): Pair<org.oceanlive.nova.link.Vehicle?, Long?> = headUnitVehicle.let { it?.first to it?.second }

    /** Demo on: the real car's gear as the head unit last read it, and when ([clock]). Never shown: see [reverseBehindDemo]. */
    @Volatile private var behindDemo: Pair<org.oceanlive.nova.link.Gear, Long>? = null

    /**
     * Whether the real car is in Reverse while the screens show the Demo car's P: the camera must stay free then too
     * (car/Driving.reversing). The rest of the real reading stays unused with Demo on, its P above all. [now]: tests.
     */
    fun reverseBehindDemo(now: Long? = null): Boolean {
        if (!Demo.on.value) return false
        val (gear, at) = behindDemo ?: return false
        return gear == org.oceanlive.nova.link.Gear.R && (now ?: clock()) - at in 0 until HEAD_UNIT_LOST_MS
    }

    /** The head unit is read twice a second: this long without a reading and its gear is no longer known. */
    const val HEAD_UNIT_LOST_MS = 5_000L

    /** When the head unit's last reading came in ([clock]); null: none, or already forgotten ([expire]). */
    private var headUnitAt: Long? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watch: Job? = null

    /** CarSource: the "Both" mode on or off. Forgets the readings so far either way (a stopped reader's last ones too). */
    fun setCombined(on: Boolean) {
        synchronized(merger) { merger.reset(); combined = on; _from.value = emptyMap(); headUnitAt = null; watch?.cancel(); watch = null }
    }

    /**
     * Forgets the head unit's gear and speed once its readings stopped (its car service died, or its poll hangs): a last
     * "P" left on Hub would keep the car parked for good, for video as well. Unknown counts as not parked. Called once a
     * second while the head unit is a source; its next reading brings everything back.
     */
    internal fun expire(now: Long) {
        synchronized(merger) {
            val at = headUnitAt ?: return
            if (now - at in 0 until HEAD_UNIT_LOST_MS) return
            headUnitAt = null
            if (Demo.on.value) return                    // the screens show the Demo car now
            if (combined) publish(merger.headUnit(NovaState(), emptyMap(), now), NovaState(), emptyMap())
            else Hub.setState(Hub.state.value.copy(linkUp = false, vehicle = null, status = null))
        }
    }

    private fun watchHeadUnit(now: Long) {
        headUnitAt = now
        if (watch == null) watch = scope.launch { while (true) { delay(1_000); runCatching { expire(clock()) } } }
    }

    /** The head unit's reading; [stale]: see [CarMerger.headUnit] (ignored unless merging: alone, it shows all it has). */
    fun headUnit(state: NovaState, signals: Map<String, Double>, now: Long = clock(), stale: Set<String> = emptySet()) {
        if (Demo.on.value) { behindDemo = state.vehicle?.let { it.gear to now }; return }     // read for the camera only
        headUnitVehicle = state.vehicle?.takeIf { state.linkUp }?.let { it to now }
        // Merge and write under one lock: the head unit (main thread) and the adapter (its own thread) never
        // overwrite a newer merge with an older one.
        synchronized(merger) {
            watchHeadUnit(now)
            publish(if (combined) merger.headUnit(state, signals, now, stale) else null, state, signals)
        }
    }

    fun obd(state: NovaState, signals: Map<String, Double>, now: Long = clock()) {
        synchronized(merger) { publish(if (combined) merger.obd(state, signals, now) else null, state, signals) }
    }

    private fun publish(m: CarMerger.Merged?, state: NovaState, signals: Map<String, Double>) {
        if (m == null) { Hub.setState(state); Hub.setSignals(signals); return }
        Hub.setState(m.state)
        Hub.setSignals(m.signals)
        _from.value = m.from
    }

    /** Pure: whether [key] is shown from the adapter in the "Both" mode (the screens' "via OBD" tag). */
    fun viaObd(from: Map<String, FieldSource>, key: String): Boolean = from[key] == FieldSource.OBD
}
