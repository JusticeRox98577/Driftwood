package org.oceanlive.nova.icc

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.ui.NovaColors
import org.oceanlive.nova.ui.SettingSwitch
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * Settings, Driving, "Driver warnings": turns the Ocean's warning-only driver aids off through the vehicle-data bridge, the ones
 * the car's own settings let the driver switch off. Only what beeps, lights up or shows a message ([Warn]); nothing that brakes
 * or steers. Front cross-traffic is not among them: its setting also holds that aid's braking.
 *
 * - The only path that writes these ids ([VhalProps.DRIVER_WARNING]); the generic head-unit path refuses them. [OFF] or [ON]
 *   only, in Park only, never in Demo, never on the main thread ([VhalBridge.WriteRules.checkWarning]).
 * - [OFF] is off for all of them, [ON] the warning that is only shown.
 * - A switch sends at once, in Park. The car may bring a warning back at its next start, and the car's own launcher, where it is
 *   still there, sends its own choice then: so the choices go out again at every start, twice ([AGAIN_POLLS] apart).
 * - Region ([Region]): in [Region.EU] nothing is sent again at a start: the EU's rules want these warnings back on every drive.
 *   Without a choice it goes by the car's time zone ([regionFor]). The owner is responsible for what is allowed where they drive.
 * - What the car itself says of each afterwards ([Warn.status]) is shown and logged.
 */
object DriverWarnings {
    private const val TAG = "DriverWarnings"
    private const val PREFS = "driver_warnings"
    private const val KEY_MODE = "mode"
    private const val KEY_OFF = "off_"        // off_<key>: the driver wants this warning disabled
    private const val KEY_SENT = "sent_"      // sent_<key>: its off value went out, so the car may still have it off
    private const val KEY_LAST = "last_result"
    internal const val BUSY = "Already applying"

    /** The warning-only driver-assist settings. [id] is on the driver-warning allowlist ([VhalProps.DRIVER_WARNING_IDS]). */
    enum class Warn(val key: String, val id: Int, val label: String, val detail: String, val status: String) {
        ISA("isa", 557844386, "Speed-limit warning (ISA)", "The chime and sign when you are over the limit, and the car's own slowing to the limit if you had that on.", "FISKER_BUS2_ADAS_ISASTS"),
        TLR("tlr", 557844382, "Traffic-light warning", "The traffic-light alert.", "FISKER_BUS2_ADAS_STS_TLR"),
        BSD("bsd", 557844369, "Blind-spot warning", "The light and chime for a car in the blind spot.", "FISKER_BUS2_ADAS_BSDSTS"),
        DOW("dow", 557844389, "Door-exit warning", "The alert when you open a door into passing traffic.", "FISKER_BUS2_ADAS_DOW_STS"),
        DCAA("dcaa", 557846674, "Driver attention warning", "The drowsiness and take-a-break alert. The most useful one to keep.", "FISKER_BUS2_ADAS_DCAASTS");
    }

    const val OFF = 0
    const val ON = 1

    /** Switches that were here before and turned off more than a warning, or nothing known: whoever used one is told. */
    private val GONE = listOf("fcta")

    enum class Region(val id: String) {
        /** Leave warnings to re-enable every drive (EU / where the law requires it). */
        EU("eu"),
        /** Keep the chosen warnings off, re-applied each drive. */
        PERMANENT("permanent"),
    }

    // ---- pure logic (unit-tested) ----

    /** Pure: the region without a choice, by the car's time zone: outside the Americas the warnings come back. */
    fun regionFor(zone: String): Region = if (zone.startsWith("America/") || zone.startsWith("US/") || zone == "Pacific/Honolulu") Region.PERMANENT else Region.EU

    /**
     * Pure: whether to re-apply the off states now. Only in [Region.PERMANENT], and only on the rising edge of the
     * car becoming ready ([wasReady] false, [nowReady] true): once per drive, never in a steady state.
     */
    fun reassertOnEdge(mode: Region, wasReady: Boolean, nowReady: Boolean): Boolean =
        mode == Region.PERMANENT && !wasReady && nowReady

    /** Pure: the car is ready for a drive (a reading, ignition on). */
    fun ready(v: Vehicle?): Boolean = v != null && v.ignition

    // ---- prefs ----

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(c: Context): Region =
        Region.entries.firstOrNull { it.id == prefs(c).getString(KEY_MODE, null) } ?: regionFor(java.util.TimeZone.getDefault().id)
    fun setMode(c: Context, r: Region) = prefs(c).edit().putString(KEY_MODE, r.id).apply()

    fun isOff(c: Context, w: Warn): Boolean = prefs(c).getBoolean(KEY_OFF + w.key, false)
    fun setOff(c: Context, w: Warn, off: Boolean) = prefs(c).edit().putBoolean(KEY_OFF + w.key, off).apply()

    /** Front cross-traffic was sent something by the version that had it, off or back on: its braking may be off since. */
    fun crossTrafficLeftOff(c: Context): Boolean = GONE.any { prefs(c).contains(KEY_SENT + it) }

    /** The features the driver has asked to turn off. */
    fun toDisable(c: Context): List<Warn> = Warn.entries.filter { isOff(c, it) }

    private fun sentOff(c: Context, w: Warn): Boolean = prefs(c).getBoolean(KEY_SENT + w.key, false)

    /** Turned off in the car by Driftwood, and wanted again: the on value has to go out, or the warning would stay off. */
    fun toEnable(c: Context): List<Warn> = Warn.entries.filter { comesBack(isOff(c, it), sentOff(c, it)) }

    /** Pure: see [toEnable]. */
    fun comesBack(wantedOff: Boolean, sentOff: Boolean): Boolean = !wantedOff && sentOff

    fun savedResult(c: Context): String? = prefs(c).getString(KEY_LAST, null)

    // ---- applying (off the main thread) ----

    private fun demo(): Boolean = runCatching { org.oceanlive.nova.Demo.on.value }.getOrDefault(false)

    private fun log(m: String) {
        runCatching { Log.i(TAG, m) }
        runCatching { DriveLog.add("Driver warnings: $m") }
    }

    data class Item(val warn: Warn, val ok: Boolean, val detail: String, val off: Boolean = true)
    data class Report(val items: List<Item>, val refused: String? = null) {
        val summary: String get() = refused ?: items.joinToString(" · ") {
            "${it.warn.label}: ${if (it.ok) (if (it.off) "off sent" else "on sent") else it.detail}"
        }.ifEmpty { "nothing to send" }
    }

    private val applying = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Sends the off value for every feature the driver chose, and the on value for every one wanted again ([toEnable]), through [VhalBridge.writeWarning] (Park only, never Demo,
     * never the main thread). One that the bridge refuses (not in Park, no bridge) is reported, not retried here. Must
     * be called off the main thread.
     */
    fun applyNow(c: Context, why: String): Report {
        if (demo()) return Report(emptyList(), "Not in Demo: there's no real car")
        val targets = toDisable(c).map { it to true } + toEnable(c).map { it to false }
        if (targets.isEmpty()) return Report(emptyList())
        if (!applying.compareAndSet(false, true)) return Report(emptyList(), BUSY)
        try {
            if (!VhalBridge.available()) return Report(emptyList(), "The car's VHAL bridge isn't reachable")
            val items = targets.map { (w, off) ->
                val v = if (off) OFF else ON
                // remembered before it goes out: an answer that got lost may still have switched it off
                if (off) prefs(c).edit().putBoolean(KEY_SENT + w.key, true).apply()
                val r = VhalBridge.writeWarning(w.id, v)
                if (!off && r.isOk) prefs(c).edit().putBoolean(KEY_SENT + w.key, false).apply()
                Item(w, r.isOk, if (r is VhalBridge.Result.Err) r.message else "sent $v", off)
            }
            runCatching { Thread.sleep(SETTLE_MS) }
            val says = targets.mapNotNull { (w, _) -> (VhalBridge.read(w.status) as? VhalBridge.Result.Ok)?.value?.trim()?.let { "${w.key} $it" } }
            val line = stamp() + ": " + Report(items).summary + (if (says.isEmpty()) "" else " · the car says: ${says.joinToString()}") + " ($why)"
            prefs(c).edit().putString(KEY_LAST, line).apply()
            _status.value = line
            log(line)
            return Report(items)
        } finally {
            applying.set(false)
        }
    }

    /** Switches flipped and not sent yet. */
    private val asked = java.util.concurrent.atomic.AtomicInteger(0)

    /** Waits for a sending that is under way, so a switch flipped meanwhile still goes out; several flipped at once go in one. */
    internal fun sendAsked(asked: java.util.concurrent.atomic.AtomicInteger, busy: () -> Boolean, wait: () -> Unit, send: () -> Report) {
        while (asked.get() > 0) {
            if (busy()) { wait(); continue }
            val n = asked.getAndSet(0)
            if (n > 0 && send().refused == BUSY) { asked.addAndGet(n); wait() }
        }
    }

    private fun stamp() = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date())

    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    /** Settings "Apply now": run the sends on a background thread (the bridge refuses the main thread). */
    fun applyNowAsync(c: Context) {
        val app = c.applicationContext
        asked.incrementAndGet()
        Thread({ runCatching { sendAsked(asked, applying::get, { Thread.sleep(200) }) { applyNow(app, "Apply now") } } }, "DriverWarnings-apply").apply { isDaemon = true; start() }
    }

    // ---- the per-drive re-assert watcher ----

    const val POLL_MS = 3_000L
    /** How long the car gets before its own word is read. */
    private const val SETTLE_MS = 1_500L
    /** The second time after a start comes this many looks after the first: the car's own launcher may have sent its choice between them. */
    const val AGAIN_POLLS = 8
    private const val IDLE_MS = 15_000L
    /** How many polls after the car becomes ready to keep trying to re-apply until it is in Park. */
    const val REASSERT_WINDOW = 40        // ~2 minutes at POLL_MS

    @Volatile private var watcher: Thread? = null
    @Volatile private var wasReady = false
    @Volatile private var pending = 0
    @Volatile private var again = 0

    /** Starts the re-assert watcher once per process (ICC only). It writes only in [Region.PERMANENT]. */
    fun start(c: Context) {
        val app = c.applicationContext
        synchronized(this) {
            if (watcher != null) return
            watcher = Thread({ loop(app) }, "DriverWarnings").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        }
    }

    private fun loop(c: Context) {
        while (true) {
            val wait = runCatching { once(c) }.getOrDefault(IDLE_MS)
            try { Thread.sleep(wait) } catch (e: InterruptedException) { return }
        }
    }

    private fun once(c: Context): Long {
        if (mode(c) != Region.PERMANENT || (toDisable(c).isEmpty() && toEnable(c).isEmpty())) { wasReady = false; pending = 0; again = 0; return IDLE_MS }
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        val nowReady = ready(v)
        if (reassertOnEdge(Region.PERMANENT, wasReady, nowReady)) { pending = REASSERT_WINDOW; log("car ready: will re-apply off states in Park") }
        wasReady = nowReady
        if (!nowReady) { pending = 0; again = 0; return POLL_MS }
        if (again > 0 && --again == 0) pending = 1
        if (pending <= 0) return POLL_MS
        if (demo() || !Driving.parked(v) || !VhalBridge.available()) { pending--; return POLL_MS }
        val first = pending > 1 || again > 0
        pending = 0
        applyNow(c, "car start, in Park")
        if (first) again = AGAIN_POLLS
        return POLL_MS
    }

    /** Test seam: reset the watcher edge state. */
    internal fun resetForTest() { wasReady = false; pending = 0; again = 0 }
}

/**
 * Settings, Driving, "Driver warnings": the region switch, then one row per warning. Shown on the Ocean's ICC only
 * (SettingsSections.ICC_ONLY). Reached at the top of the Driving page in the Stock look (ui/StockFirst.kt, WARN).
 */
@Composable
fun DriverWarningsSettings() {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(DriverWarnings.mode(context)) }
    val status by DriverWarnings.status.collectAsState()
    var tick by remember { mutableIntStateOf(0) }   // redraw after per-feature changes

    if (remember { DriverWarnings.crossTrafficLeftOff(context) }) Text(
        "You turned off \"Front cross-traffic alert\" here in an earlier version. That setting also holds the braking for crossing traffic, so it may be off now. " +
            "Don't count on it. Driftwood no longer offers that switch.",
        color = NovaColors.Warn, fontSize = 16.sp, modifier = Modifier.padding(bottom = 12.dp),
    )
    Text(
        "Turns off warnings that only beep, light up or show a message. Emergency braking, lane keeping, cruise and cross-traffic " +
            "are never touched. A switch works in Park.",
        color = NovaColors.Muted, fontSize = 15.sp,
    )

    // Region: re-enable each drive (EU) vs keep off permanently.
    Text("When the car restarts", fontSize = 18.sp, modifier = Modifier.padding(top = 14.dp))
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        val options = listOf(
            DriverWarnings.Region.EU to "Let them turn back on (EU)",
            DriverWarnings.Region.PERMANENT to "Keep them off",
        )
        options.forEach { (r, label) ->
            val on = mode == r
            if (on) Button(onClick = {}, Modifier.weight(1f).height(52.dp)) { Text(label, fontSize = 15.sp) }
            else OutlinedButton(onClick = { mode = r; DriverWarnings.setMode(context, r) }, Modifier.weight(1f).height(52.dp)) { Text(label, fontSize = 15.sp) }
        }
    }
    Text(
        if (mode == DriverWarnings.Region.EU)
            "The EU's speed-assist and driver-attention rules want these warnings back on every drive. Driftwood doesn't turn " +
                "them off again at a start."
        else
            "Driftwood turns your choices off again at every start, while the car is still in Park. You're responsible for " +
                "what's allowed where you drive.",
        color = NovaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp),
    )

    tick.let {
        DriverWarnings.Warn.entries.forEach { w ->
            val off = DriverWarnings.isOff(context, w)
            // the switch turns the warning off, so its name says so
            SettingSwitch("Turn off: ${w.label}", w.detail, off, { DriverWarnings.setOff(context, w, it); tick++; DriverWarnings.applyNowAsync(context) },
                Modifier.padding(top = 14.dp), line = w.detail)
        }
    }

    OutlinedButton(onClick = { DriverWarnings.applyNowAsync(context) }, modifier = Modifier.padding(top = 14.dp)) {
        Text("Send again (Park only)")
    }
    (status ?: DriverWarnings.savedResult(context))?.let {
        Text(it, color = NovaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
    }
}
