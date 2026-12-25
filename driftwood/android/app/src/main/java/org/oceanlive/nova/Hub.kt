package org.oceanlive.nova

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.link.CanFrame
import org.oceanlive.nova.link.NovaState

/** Shared between NovaService (writes) and the screens (read). */
object Hub {
    private val _state = MutableStateFlow(NovaState())
    val state: StateFlow<NovaState> = _state.asStateFlow()

    /** The last tap frames (cable #28), newest first, for the diagnostics screen. */
    private val _tapLog = MutableStateFlow<List<CanFrame>>(emptyList())
    val tapLog: StateFlow<List<CanFrame>> = _tapLog.asStateFlow()

    /** Decoded car signals by name (car/Signals.kt). */
    private val _signals = MutableStateFlow<Map<String, Double>>(emptyMap())
    val signals: StateFlow<Map<String, Double>> = _signals.asStateFlow()

    /** Whether the app asks for Nova on screen (the supervisor still decides). */
    private val _wantsNova = MutableStateFlow(true)
    val wantsNova: StateFlow<Boolean> = _wantsNova.asStateFlow()
    fun setWantsNova(on: Boolean) {
        _wantsNova.value = on
        command(NovaService.Command.WantsNova(on))
    }

    /** Driver display: whether Nova wants it (a second display is there and Settings allows it). */
    private val _clusterWanted = MutableStateFlow(false)
    val clusterWanted: StateFlow<Boolean> = _clusterWanted.asStateFlow()
    fun setClusterWanted(on: Boolean) { _clusterWanted.value = on }

    /** SystemClock.elapsedRealtime of the driver display's last drawn frame (its heartbeat, NovaService). */
    @Volatile var clusterFrameAt: Long = Long.MIN_VALUE / 2
        private set
    fun clusterFrame(now: Long) { clusterFrameAt = now }
    /** The driver display goes back to the car's own at once (cluster/RoadUse.kt): as if nothing had been drawn for long. */
    fun clusterBack() { clusterFrameAt = Long.MIN_VALUE / 2 }

    /** What the box itself says of the car, also while the screens show the Demo car (NovaService writes it). */
    @Volatile var box: NovaState = NovaState()
        internal set

    /** SuperNova's nRF9151, over its own Nova link (state.nrf, state.bootHello for its bootloader). */
    private val _nrfState = MutableStateFlow(NovaState())
    val nrfState: StateFlow<NovaState> = _nrfState.asStateFlow()
    fun setNrfState(s: NovaState) { _nrfState.value = s }

    /** What the updater is doing, for Settings. */
    private val _updateStatus = MutableStateFlow("Not checked yet")
    val updateStatus: StateFlow<String> = _updateStatus.asStateFlow()
    fun setUpdateStatus(s: String) { _updateStatus.value = s }

    /** Last problem opening the UART, shown in diagnostics. */
    private val _linkError = MutableStateFlow<String?>(null)
    val linkError: StateFlow<String?> = _linkError.asStateFlow()

    fun setState(s: NovaState) { _state.value = s; stateAt = System.currentTimeMillis() }
    /** When [state] was last written (wall clock, ms; 0 = never): a source that goes quiet leaves its last one standing. */
    @Volatile var stateAt = 0L
        private set
    /** When [signals] last changed (wall clock, ms; 0 = never), for readers outside Nova (icc/CarDataProvider.kt). */
    @Volatile var signalsAt = 0L
        private set
    internal fun setSignals(s: Map<String, Double>) { _signals.value = s; signalsAt = if (s.isEmpty()) 0L else System.currentTimeMillis() }
    internal fun setLinkError(e: String?) { _linkError.value = e }
    fun addTap(frames: List<CanFrame>) {
        _tapLog.value = (frames.reversed() + _tapLog.value).take(200)
    }
    fun clearTap() { _tapLog.value = emptyList() }

    /** Commands for the link thread (NovaService). */
    @Volatile internal var sink: ((NovaService.Command) -> Unit)? = null
    fun command(c: NovaService.Command) { sink?.invoke(c) }
}

/** Settings, kept in SharedPreferences. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("nova", Context.MODE_PRIVATE)

    /** The supervisor UART. The Nova system image links its SER0 port here (docs/nova-app.md). */
    var uart: String
        get() = p.getString("uart", DEFAULT_UART) ?: DEFAULT_UART
        set(v) = p.edit().putString("uart", v.trim()).apply()

    /** Demo mode (sample car data): null until chosen, then the box's default is "on without Nova hardware". */
    var demo: Boolean?
        get() = if (p.contains("demo")) p.getBoolean("demo", false) else null
        set(v) = p.edit().apply { if (v == null) remove("demo") else putBoolean("demo", v) }.apply()

    /** Car data on a box without Nova hardware: "demo", "obd", "headunit" or "both" (CarSource.kt); null until chosen. */
    var source: String?
        get() = p.getString("source", null)
        set(v) = p.edit().putString("source", v).apply()

    /** The OBD adapter last connected (remembered so Nova reconnects to it when it comes on screen). */
    var obdAddress: String?
        get() = p.getString("obdAddress", null)
        set(v) = p.edit().putString("obdAddress", v).apply()
    var obdName: String?
        get() = p.getString("obdName", null)
        set(v) = p.edit().putString("obdName", v).apply()

    /** The Ocean's battery for the OBD range estimate: big (One, Extreme, Ultra) or sport. */
    var obdBattery: String
        get() = p.getString("obdBattery", "big") ?: "big"
        set(v) = p.edit().putString("obdBattery", v).apply()

    /** Show Nova when the box starts (otherwise the factory screen stays until asked). */
    var novaAtStart: Boolean
        get() = p.getBoolean("novaAtStart", true)
        set(v) = p.edit().putBoolean("novaAtStart", v).apply()

    /** Install updates from hardware.oceanlive.org by themselves. */
    var autoUpdate: Boolean
        get() = p.getBoolean("autoUpdate", true)
        set(v) = p.edit().putBoolean("autoUpdate", v).apply()

    /** stable, or beta (earlier releases). */
    var channel: String
        get() = p.getString("channel", "stable") ?: "stable"
        set(v) = p.edit().putString("channel", if (v == "beta") "beta" else "stable").apply()

    /** Which Nova this box is: flare, quasar or supernova (set at setup; "" = not set, treated as Flare). */
    var product: String
        get() = p.getString("product", "") ?: ""
        set(v) = p.edit().putString("product", v).apply()

    /** The nRF9151 firmware line on a SuperNova: "", light (existing Nova Light firmware) or nova (new). */

    /** SuperNova: the nRF9151's UART (SMARC SER2). */
    var nrfUart: String
        get() = p.getString("nrfUart", DEFAULT_NRF_UART) ?: DEFAULT_NRF_UART
        set(v) = p.edit().putString("nrfUart", v.trim()).apply()

    /** Show Nova on the driver display (instrument cluster) when there is one. Until chosen: on only with
     *  Nova hardware. Elsewhere a second screen is something else (on the Ocean's ICC, the climate screen). */
    var clusterOn: Boolean
        get() = p.getBoolean("clusterOn", java.io.File(uart).exists())
        set(v) = p.edit().putBoolean("clusterOn", v).apply()

    /** Which display is the driver display: a display id picked in Settings, or -1 for automatic. */
    var clusterDisplay: Int
        get() = p.getInt("clusterDisplay", -1)
        set(v) = p.edit().putInt("clusterDisplay", v).apply()
    /** That display's name and size (cluster/ClusterDisplay.kt): Android may give it another id after a restart. */
    var clusterDisplayIs: String
        get() = p.getString("clusterDisplayIs", "") ?: ""
        set(v) = p.edit().putString("clusterDisplayIs", v).apply()

    /** Driver display units: "mi" or "km" (cluster/Efficiency.kt Units). Until chosen: by the device's country. */
    var units: String
        get() = p.getString("units", null) ?: org.oceanlive.nova.cluster.Units.defaultFor(java.util.Locale.getDefault().country).id
        set(v) = p.edit().putString("units", v).apply()

    /** The driver display's layout (cluster/ClusterLayouts.kt); null until one is picked: the look's own. */
    var clusterLayout: String?
        get() = p.getString("clusterLayout", null)
        set(v) = p.edit().putString("clusterLayout", v).apply()

    /**
     * Driver-display lights the driver switched off (Telltale ids). Mandatory lights are dropped when
     * saving, and ignored when reading even if a tampered file lists them (cluster/Telltales.kt).
     */
    var clusterLightsOff: Set<String>
        get() = p.getStringSet("clusterLightsOff", emptySet()).orEmpty().toSet()
        set(v) = p.edit().putStringSet("clusterLightsOff", org.oceanlive.nova.cluster.Telltales.sanitize(v)).apply()

    /** ICC: Nova's turn-by-turn on the car's own driver display (icc/IccClusterNav.kt). On by default. */
    var iccClusterNav: Boolean
        get() = p.getBoolean("iccClusterNav", true)
        set(v) = p.edit().putBoolean("iccClusterNav", v).apply()

    /** ICC: Nova believes its turn is on the driver display (a Nova that died mid-trip clears it at the next start). */
    var iccClusterNavUp: Boolean
        get() = p.getBoolean("iccClusterNavUp", false)
        set(v) = p.edit().putBoolean("iccClusterNavUp", v).apply()

    /** ICC: when the driver display last failed to take an update (wall clock ms), 0 after it took one again. */
    var iccClusterNavFailAt: Long
        get() = p.getLong("iccClusterNavFailAt", 0L)
        set(v) = p.edit().putLong("iccClusterNavFailAt", v).apply()

    /** ICC car-test switches for the driver display's turn codes (nav/guide/ClusterTurnMap.kt Options). */
    var iccClusterSwapUTurn: Boolean
        get() = p.getBoolean("iccClusterSwapUTurn", false)
        set(v) = p.edit().putBoolean("iccClusterSwapUTurn", v).apply()
    var iccClusterSwapRoundabout: Boolean
        get() = p.getBoolean("iccClusterSwapRoundabout", false)
        set(v) = p.edit().putBoolean("iccClusterSwapRoundabout", v).apply()
    var iccClusterOffRamp: Boolean
        get() = p.getBoolean("iccClusterOffRamp", false)
        set(v) = p.edit().putBoolean("iccClusterOffRamp", v).apply()

    companion object {
        const val DEFAULT_NRF_UART = "/dev/ttyNovaNrf"
        const val DEFAULT_UART = "/dev/ttyNova"
        const val BAUD = 921600
    }
}
