// Ported from Fisker-Ocean-Apps: android/app/src/main/java/com/justicemw/oceanlive/car/Car.kt (at 3a41b91), the
// connection and polling parts only: autoConnect, scan, connect/connectSaved, the moved-adapter search,
// runSession, rest, poll, read. Keep them in sync, above all the sleep rules (SleepPolicy, IdleTimer, the
// three-misses rule).
// Changed on purpose from Ocean Live: Driftwood reconnects to the saved adapter by itself while the car is awake
// (ReconnectPolicy: 2 s, 5 s, 15 s, 30 s, then every minute, never giving up while the car is awake), and starts again
// when the car or head unit wakes, Driftwood comes on screen or Bluetooth is turned on. Ocean Live tried once and then
// waited for the driver, which in a car meant connecting the adapter by hand, in Park, every drive.
// Left out on purpose: clearing codes, restarting modules, fault scans and version reads (Nova is
// read-only), 12 V watch mode while the car sleeps, history, alerts, ABRP, the widget and the watch.
// Changes here: plain-text messages; readings go to Hub (through ObdMapping and CarFeed) while the OBD source, or the
// ICC's "Both" (head unit + adapter, merged in CarFeed), is chosen;
// "in the foreground" is the launcher being on screen (MainActivity onStart/onStop); there is no Android
// Auto screen, so carScreen only means "in gear" (from the head unit, in "Both"); NovaService keeps the process
// alive instead of OceanService.
package org.oceanlive.nova.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.link.NovaState

enum class ObdStatus { Idle, Scanning, Connecting, Live, Reconnecting, Error }

data class ObdState(
    val status: ObdStatus = ObdStatus.Idle,
    /** Why it stopped or failed, in words for the driver. */
    val message: String? = null,
    /**
     * Stopped so the car can sleep (asleep, or parked with Nova in the background). Reconnects by itself when the car or
     * head unit wakes, Driftwood comes back on screen or Bluetooth is turned on.
     */
    val resting: Boolean = false,
    val adapterName: String? = null,
    val adapterAddress: String? = null,
    val snapshot: Snapshot = Snapshot(),
    val mode: Mode = Mode.Parked,
    val lastUpdate: Long = 0,
    /** The saved adapter seen nearby at a new Bluetooth address: offered, never used by itself. */
    val movedAdapter: FoundAdapter? = null,
    /** The Bluetooth permissions are missing (asked for in Settings). */
    val needsPermission: Boolean = false,
    /** Bluetooth is switched off on the box. */
    val bluetoothOff: Boolean = false,
    /** The last battery % this adapter's car gave, when (elapsed realtime), and whether it was driving: for [recentSoc]. */
    val lastSoc: Double? = null,
    val lastSocAt: Long = 0,
    val lastSocDriving: Boolean = false,
) {
    /**
     * Pure: the battery % for planning a trip: the live one, else the last one read. The readings end with the session
     * (the adapter lets go so the car can sleep), but a parked car's battery is still what it was, and a guess is worse.
     * [now] is the elapsed realtime. Never for the screens or Hub: those show live values only.
     */
    fun recentSoc(now: Long): Double? = snapshot.soc
        ?: lastSoc?.takeIf { now - lastSocAt in 0..(if (lastSocDriving) SOC_KEEP_DRIVING_MS else SOC_KEEP_PARKED_MS) }

    companion object {
        const val SOC_KEEP_PARKED_MS = 12 * 60 * 60_000L
        const val SOC_KEEP_DRIVING_MS = 10 * 60_000L
    }
}

/**
 * Car data from a Bluetooth LE OBD adapter (vLinker and the like) on a box without Nova hardware.
 * Read-only: only ReadDataByIdentifier requests and adapter settings ever reach the transport (ReadOnly).
 * There is deliberately no function here that clears, restarts, writes or sends a raw frame.
 */
@SuppressLint("StaticFieldLeak", "MissingPermission") // application context only; permissions checked first
object Obd {
    private lateinit var app: Context
    private lateinit var transport: ElmTransport
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var wantConnected = false
    private var userStopped = false
    private var selectedEcu: Ecu? = null
    private val tracker = Tracker()
    private val idleTimer = IdleTimer()
    private var reconnects = 0
    private var inForeground = false

    /** Adapters the running search has seen, by address in the order they turned up; shown at most twice a second. */
    private val scanSeen = LinkedHashMap<String, FoundAdapter>()
    private var scanJob: Job? = null

    /** Commands in a row the adapter left without its prompt (it hangs or is gone; a sleeping car still gets "NO DATA"). */
    private var timeouts = 0

    /** While true (the OBD source, or the ICC's "Both", is chosen and there is no Nova hardware) readings go to Hub. */
    @Volatile private var active = false

    /** When the car last answered a read (elapsed realtime), for [carAwake] off the ICC. */
    private var lastAnswerAt: Long? = null

    /** Bumped by a wake (or sleep) event: cuts short a wait between automatic tries so it is decided again at once. */
    private val kick = MutableStateFlow(0)

    /** In the ICC's "Both" mode (the head unit reads the car anyway, the adapter only adds to it). */
    private val alongsideHeadUnit: Boolean get() = org.oceanlive.nova.CarSource.current.value == org.oceanlive.nova.Source.HEAD_UNIT_OBD

    private val _state = MutableStateFlow(ObdState())
    val state: StateFlow<ObdState> = _state.asStateFlow()

    /** The battery % now, or the last one read a while ago (ObdState.recentSoc). */
    fun recentSoc(): Double? = _state.value.recentSoc(android.os.SystemClock.elapsedRealtime())

    private val _found = MutableStateFlow<List<FoundAdapter>>(emptyList())
    val found: StateFlow<List<FoundAdapter>> = _found.asStateFlow()

    val initialized: Boolean get() = ::app.isInitialized
    val bluetoothOn: Boolean get() = initialized && transport.bluetoothOn

    fun init(context: Context) {
        if (initialized) return
        app = context.applicationContext
        transport = ElmTransport(app)
        val p = Prefs(app)
        _state.update { it.copy(adapterName = p.obdName, adapterAddress = p.obdAddress) }
        transport.onDisconnected = { scope.launch { onLost("Adapter disconnected.") } }
        // The car or head unit waking (screen on), going to sleep (screen off), and Bluetooth turned on or off.
        runCatching {
            app.registerReceiver(wakeReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            })
        }
        // "Both" mode: the head unit saying the car drives off while the adapter rests (the screen may have stayed on
        // all along, so nothing else would wake it). Once per change, not on a timer.
        scope.launch {
            Hub.state.map { ReconnectPolicy.drivenOff(it.vehicle) }.distinctUntilChanged().collect { driven ->
                if (driven && alongsideHeadUnit && _state.value.resting) onWake()
            }
        }
    }

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_ON -> onWake()
                Intent.ACTION_SCREEN_OFF -> kick.value++   // a wait in progress checks again whether the car is awake
                BluetoothAdapter.ACTION_STATE_CHANGED -> when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                    BluetoothAdapter.STATE_ON -> onWake()
                    BluetoothAdapter.STATE_OFF -> { refreshChecks(); kick.value++ }
                }
            }
        }
    }

    private fun isIcc(): Boolean = runCatching { org.oceanlive.nova.Platform.get(app) == org.oceanlive.nova.Platform.ICC }.getOrDefault(false)
    private fun screenOn(): Boolean = app.getSystemService(PowerManager::class.java)?.isInteractive != false

    /** Whether the car counts as awake now (ReconnectPolicy.carAwake). */
    private fun carAwake(): Boolean {
        val since = lastAnswerAt?.let { android.os.SystemClock.elapsedRealtime() - it }
        return ReconnectPolicy.carAwake(isIcc(), screenOn(), inForeground, since)
    }

    /**
     * The car or head unit woke, Driftwood came on screen, or Bluetooth came on: connect to the saved adapter if nothing
     * is running, or try at once (from the start of the ladder) if a session is waiting between tries.
     */
    private fun onWake() {
        if (!initialized || !active) return
        refreshChecks()
        if (_state.value.status == ObdStatus.Reconnecting && job?.isActive == true) {
            reconnects = 0
            kick.value++
            return
        }
        autoConnect()
    }

    /**
     * The OBD source (or "Both") was chosen, or the app started with it chosen: show its readings, connect if there's an
     * adapter. Called again while active (switching between OBD and Both) it only republishes: autoConnect does nothing
     * while connected, and nothing here runs on a timer.
     */
    fun activate() {
        if (!initialized) return
        active = true
        publish()
        autoConnect()
    }

    /** Another source was chosen: let go of the adapter so the car can sleep, and stop writing to Hub. */
    fun deactivate() {
        if (!initialized) return
        active = false
        wantConnected = false
        stopJob()
        transport.disconnect()
        endSession()
        _state.update { it.copy(status = ObdStatus.Idle, message = null, resting = false, movedAdapter = null) }
    }

    /** The launcher came on screen or went away (MainActivity onStart/onStop). Coming back counts as opening the app. */
    fun setForeground(on: Boolean) {
        inForeground = on
        if (on) onWake() else cancelScan()   // a search left running would keep the radio busy with nobody looking
    }

    /**
     * Connects to the saved adapter when the car is awake (ReconnectPolicy.onWake): Driftwood on screen, the car or
     * head unit waking, Bluetooth turned on, the source chosen. Only from a wake event, never on a timer of its own,
     * so Driftwood can't wake a sleeping car; the tries after a failure are runSession's, and stop when the car sleeps.
     */
    fun autoConnect() {
        if (!initialized || !active) return
        refreshChecks()
        val s = _state.value
        if (!ReconnectPolicy.onWake(s.status, s.adapterAddress != null, active, userStopped, carAwake(), transport.bluetoothOn)) return
        if (missingPermissions().isEmpty()) connectSaved(auto = true)
    }

    /** Permissions the adapter still needs. */
    fun missingPermissions(): List<String> = ObdMapping.permissions(Build.VERSION.SDK_INT)
        .filter { app.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    /** Updates the permission and Bluetooth-off flags (after the permission dialog, or coming back from Settings). */
    fun refreshChecks() {
        if (!initialized) return
        _state.update { it.copy(needsPermission = missingPermissions().isNotEmpty(), bluetoothOff = !transport.bluetoothOn) }
    }

    /** The paired adapters, OBD-looking ones first. Empty without permission. */
    fun paired(): List<FoundAdapter> {
        if (!initialized || missingPermissions().isNotEmpty()) return emptyList()
        return transport.paired().sortedByDescending { AdapterHelp.looksLikeObd(it.name) }
    }

    // ── Connection ──────────────────────────────────────────────

    fun scan() {
        if (!initialized) return
        refreshChecks()
        // what a search needs, first: one that can't run must not end the reading that does
        if (missingPermissions().isNotEmpty()) return
        if (!transport.bluetoothOn) return
        if (Build.VERSION.SDK_INT <= 30 && !locationOn()) {
            _state.update {
                if (wantConnected || it.resting) it.copy(message = AdapterHelp.SCAN_LOCATION_OFF)
                else it.copy(status = ObdStatus.Error, message = AdapterHelp.SCAN_LOCATION_OFF, movedAdapter = null)
            }
            return
        }
        stopJob()
        transport.disconnect()
        if (wantConnected) {
            wantConnected = false
            endSession()
            _state.update { it.copy(status = ObdStatus.Idle, message = null) }
            publish()                                      // the last readings go: nothing reads the car now
        }
        _found.value = emptyList()
        _state.update { it.copy(status = ObdStatus.Scanning, message = null, resting = false, movedAdapter = null) }
        publish()
        synchronized(scanSeen) { scanSeen.clear() }
        scanJob = scope.launch {
            var shownFor = 0L
            while (shownFor < SCAN_LIMIT_MS) {
                delay(SCAN_SHOW_MS)
                shownFor += SCAN_SHOW_MS
                showFound()
            }
            endScan(AdapterHelp.SCAN_ENDED)
        }
        transport.startScan(
            // Low-latency searching reports every advert (hundreds a second in a car park): only noted here, shown by scanJob.
            onFound = { adapter -> synchronized(scanSeen) { scanSeen[adapter.address] = adapter } },
            onFailed = { code ->
                scope.launch {
                    if (_state.value.status == ObdStatus.Scanning) {
                        // the search had let go of the saved adapter: back to it, like after any other search
                        if (_state.value.adapterAddress != null) { endScan(AdapterHelp.scanFailed(code)); return@launch }
                        scanJob?.cancel()
                        userStopped = true
                        _state.update { it.copy(status = ObdStatus.Error, message = AdapterHelp.scanFailed(code)) }
                        publish()
                    }
                }
            },
        )
    }

    private fun showFound() {
        val seen = synchronized(scanSeen) { scanSeen.values.toList() }
        _found.value = AdapterHelp.order(seen)
    }

    /** Ends the driver's search ("Stop looking", leaving Settings or Driftwood); the saved adapter is connected again. */
    fun cancelScan() = endScan(null)

    private fun endScan(message: String?) {
        if (!initialized) return
        if (_state.value.status != ObdStatus.Scanning) return   // (a look for a moved adapter, 8 s, may run: not the driver's search)
        transport.stopScan()
        val ended = scanJob
        scanJob = null
        showFound()
        _state.update { it.copy(status = ObdStatus.Idle, message = message) }
        publish()
        autoConnect()                                      // the search had let go of the saved adapter (never after Disconnect)
        if (message != null) _state.update { it.copy(message = message) }   // connecting cleared it: how the search ended is still news
        ended?.cancel()
    }

    /** Connects to an adapter picked from the list, and remembers it. */
    fun connect(address: String, name: String) = startSession(address, name, saved = false)

    /**
     * Connects to the saved adapter. If it can't be reached, looks once for it at a new Bluetooth address (not on an
     * automatic try in the ICC's "Both" mode: a discovery scan can break up calls and CarPlay; the driver's tap does).
     */
    fun connectSaved(auto: Boolean = false) {
        val s = _state.value
        if (s.adapterAddress != null) startSession(s.adapterAddress, s.adapterName ?: AdapterHelp.FALLBACK_NAME, saved = true, auto = auto)
    }

    fun useMovedAdapter() {
        val moved = _state.value.movedAdapter ?: return
        connect(moved.address, _state.value.adapterName ?: moved.name)
    }

    fun dismissMovedAdapter() {
        if (_state.value.movedAdapter == null) return
        if (_state.value.status == ObdStatus.Error) stopJob()
        _state.update { it.copy(movedAdapter = null) }
    }

    private fun startSession(address: String, name: String, saved: Boolean, auto: Boolean = false) {
        if (!initialized) return
        stopJob()
        wantConnected = true
        userStopped = false
        reconnects = 0
        idleTimer.reset()
        if (address != _state.value.adapterAddress) transport.disconnect()
        Prefs(app).apply { obdAddress = address; obdName = name }
        _state.update { it.copy(status = ObdStatus.Connecting, message = null, resting = false, adapterName = name, adapterAddress = address, movedAdapter = null,
            snapshot = Snapshot(), lastUpdate = 0, lastSoc = if (address == it.adapterAddress) it.lastSoc else null) }
        publish()
        job = scope.launch { runSession(address, firstAttempt = true, savedAdapter = saved, auto = auto) }
    }

    fun disconnect() {
        if (!initialized) return
        wantConnected = false
        userStopped = true
        stopJob()
        transport.disconnect()
        endSession()
        _state.update { it.copy(status = ObdStatus.Idle, message = null, resting = false, movedAdapter = null) }
        publish()
    }

    fun forgetAdapter() {
        disconnect()
        Prefs(app).apply { obdAddress = null; obdName = null }
        _state.update { it.copy(adapterName = null, adapterAddress = null, lastSoc = null) }
        publish()
    }

    private fun stopJob() {
        job?.cancel()
        job = null
        scanJob?.cancel()
        scanJob = null
        stopDiscovery()
        transport.stopScan()
    }

    /** Ends "Find modules" and the survey: a dropped or closed connection must not let either carry on after a reconnect. */
    private fun stopDiscovery() {
        surveyJob?.cancel()
        moduleScanJob?.cancel()
    }

    /**
     * Connects and reads until the session ends. A failed try (the adapter asleep, out of reach or not answering yet, or
     * dropped while reading) is tried again by itself while the car is awake (ReconnectPolicy: 2 s, 5 s, 15 s, 30 s, then
     * every minute), and stops when the car sleeps or Bluetooth goes off, to start again on the next wake event.
     */
    private suspend fun runSession(address: String, firstAttempt: Boolean, savedAdapter: Boolean, auto: Boolean = false) {
        var first = firstAttempt
        var lookedForMoved = false
        var unreached = false
        while (wantConnected) {
            var linkUp = false
            try {
                if (!transport.connected) {
                    if (!transport.bluetoothOn) error(ReconnectPolicy.WAITING_FOR_BLUETOOTH)
                    if (ReconnectPolicy.listensFirst(unreached, canScan(), org.oceanlive.nova.voice.MicMute.inCallNow(app)))
                        transport.scanOnce(ReconnectPolicy.LISTEN_MS, setOfNotNull(_state.value.adapterName), gentle = true) { it.address.equals(address, ignoreCase = true) }
                    // The driver's own Connect gets Android's usual three GATT tries; an automatic try pages the adapter
                    // once (up to 15 s), so an adapter that isn't there doesn't keep the radio busy (calls, CarPlay).
                    transport.connect(address, tries = if (first && !auto) 3 else 1)
                }
                linkUp = true; unreached = false
                transport.initialize()
                selectedEcu = null
                first = false
                _state.update { it.copy(status = ObdStatus.Live, message = null) }
                publish()
                poll()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException && e !is TimeoutCancellationException) throw e
                if (!wantConnected) return
                // Release the adapter straight away.
                stopDiscovery()
                transport.disconnect()
                endSession()
                if (e is StopReading) {
                    rest(e.message ?: SleepPolicy.ASLEEP_MESSAGE)
                    // Only the car seeming asleep while the head unit is still on (the ICC runs only while the car is
                    // awake) is looked at again, after a long wait; the 10 minutes parked in the background are not.
                    val again = ReconnectPolicy.afterRest(e.message == SleepPolicy.ASLEEP_MESSAGE, isIcc(), screenOn()) ?: return
                    if (waitOrKick(again)) return                 // a wake starts a new session; the screen going off ends this one
                    val s = _state.value
                    if (!s.resting || s.status != ObdStatus.Idle || userStopped || !carAwake() || !transport.bluetoothOn) return
                    wantConnected = true
                    reconnects = 0
                    idleTimer.reset()
                    _state.update { it.copy(status = ObdStatus.Connecting, message = null, resting = false) }
                    publish()
                    continue
                }
                val bluetoothOn = transport.bluetoothOn
                val failure = AdapterHelp.failure(linkUp, notObd = e is NotObdAdapter, bluetoothOn = bluetoothOn)
                unreached = failure == ConnectFailure.Unreachable
                val text = failure?.let { AdapterHelp.message(it, _state.value.adapterName) } ?: e.message ?: "Could not connect."
                // The saved adapter may be at a new Bluetooth address (a vLinker MC+ after a replug): look once per session,
                // only listening, and only offer it. Not on an automatic try in the ICC's "Both" mode (a search can break
                // up calls and CarPlay); the driver's tap does.
                if (first && failure == ConnectFailure.Unreachable && savedAdapter && !lookedForMoved && !(auto && alongsideHeadUnit)) {
                    lookedForMoved = true
                    lookForMovedAdapter(address)
                    if (!wantConnected) return
                }
                first = false
                if (!retryOrStop(text, e is NotObdAdapter)) return
            }
        }
    }

    /**
     * After a failed try: waits for the next one (true), or stops and shows why (false). A wake event during the wait
     * (Bluetooth or the screen coming on, Driftwood on screen) cuts it short; so does the screen going off, after which
     * the car counts as asleep and the session stops until the next wake.
     */
    private suspend fun retryOrStop(text: String, notObd: Boolean): Boolean {
        var attempt = ++reconnects
        while (true) {
            when (val n = ReconnectPolicy.next(attempt, carAwake(), transport.bluetoothOn, missingPermissions().isEmpty(), userStopped, notObd)) {
                is ReconnectPolicy.Next.GiveUp -> {
                    wantConnected = false
                    _state.update { it.copy(status = ObdStatus.Error, message = n.why ?: text, bluetoothOff = !transport.bluetoothOn) }
                    publish()
                    return false
                }
                is ReconnectPolicy.Next.Wait -> {
                    wantConnected = false
                    _state.update {
                        if (n.asleep) it.copy(status = ObdStatus.Idle, message = n.why, resting = true)
                        else it.copy(status = ObdStatus.Error, message = n.why, bluetoothOff = true)
                    }
                    publish()
                    return false
                }
                is ReconnectPolicy.Next.Retry -> {
                    _state.update { it.copy(status = ObdStatus.Reconnecting, message = text, bluetoothOff = !transport.bluetoothOn) }
                    publish()
                    if (!waitOrKick(n.ms)) return wantConnected
                    // Cut short: decide again with what is true now (onWake already reset the count to 0).
                    if (!wantConnected) return false
                    attempt = reconnects.coerceAtLeast(0)
                    if (attempt == 0) return true        // woken: try at once
                }
            }
        }
    }

    /** Waits [ms]; true if a wake or sleep event cut the wait short. */
    private suspend fun waitOrKick(ms: Long): Boolean {
        val seen = kick.value
        return withTimeoutOrNull(ms) { kick.first { it != seen } } != null
    }

    /** A vLinker MC+ gets a new Bluetooth address each time it is plugged in: look once, only listening. */
    private suspend fun lookForMovedAdapter(savedAddress: String) {
        val savedName = _state.value.adapterName
        if (!AdapterHelp.canLookForMoved(savedName) || !transport.bluetoothOn || !canScan()) return
        val names = listOfNotNull(savedName, savedName?.trim()).toSet()
        val seen = transport.scanOnce(AdapterHelp.MOVED_SEARCH_MS, names) {
            it.address.equals(savedAddress, ignoreCase = true) || AdapterHelp.isMoved(savedName, savedAddress, AdapterHelp.FALLBACK_NAME, it.name, it.address)
        }
        if (seen != null && !seen.address.equals(savedAddress, ignoreCase = true)) {
            _state.update { it.copy(movedAdapter = seen) }
        }
    }

    private fun canScan(): Boolean = missingPermissions().isEmpty() && (Build.VERSION.SDK_INT >= 31 || locationOn())

    private fun locationOn(): Boolean {
        val lm = app.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
        else lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    /**
     * Stops reading and lets go of the adapter so the car can sleep. Reconnects on the next wake event (the car or head
     * unit waking, Driftwood on screen, Bluetooth on) or a tap, never on a timer while the car may be asleep.
     */
    private fun rest(reason: String) {
        wantConnected = false
        _state.update { it.copy(status = ObdStatus.Idle, message = reason, resting = true) }
        publish()
    }

    private class StopReading(message: String) : Exception(message)

    private fun onLost(reason: String) {
        if (!wantConnected) return
        if (_state.value.status == ObdStatus.Live) {
            _state.update { it.copy(status = ObdStatus.Reconnecting, message = reason) }
            publish()
        }
    }

    /** The readings go with the session: after a reconnect the old ones would show as live until the first new answer. */
    private fun endSession() {
        tracker.flush(System.currentTimeMillis())
        _state.update { it.copy(mode = Mode.Parked, snapshot = Snapshot(), lastUpdate = 0) }
    }

    // ── Polling (read-only) ─────────────────────────────────────

    private suspend fun query(command: String, timeoutMs: Long = 4_000): String? = try {
        transport.send(command, timeoutMs).also { timeouts = 0 }
    } catch (_: TimeoutCancellationException) {
        timeouts++
        null
    }

    /** Ends the cycle once the adapter stopped giving its prompt: each further command would wait 4 s with old values on screen. */
    private fun checkAdapterAnswers() {
        if (timeouts >= MAX_TIMEOUTS) error("The adapter stopped answering.")
    }

    private suspend fun selectEcu(ecu: Ecu) {
        if (selectedEcu == ecu) return
        query("ATSH${ecu.request}")
        query("ATCRA${ecu.response}")
        selectedEcu = ecu
    }

    private suspend fun read(did: Did): Pair<Boolean, Double?> {
        selectEcu(did.ecu)
        val reply = query(did.command) ?: return false to null
        // The adapter itself says "NO DATA" when the car is asleep; that isn't the car answering.
        return Elm.carAnswered(reply) to Elm.read(reply, did)
    }

    private suspend fun poll() {
        var misses = 0
        var cycle = 0
        while (scope.isActive && wantConnected) {
            if (moduleScanBusy || surveyBusy) { delay(500); continue }   // "Find modules" or the survey has the adapter for now
            var answered = false
            var snap = _state.value.snapshot
            val slowCycle = cycle % 5 == 0
            var bms12v: Double? = null
            var interrupted = false
            pollReading = true
            timeouts = 0
            try {
                for (did in Pids.cycle(slowCycle)) {
                    // "Find modules" or the survey asked for the adapter: stop here, they wait for pollReading to clear.
                    if (moduleScanBusy || surveyBusy) { interrupted = true; break }
                    val (got, value) = read(did)
                    checkAdapterAnswers()
                    if (got) answered = true
                    if (did == Pids.aux12v) { bms12v = value; continue }
                    // Keep slow values between their reads; fast ones go blank if the car stops answering.
                    if (value != null || did in Pids.fast) snap = snap.withValue(did.key, value)
                }
                if (slowCycle && !interrupted && (moduleScanBusy || surveyBusy)) interrupted = true
                if (slowCycle && !interrupted) {
                    // 12V: the BMS's own reading of the 12V terminal, else the VCU's supply (the cycle ends on the VCU),
                    // else the adapter's supply voltage (OBD pin 16). Not once "Find modules" or the survey asked.
                    val v = bms12v ?: read(Pids.aux12vVcu).second
                        ?: (if (moduleScanBusy || surveyBusy) null else query(Elm.READ_VOLTAGE)?.let { Elm.adapterVoltage(it) })
                    snap = snap.copy(aux12v = v)
                }
            } finally {
                pollReading = false
            }
            if (interrupted) continue
            snap = snap.copy(time = System.currentTimeMillis())

            if (answered) {
                misses = 0
                onReading(snap)
                // the adapter's own data counts a car standing at a light as parked; the head unit's gear ("Both") knows better
                val inGear = alongsideHeadUnit && ReconnectPolicy.drivenOff(Hub.state.value.vehicle)
                if (idleTimer.shouldStop(tracker.mode, inForeground, carScreen = inGear, now = android.os.SystemClock.elapsedRealtime())) {
                    throw StopReading(SleepPolicy.PARKED_MESSAGE)
                }
            } else if (SleepPolicy.carAsleep(++misses)) {
                // Asleep or switched off. Asking again would only keep it awake.
                throw StopReading(SleepPolicy.ASLEEP_MESSAGE)
            }
            cycle++
            delay(POLL_MS)
        }
    }

    private fun onReading(snap: Snapshot) {
        reconnects = 0
        val mono = android.os.SystemClock.elapsedRealtime()
        lastAnswerAt = mono
        tracker.update(snap, mono)
        _state.update {
            it.copy(snapshot = snap, lastUpdate = snap.time, mode = tracker.mode, lastSoc = snap.soc ?: it.lastSoc,
                lastSocAt = if (snap.soc != null) mono else it.lastSocAt,
                lastSocDriving = if (snap.soc != null) tracker.mode == Mode.Driving else it.lastSocDriving)
        }
        publish()
    }

    /** Shows the readings on the screens while this is the chosen source. */
    private fun publish() {
        if (!active) return
        val s = _state.value
        val live = s.status == ObdStatus.Live
        val snap = if (live) s.snapshot else Snapshot()
        // Through CarFeed: straight to Hub with the OBD source, merged with the head unit's in the "Both" mode.
        // Connected but nothing read yet: no signals (they would say "parked" before the car said anything).
        org.oceanlive.nova.CarFeed.obd(if (live) ObdMapping.novaState(true, snap) else NovaState(),
            if (live && s.lastUpdate > 0) ObdMapping.signals(snap, s.mode, Battery.of(Prefs(app).obdBattery)) else emptyMap())
    }

    // ── Find modules (read-only) ────────────────────────────────

    /** A module that answered: its request/answer addresses and what it says about itself. */
    data class FoundModule(val request: String, val response: String, val name: String?, val partNumber: String?, val software: String?)
    data class ModuleScan(val running: Boolean = false, val progress: String = "", val found: List<FoundModule> = emptyList())

    private val _moduleScan = MutableStateFlow(ModuleScan())
    val moduleScan: StateFlow<ModuleScan> = _moduleScan.asStateFlow()
    @Volatile private var moduleScanBusy = false
    private var moduleScanJob: Job? = null

    /**
     * Asks every 11-bit diagnostic address (7xx, answer at +8) for its VIN, then each module that answers for its
     * name, part number and software version. Only ReadDataByIdentifier (22) and ATSH/ATCRA reach the adapter
     * (ReadOnly checks each). Needs a live connection; Nova's own readings pause meanwhile.
     */
    fun findModules() {
        if (moduleScanJob?.isActive == true || surveyJob?.isActive == true || _state.value.status != ObdStatus.Live) return
        // parked only, like the survey: Nova's readings pause meanwhile, and would look live while frozen
        val s = _state.value
        val blocker = if (s.mode == Mode.Driving || (s.snapshot.speedKmh ?: 0.0) > 1.0) "Only while parked." else notInPark()
        if (blocker != null) { _moduleScan.update { it.copy(progress = blocker) }; return }
        moduleScanJob = scope.launch {
            moduleScanBusy = true
            val found = mutableListOf<FoundModule>()
            _moduleScan.value = ModuleScan(running = true, progress = "Starting…")
            try {
                waitForPoll()
                for ((n, req) in moduleScanAddresses().withIndex()) {
                    // still parked? (Nova's gear each time; the VCU speed every so often, and each time without the gear)
                    notInPark()?.let { throw SurveyAbort(it) }
                    val haveGear = Hub.state.value.vehicle != null
                    if (n % DidSurvey.PARK_CHECK_EVERY == 0 && DidSurvey.readSpeedAt(n, haveGear)) {
                        selectedEcu = null
                        DidSurvey.notParkedBySpeed(read(Pids.speed).second, haveGear)?.let { throw SurveyAbort(it) }
                    }
                    val resp = Integer.toHexString(req + 8).uppercase()
                    val reqHex = Integer.toHexString(req).uppercase()
                    _moduleScan.value = ModuleScan(true, "Asking $reqHex… (${found.size} found)", found.toList())
                    query("ATSH$reqHex"); query("ATCRA$resp")
                    val vin = query("22F190", 1_500)
                    if (!Elm.carAnswered(vin)) continue
                    suspend fun text(did: String) = query("22$did", 1_500)?.let { r -> Elm.didData(r, did)?.let(::asciiOf) }
                    found += FoundModule(reqHex, resp, text("F197"), text("F187"), text("F195") ?: text("F189"))
                    _moduleScan.value = ModuleScan(true, "Asking $reqHex… (${found.size} found)", found.toList())
                }
                _moduleScan.value = ModuleScan(false, "Done: ${found.size} module(s) answered", found.toList())
            } catch (e: kotlinx.coroutines.CancellationException) {
                _moduleScan.value = ModuleScan(false, "Stopped: ${found.size} module(s) found", found.toList())
                throw e
            } catch (e: Exception) {
                _moduleScan.value = ModuleScan(false, "Stopped: ${e.message ?: e.javaClass.simpleName}", found.toList())
            } finally {
                selectedEcu = null                         // the next reading selects its module again
                moduleScanBusy = false
            }
        }
    }

    fun stopFindModules() { moduleScanJob?.cancel() }

    // ── DID survey (read-only discovery, parked) ───────────────

    data class Survey(
        val running: Boolean = false,
        val progress: String = "",
        val hits: List<DidSurvey.Hit> = emptyList(),
        val modules: List<DidSurvey.ModuleResult> = emptyList(),
        /** The report text once a survey has ended (finished or stopped). */
        val report: String? = null,
        val uploading: Boolean = false,
        /** What CarProbe.upload said: "Uploaded: <id>" or why it failed. */
        val uploadResult: String? = null,
    )

    private val _survey = MutableStateFlow(Survey())
    val survey: StateFlow<Survey> = _survey.asStateFlow()
    @Volatile private var surveyBusy = false
    /** True while the poll is in the middle of a cycle's reads. */
    @Volatile private var pollReading = false

    /** Takes the adapter from the poll: its current read finishes, then it waits until [surveyBusy]/[moduleScanBusy] clear. */
    private suspend fun waitForPoll() { while (pollReading) delay(50) }   // no cap: each read has its own timeout (Stop still cancels)
    private var surveyJob: Job? = null

    /** The modules a survey can ask: those "Find modules" found, else the BMS and the BCM. */
    fun surveyCandidates(): List<Ecu> {
        val found = _moduleScan.value.found
        if (found.isEmpty()) return listOf(Ecus.BMS, Ecus.BCM)
        return found.map { m -> Ecu(m.request, m.name ?: m.request, m.request, m.response) }
    }

    /** Why a survey can't start now, or null if it can. [userSaysParked]: the driver ticked "the car is parked". */
    fun surveyBlocker(userSaysParked: Boolean): String? {
        val s = _state.value
        if (s.status != ObdStatus.Live) return "Connect the adapter first."
        if (moduleScanJob?.isActive == true) return "Wait for Find modules to finish."
        if (s.mode == Mode.Driving || (s.snapshot.speedKmh ?: 0.0) > 1.0) return "Only while parked."
        notInPark()?.let { return it }
        val gearP = org.oceanlive.nova.car.Driving.parked(Hub.state.value.vehicle)
        if (!gearP && !userSaysParked) return "Confirm the car is parked (in P) first."
        return null
    }

    /** A reason to stop if the car is known to be out of Park (Nova's gear, when there is one), else null. */
    private fun notInPark(): String? {
        val v = Hub.state.value.vehicle ?: return null
        if (v.gear != org.oceanlive.nova.link.Gear.P && v.gear != org.oceanlive.nova.link.Gear.UNKNOWN) return "Only while parked: the car is in ${v.gear.letter}."
        if (v.speedKmh > 1.0) return "Only while parked: the car is moving."
        return null
    }

    private class SurveyAbort(message: String) : Exception(message)

    /**
     * Rechecks "parked" while the survey runs (the normal poll, which updates speed and mode, is paused). The gear is
     * checked every time; with [readSpeed] the VCU speed (22EFF7, a read like the rest) is asked too, then [ecu] is
     * selected again. Throws SurveyAbort if the car is in gear or moving.
     */
    private suspend fun checkStillParked(ecu: Ecu, readSpeed: Boolean) {
        notInPark()?.let { throw SurveyAbort(it) }
        val haveGear = Hub.state.value.vehicle != null
        if (!readSpeed && haveGear) return                 // without Nova's gear the speed is the only check: always read
        selectedEcu = null
        val speed = read(Pids.speed).second
        selectedEcu = null
        query("ATSH${ecu.request}", 1_000); query("ATCRA${ecu.response}", 1_000)
        DidSurvey.notParkedBySpeed(speed, haveGear)?.let { throw SurveyAbort(it) }
    }

    /** Asks for [did] once more after each "response pending", so the real answer isn't counted as refused or left to arrive late. */
    private suspend fun surveyRead(did: String): DidSurvey.Answer {
        var a = DidSurvey.classify(query("22$did", DidSurvey.TIMEOUT_MS), did)
        var n = 0
        while (a == DidSurvey.Answer.Pending && n++ < DidSurvey.PENDING_RETRIES) {
            a = DidSurvey.classify(query("22$did", DidSurvey.PENDING_TIMEOUT_MS), did)
        }
        return a
    }

    /**
     * Asks each of [modules] for every DID in [rangesText] with ReadDataByIdentifier, records the values, then reads the
     * ones that answered once more (at least 10 s after the first pass began) to see which change. Only ATSH/ATCRA and
     * 22xxxx are sent (ReadOnly checks each). Nova's own readings pause meanwhile; Stop ends it at once.
     */
    fun startSurvey(modules: List<Ecu>, rangesText: String, userSaysParked: Boolean, header: List<String> = emptyList()) {
        if (surveyJob?.isActive == true) return
        // a refusal only changes the message: a finished report not sent yet stays
        fun refuse(why: String) = _survey.update { it.copy(running = false, progress = why) }
        surveyBlocker(userSaysParked)?.let { refuse(it); return }
        val dids = DidSurvey.parseRanges(rangesText)?.let { DidSurvey.expand(it) }
        if (dids == null) { refuse("Check the ranges: 4-digit hex, like 2000-21FF, F190 (at most ${DidSurvey.MAX_DIDS} DIDs)."); return }
        if (dids.isEmpty()) { refuse("Those values are keys: Driftwood never reads them."); return }
        if (modules.isEmpty()) { refuse("Choose at least one module."); return }
        surveyJob = scope.launch {
            surveyBusy = true
            val hits = mutableListOf<DidSurvey.Hit>()
            val results = mutableListOf<DidSurvey.ModuleResult>()
            var stopped = false
            fun show(text: String, running: Boolean = true) {
                _survey.value = Survey(running, text, hits.toList(), results.toList())
            }
            try {
                show("Starting…")
                waitForPoll()
                // VINs seen so far: in memory only, to redact copies held under other DIDs. Never stored in a Hit or the report.
                val vins = mutableListOf<List<Int>>()
                // The same for each module's serial (F18C), read before its pass like the VIN.
                val serials = mutableListOf<List<Int>>()
                // A copy may have been read before its original (another module's VIN or serial): look at what is kept again.
                fun known(list: MutableList<List<Int>>, bytes: List<Int>?) {
                    if (bytes == null || bytes in list) return
                    list += bytes
                    val again = DidSurvey.recheck(hits, vins, serials)
                    for (i in hits.indices) hits[i] = again[i]
                }
                for ((mi, ecu) in modules.withIndex()) {
                    val label = "${ecu.request} (${ecu.name})"
                    checkStillParked(ecu, readSpeed = true)
                    query("22${DidSurvey.VIN_DID}", 1_000)?.let { r -> Elm.didData(r, DidSurvey.VIN_DID) }?.let { v -> if (v.size >= 8) known(vins, v) }
                    query("22${DidSurvey.SERIAL_DID}", 1_000)?.let { r -> Elm.didData(r, DidSurvey.SERIAL_DID) }?.let { v -> known(serials, DidSurvey.serialBytes(v)) }
                    val passStart = System.currentTimeMillis()
                    val firstMine = hits.size              // this module's hits are the ones from here on
                    var silent = 0; var refused = 0; var asked = 0; var skipped = false
                    val nrcs = mutableMapOf<Int, Int>()
                    for ((i, did) in dids.withIndex()) {
                        if (i % DidSurvey.PARK_CHECK_EVERY == 0) {
                            if (i > 0) checkStillParked(ecu, readSpeed = DidSurvey.readSpeedAt(i, Hub.state.value.vehicle != null))
                            show("Module ${mi + 1}/${modules.size} $label, DID ${i + 1}/${dids.size}, found ${hits.size}")
                        }
                        asked++
                        when (val a = surveyRead(did)) {
                            is DidSurvey.Answer.Value -> {
                                silent = 0
                                if (did == DidSurvey.VIN_DID && a.data.size >= 8) known(vins, a.data)
                                if (did == DidSurvey.SERIAL_DID) known(serials, DidSurvey.serialBytes(a.data))
                                val why = DidSurvey.redaction(did, a.data, vins, serials)
                                val h = DidSurvey.Hit(ecu.request, ecu.response, ecu.name, did, if (why != null) emptyList() else a.data,
                                    redacted = why != null, redactedAs = why ?: "VIN")
                                hits += h
                            }
                            is DidSurvey.Answer.Refused -> { silent = 0; refused++; nrcs[a.nrc] = (nrcs[a.nrc] ?: 0) + 1 }
                            // Still pending after the retries: the module is there, so not silent; not counted as a value.
                            DidSurvey.Answer.Pending -> { silent = 0; refused++; nrcs[DidSurvey.NRC_PENDING] = (nrcs[DidSurvey.NRC_PENDING] ?: 0) + 1 }
                            DidSurvey.Answer.Silent -> if (++silent >= DidSurvey.MAX_SILENT) { skipped = true }
                        }
                        if (skipped) break
                    }
                    // Second read, to see which values move.
                    val wait = DidSurvey.REREAD_AFTER_MS - (System.currentTimeMillis() - passStart)
                    val again = (firstMine until hits.size).filterNot { hits[it].redacted }
                    if (again.isNotEmpty() && wait > 0) { show("Module ${mi + 1}/${modules.size} $label: waiting to read ${again.size} value(s) again…"); delay(wait) }
                    if (again.isNotEmpty()) checkStillParked(ecu, readSpeed = true)
                    for ((i, idx) in again.withIndex()) {
                        if (i % 8 == 0) {
                            if (i > 0) checkStillParked(ecu, readSpeed = false)
                            show("Module ${mi + 1}/${modules.size} $label: second read ${i + 1}/${again.size}")
                        }
                        val h = hits[idx]
                        val a = surveyRead(h.did)
                        if (a is DidSurvey.Answer.Value) {
                            // A value that now looks like a VIN or serial is dropped altogether, first read included.
                            val why = DidSurvey.redaction(h.did, a.data, vins, serials)
                            hits[idx] = if (why != null) h.copy(first = emptyList(), redacted = true, redactedAs = why) else h.copy(second = a.data)
                        }
                    }
                    results += DidSurvey.ModuleResult(ecu.request, ecu.response, ecu.name, asked, hits.size - firstMine, refused, skipped, nrcs.toMap())
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                stopped = true
                throw e
            } catch (e: Exception) {
                stopped = true
                show("Stopped: ${e.message ?: e.javaClass.simpleName}", running = false)
            } finally {
                selectedEcu = null                         // the next reading selects its module again
                surveyBusy = false
                val report = DidSurvey.report(rangesText, results, hits, header, stoppedEarly = stopped)
                val text = if (stopped) _survey.value.progress.takeIf { it.startsWith("Stopped") } ?: "Stopped: ${hits.size} value(s) found"
                    else "Done: ${hits.size} value(s) from ${results.size} module(s), ${hits.count { it.changed == true }} changed"
                _survey.value = Survey(false, text, hits.toList(), results.toList(), report)
            }
        }
    }

    fun stopSurvey() { surveyJob?.cancel() }

    /** Uploads the last survey's report (CarProbe.upload, which only accepts the "did survey" report prefix) and shows its ID. */
    fun sendSurveyReport() {
        val s = _survey.value
        val report = s.report ?: return
        if (s.uploading) return
        _survey.update { it.copy(uploading = true, uploadResult = null) }
        scope.launch {
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) { org.oceanlive.nova.icc.CarProbe.upload(report) }
            _survey.update { it.copy(uploading = false, uploadResult = result) }
        }
    }

    /** Pure: the request addresses "Find modules" asks, 0x700 to 0x7F7 (answers at +8 up to 0x7FF). */
    fun moduleScanAddresses(): List<Int> = (0x700..0x7F7).toList()

    /** Pure: the printable text in a DID's data bytes (names and part numbers are ASCII), or null. */
    fun asciiOf(bytes: List<Int>): String? =
        bytes.filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim().ifEmpty { null }

    /** For the screenshot tests: a state without Bluetooth. */
    internal fun setForPreview(s: ObdState) { _state.value = s }

    /** The battery size changed in Settings: redo the range. */
    fun refresh() = publish()

    private const val POLL_MS = 2_000L

    /** Commands in a row without the adapter's prompt before it counts as lost. */
    private const val MAX_TIMEOUTS = 3

    /** The driver's search ends by itself after this long, and its list is shown at most this often. */
    private const val SCAN_LIMIT_MS = 60_000L
    private const val SCAN_SHOW_MS = 500L
}

/** Pure: the gate of Obd.autoConnect (tested). */
internal object AutoConnect {
    /**
     * Whether coming on screen may connect to the saved adapter: only from Idle (resting included: the car may be awake
     * again) or Error, never while connecting, reading or reconnecting (that would reset the reconnect count and the
     * idle timer), and never after the driver tapped Disconnect ([userStopped]). The ICC's "Both" mode no longer stops
     * trying after one miss: ReconnectPolicy keeps trying while the car is awake, one short page at a time.
     */
    fun allowed(status: ObdStatus, hasAdapter: Boolean, userStopped: Boolean): Boolean =
        hasAdapter && !userStopped && (status == ObdStatus.Idle || status == ObdStatus.Error)
}
