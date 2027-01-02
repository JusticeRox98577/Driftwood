package org.oceanlive.nova.car

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.oceanlive.nova.Hub
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.obd.Mode
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.obd.ObdState
import org.oceanlive.nova.obd.ObdStatus

/** What the 12 V card shows. */
data class V12UiState(
    val verdict: V12Verdict = V12Verdict(V12Health.Unknown),
    /** The latest reading of any kind (e.g. 14.2 V charging), and when. */
    val lastVolts: Double? = null,
    val lastKind: V12Kind? = null,
    val lastAt: Long? = null,
    val lastSource: String? = null,
    /** Resting points over the last 30 days, oldest first, for the sparkline. */
    val spark: List<V12Point> = emptyList(),
)

/**
 * 12 V battery guard, the running part. Reads what the car already gives Nova (never asks the car for more,
 * never transmits): the OBD snapshot's 12 V (BMS 2130, else VCU EFF9, else the adapter's ATRV, all chosen in
 * Obd), else Hub's status 12 V (Nova hardware's supervisor, or the ICC amplifier's reading from HeadUnit).
 * Works on Dispatchers.Default, a cheap sample every 1-5 s; writes its small file only when a point is added.
 *
 * Integrator: call [start] once (Application / NovaService / MainActivity onCreate), show [state] with
 * Battery12VCard, and show [alert] as a toast or card, then call [acknowledgeAlert].
 */
object Battery12VGuard {
    const val PREFS = "battery12v"
    const val K_POINTS = "points"
    private const val K_CHARGING_AT = "chargingAt"
    private const val K_ALERT_HEALTH = "alertHealth"
    private const val K_ALERT_AT = "alertAt"
    private const val SAVE_CHARGING_EVERY_MS = 10 * 60_000L
    /** A source's value older than this is not a reading. */
    const val FRESH_MS = 15_000L

    private val _state = MutableStateFlow(V12UiState())
    val state: StateFlow<V12UiState> = _state.asStateFlow()

    private val _alert = MutableStateFlow<V12Alert?>(null)
    /** A heads-up to show once (toast or card); null when there's none. Call [acknowledgeAlert] once shown. */
    val alert: StateFlow<V12Alert?> = _alert.asStateFlow()

    /** The points as saved, oldest first, for a reader outside the card (icc/HistoryProvider.kt); empty when there are none. */
    fun saved(context: Context): List<V12Point> = runCatching {
        V12Store.prune(V12Store.decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_POINTS, null)), System.currentTimeMillis())
    }.getOrDefault(emptyList())

    @Volatile private var job: Job? = null
    private lateinit var prefs: SharedPreferences
    private var points: List<V12Point> = emptyList()
    private lateinit var tracker: V12Tracker
    private var savedChargingAt = 0L

    fun start(context: Context) {
        if (job != null) return
        val app = context.applicationContext
        job = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now0 = System.currentTimeMillis()
            points = V12Store.prune(V12Store.decode(prefs.getString(K_POINTS, null)), now0)
            savedChargingAt = prefs.getLong(K_CHARGING_AT, 0L)
            tracker = V12Tracker(savedChargingAt.takeIf { it in 1..now0 })   // one from the future (a clock set back since) says nothing
            var source = org.oceanlive.nova.CarSource.current.value
            regrade(now0, null)
            try {
                while (isActive) {
                    val now = System.currentTimeMillis()
                    val src = org.oceanlive.nova.CarSource.current.value
                    if (src != source) {
                        // another meter from here on: the wake measured so far ends, and isn't mixed with the new one
                        source = src
                        tracker.flush()?.let { addPoint(it, now) }
                        tracker = V12Tracker(tracker.lastChargingAt)
                    }
                    // the Demo car's 12 V is made up: never in the battery's history
                    if (src != org.oceanlive.nova.Source.DEMO && !org.oceanlive.nova.Demo.on.value)
                        pick(Obd.state.value, Hub.state.value, Hub.signalsAt, now, Hub.stateAt)?.let { step(it) }
                    delay(if (tracker.windowOpen) 1_000 else 5_000)
                }
            } finally {
                // on [stop]: keep a wake that was still being measured, on this loop's own thread (no race with feed)
                tracker.flush()?.let { addPoint(it, System.currentTimeMillis()) }
            }
        }
    }

    /** Stops sampling, keeping a wake that was still being measured. */
    fun stop() {
        job?.cancel(); job = null   // the loop flushes the open wake as it ends
    }

    fun acknowledgeAlert() { _alert.value = null }

    /**
     * Pure: the reading to use now, best source first, or null when none is fresh. OBD while live (its 12 V is
     * BMS 2130, else VCU EFF9, else ATRV); else Hub's status 12 V while Hub is fresh, or while Nova hardware
     * reports the car asleep or booting (its supervisor keeps reading then). Hub is fresh when its signals or its state
     * ([hubStateAt]) are: the Nova link brings the 12 V with every status, also while no car signal is decoded.
     */
    fun pick(obd: ObdState, hub: NovaState, hubSignalsAt: Long, now: Long, hubStateAt: Long = 0L): V12Input? {
        val s = obd.snapshot
        if (obd.status == ObdStatus.Live && s.aux12v != null && now - obd.lastUpdate in 0..FRESH_MS) {
            val speed = s.speedKmh ?: if (obd.mode == Mode.Driving) 10.0 else 0.0
            return V12Input(now, s.aux12v, speed, asleep = false, source = "OBD")
        }
        val st = hub.status ?: return null
        if (st.v12mV <= 0) return null
        val sleepy = hub.linkUp && (st.power == PowerState.SLEEP || st.power == PowerState.BOOT)
        if (!sleepy && now - hubSignalsAt !in 0..FRESH_MS && now - hubStateAt !in 0..FRESH_MS) return null
        return V12Input(now, st.v12mV / 1000.0, hub.vehicle?.speedKmh ?: 0.0,
            asleep = hub.linkUp && st.power == PowerState.SLEEP, source = "car")
    }

    /** Pure: a reading after [last] is published though nothing changed: every 30 s, and at once when the clock was set back. */
    internal fun due(last: Long?, now: Long): Boolean = last == null || now - last !in 0 until 30_000

    private fun step(r: V12Input) {
        val s = tracker.feed(r)
        for (p in s.points) addPoint(p, r.time)
        val charging = tracker.lastChargingAt
        if (charging != null && (charging - savedChargingAt >= SAVE_CHARGING_EVERY_MS || charging < savedChargingAt)) {
            savedChargingAt = charging
            prefs.edit().putLong(K_CHARGING_AT, charging).apply()
        }
        val cur = _state.value
        val voltsChanged = cur.lastVolts == null || kotlin.math.abs(cur.lastVolts - r.volts) >= 0.05
        val stale = due(cur.lastAt, r.time)
        // Republish only on a visible change, so the card doesn't recompose every sample.
        if (s.points.isEmpty() && !voltsChanged && cur.lastKind == s.kind && !stale) return
        _state.value = cur.copy(lastVolts = r.volts.round2(), lastKind = s.kind, lastAt = r.time, lastSource = r.source)
    }

    private fun addPoint(p: V12Point, now: Long) {
        points = V12Store.add(points, p, now)
        prefs.edit().putString(K_POINTS, V12Store.encode(points)).apply()
        regrade(now, p)
    }

    private fun regrade(now: Long, added: V12Point?) {
        val v = V12Grade.grade(points, now)
        _state.value = _state.value.copy(verdict = v, spark = V12Store.spark(points, now))
        if (added == null) return   // alert only on fresh evidence, not at every start
        val last = prefs.getString(K_ALERT_HEALTH, null)?.let { n -> V12Health.entries.firstOrNull { it.name == n } }
        val lastAt = prefs.getLong(K_ALERT_AT, 0L).takeIf { it > 0 }
        if (V12Alerts.shouldAlert(v.health, last, lastAt, now)) {
            _alert.value = V12Alerts.alertFor(v, now)
            prefs.edit().putString(K_ALERT_HEALTH, v.health.name).putLong(K_ALERT_AT, now).apply()
        } else if (last != null && V12Store.recovered(v, lastAt, now)) {
            // recovered with margin (not just back over the line on a warm day): alert afresh next time
            prefs.edit().remove(K_ALERT_HEALTH).remove(K_ALERT_AT).apply()
        }
    }
}
