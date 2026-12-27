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
import org.oceanlive.nova.ui.SettingStatus
import org.oceanlive.nova.ui.SettingSwitch
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * Settings, Driving, "Driver warnings": turns the Ocean's warning-only driver aids off through the owner's VHAL bridge
 * — the chimes, lights and haptics the stock launcher's ADAS menu lets the driver switch off. Only warnings ([Warn]);
 * nothing that brakes or steers. Emergency braking (AEB/RAEB), forward-collision mitigation (FACM/BACM), lane-keep and
 * emergency-steer intervention (LKA/ELKA), adaptive cruise (ACC) and auto-park (APA) are NOT here and stay on the
 * stay-off / read-only lists the bridge refuses (VhalBridgeTest). This reverses, for the warning set and on purpose,
 * the "Driftwood never turns these off" stance of icc/FiPilotShortcut.kt and icc/ClimateAutoOnStart.kt.
 *
 * Rules, enforced here and in [VhalBridge.writeWarning] / [VhalBridge.WriteRules.checkWarning]:
 * - The only path that writes these ids ([VhalProps.DRIVER_WARNING]); the generic head-unit path refuses them. Only
 *   0 or 1, only in Park, never in Demo, never on the main thread.
 * - The off value is NOT confirmed on a car yet, so every feature is shown "unconfirmed" and has a per-feature
 *   **swap** ([swapped]): a tester switches the feature off, checks the car, and if it did the opposite flips the
 *   swap so Driftwood sends the other value — no rebuild. Nothing is read back.
 * - Region ([Region]): in [Region.EU] the warnings are left to come back on every drive (the EU's ISA and driver-
 *   attention rules require that, and Driftwood does not fight it): nothing is re-applied at start, though "Apply now"
 *   still works for the current drive. In [Region.PERMANENT] the chosen off states are re-applied once each drive, in
 *   Park, so they stay off. The owner is responsible for what is allowed where they drive.
 * - Stored on this head unit only (SharedPreferences).
 */
object DriverWarnings {
    private const val TAG = "DriverWarnings"
    private const val PREFS = "driver_warnings"
    private const val KEY_MODE = "mode"
    private const val KEY_OFF = "off_"        // off_<key>: the driver wants this warning disabled
    private const val KEY_SWAP = "swap_"      // swap_<key>: send 1 (not 0) as the "off" value
    private const val KEY_SENT = "sent_"      // sent_<key>: its off value went out, so the car may still have it off
    private const val KEY_LAST = "last_result"

    /** The warning-only driver-assist settings. [id] is on the driver-warning allowlist ([VhalProps.DRIVER_WARNING_IDS]). */
    enum class Warn(val key: String, val id: Int, val label: String, val detail: String) {
        ISA("isa", 557844386,
            "Speed-limit warning (ISA)", "The overspeed chime / icon. A warning only; it never slows the car."),
        TSR("tsr", 557846691,
            "Traffic-sign recognition", "Showing detected speed-limit and other signs."),
        TLR("tlr", 557844382,
            "Traffic-light recognition", "The traffic-light alert / display."),
        BSD("bsd", 557844369,
            "Blind-spot warning", "The mirror light / chime for a car in the blind spot. Warning only (no steering)."),
        DOW("dow", 557844389,
            "Door-exit warning", "The alert when opening a door into passing traffic or a cyclist."),
        FCTA("fcta", 557847554,
            "Front cross-traffic alert", "The warning for traffic crossing ahead. Alert only."),
        DCAA("dcaa", 557846674,
            "Driver attention warning", "The drowsiness / take-a-break alert. A warning only — the most useful to keep; EU cars require it."),
        HAPTIC("haptic", 557847343,
            "Steering-wheel vibration", "Whether warnings buzz the wheel. Off keeps the chimes, drops the haptic.");
    }

    enum class Region(val id: String) {
        /** Leave warnings to re-enable every drive (EU / where the law requires it). */
        EU("eu"),
        /** Keep the chosen warnings off, re-applied each drive. */
        PERMANENT("permanent"),
    }

    // ---- pure logic (unit-tested) ----

    /** Pure: the value sent to turn a feature off (0 by default; 1 when the owner swapped it after testing). */
    fun offValue(swap: Boolean): Int = if (swap) 1 else 0

    /** Pure: the value that would turn it back on (the other of 0/1). */
    fun onValue(swap: Boolean): Int = if (swap) 0 else 1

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
        Region.entries.firstOrNull { it.id == prefs(c).getString(KEY_MODE, Region.EU.id) } ?: Region.EU
    fun setMode(c: Context, r: Region) = prefs(c).edit().putString(KEY_MODE, r.id).apply()

    fun isOff(c: Context, w: Warn): Boolean = prefs(c).getBoolean(KEY_OFF + w.key, false)
    fun setOff(c: Context, w: Warn, off: Boolean) = prefs(c).edit().putBoolean(KEY_OFF + w.key, off).apply()

    fun swapped(c: Context, w: Warn): Boolean = prefs(c).getBoolean(KEY_SWAP + w.key, false)
    fun setSwap(c: Context, w: Warn, swap: Boolean) = prefs(c).edit().putBoolean(KEY_SWAP + w.key, swap).apply()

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
        if (!applying.compareAndSet(false, true)) return Report(emptyList(), "Already applying")
        try {
            if (!VhalBridge.available()) return Report(emptyList(), "The car's VHAL bridge isn't reachable")
            val items = targets.map { (w, off) ->
                val v = if (off) offValue(swapped(c, w)) else onValue(swapped(c, w))
                // remembered before it goes out: an answer that got lost may still have switched it off
                if (off) prefs(c).edit().putBoolean(KEY_SENT + w.key, true).apply()
                val r = VhalBridge.writeWarning(w.id, v)
                if (!off && r.isOk) prefs(c).edit().putBoolean(KEY_SENT + w.key, false).apply()
                Item(w, r.isOk, if (r is VhalBridge.Result.Err) r.message else "sent $v", off)
            }
            val line = stamp() + ": " + Report(items).summary + " ($why)"
            prefs(c).edit().putString(KEY_LAST, line).apply()
            _status.value = line
            log(line)
            return Report(items)
        } finally {
            applying.set(false)
        }
    }

    private fun stamp() = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date())

    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    /** Settings "Apply now": run the sends on a background thread (the bridge refuses the main thread). */
    fun applyNowAsync(c: Context) {
        val app = c.applicationContext
        Thread({ runCatching { applyNow(app, "Apply now") } }, "DriverWarnings-apply").apply { isDaemon = true; start() }
    }

    // ---- the per-drive re-assert watcher ----

    const val POLL_MS = 3_000L
    private const val IDLE_MS = 15_000L
    /** How many polls after the car becomes ready to keep trying to re-apply until it is in Park. */
    const val REASSERT_WINDOW = 40        // ~2 minutes at POLL_MS

    @Volatile private var watcher: Thread? = null
    @Volatile private var wasReady = false
    @Volatile private var pending = 0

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
        if (mode(c) != Region.PERMANENT || (toDisable(c).isEmpty() && toEnable(c).isEmpty())) { wasReady = false; pending = 0; return IDLE_MS }
        val v = org.oceanlive.nova.Hub.state.value.vehicle
        val nowReady = ready(v)
        if (reassertOnEdge(Region.PERMANENT, wasReady, nowReady)) { pending = REASSERT_WINDOW; log("car ready: will re-apply off states in Park") }
        wasReady = nowReady
        if (pending <= 0) return POLL_MS
        if (!nowReady) { pending = 0; return POLL_MS }
        if (demo() || !Driving.parked(v) || !VhalBridge.available()) { pending--; return POLL_MS }
        pending = 0
        applyNow(c, "car start, in Park")
        return POLL_MS
    }

    /** Test seam: reset the watcher edge state. */
    internal fun resetForTest() { wasReady = false; pending = 0 }
}

/**
 * Settings, Driving, "Driver warnings": the region switch, then one row per warning. Shown on the Ocean's ICC only
 * (SettingsSections.ICC_ONLY). Reached at the top of the Driving page in the Stock look (ui/StockFirst.kt, WARN).
 * Changes take effect at the next "Apply now" or, in Permanent mode, the next drive.
 */
@Composable
fun DriverWarningsSettings() {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(DriverWarnings.mode(context)) }
    val status by DriverWarnings.status.collectAsState()
    var tick by remember { mutableIntStateOf(0) }   // redraw after per-feature changes

    Text(
        "Turns off the Ocean's warning-only driver aids — the chimes, lights and haptics the stock ADAS menu lets you " +
            "switch off. Warnings only: emergency braking, forward-collision, lane-keep/steering and adaptive cruise " +
            "are never touched. Sent only in Park.",
        color = NovaColors.Muted, fontSize = 15.sp,
    )
    Text(
        "The off value isn't confirmed on a car yet. Turn one off, then check it on the car: if it did the opposite, " +
            "flip \"Swap\" for that row and try again. Nothing is read back.",
        color = NovaColors.Muted, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp),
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
                "them off again at start. Whether the car brings them back by itself isn't confirmed yet."
        else
            "Driftwood re-applies your off choices once each drive, in Park, so they stay off. You're responsible for " +
                "what's allowed where you drive.",
        color = NovaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp),
    )

    tick.let {
        DriverWarnings.Warn.entries.forEach { w ->
            val off = DriverWarnings.isOff(context, w)
            val swap = DriverWarnings.swapped(context, w)
            val back = remember(tick, status) { w in DriverWarnings.toEnable(context) }
            // the switch turns the warning off, so its name says so
            SettingSwitch("Turn off: ${w.label}", w.detail + " Unconfirmed.", off, { DriverWarnings.setOff(context, w, it); tick++ },
                Modifier.padding(top = 14.dp), line = "Not confirmed in a car yet")
            if (off || back) {
                val sends = if (off) DriverWarnings.offValue(swap) else DriverWarnings.onValue(swap)
                SettingStatus(if (off) "Sends $sends to turn off" else "Tap Apply now to turn it back on (sends $sends)", Modifier.padding(top = 4.dp))
                SettingSwitch("Swap: ${w.label}", "Only if it did the opposite.", swap, { DriverWarnings.setSwap(context, w, it); tick++ }, line = "Only if it did the opposite")
            }
        }
    }

    OutlinedButton(onClick = { DriverWarnings.applyNowAsync(context) }, modifier = Modifier.padding(top = 14.dp)) {
        Text("Apply now (Park only)")
    }
    (status ?: DriverWarnings.savedResult(context))?.let {
        Text(it, color = NovaColors.Muted, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
    }
}
