// Ported from Fisker-Ocean-Apps: android/app/src/main/java/com/justicemw/oceanlive/car/Car.kt (at 3a41b91), the
// connection and polling parts only: autoConnect, scan, connect/connectSaved, the moved-adapter search,
// runSession, rest, poll, read. Keep them in sync, above all the sleep rules (SleepPolicy, IdleTimer, the
// three-misses rule, the few reconnects, never connecting on a timer).
// Left out on purpose: clearing codes, restarting modules, fault scans and version reads (Nova is
// read-only), 12 V watch mode while the car sleeps, history, alerts, ABRP, the widget and the watch.
// Changes here: plain-text messages; readings go to Hub (through ObdMapping and CarFeed) while the OBD source, or the
// ICC's "Both" (head unit + adapter, merged in CarFeed), is chosen;
// "in the foreground" is the launcher being on screen (MainActivity onStart/onStop); there is no Android
// Auto screen, so carScreen is always false; NovaService keeps the process alive instead of OceanService.
package org.oceanlive.nova.obd

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.oceanlive.nova.Hub
import org.oceanlive.nova.Prefs
import org.oceanlive.nova.link.NovaState

enum class ObdStatus { Idle, Scanning, Connecting, Live, Reconnecting, Error }

data class ObdState(
    val status: ObdStatus = ObdStatus.Idle,
    /** Why it stopped or failed, in words for the driver. */
    val message: String? = null,
    /** Stopped so the car can sleep (asleep, or parked with Nova in the background). Reconnects when Nova comes back on screen. */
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
)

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

    /** While true (the OBD source, or the ICC's "Both", is chosen and there is no Nova hardware) readings go to Hub. */
    @Volatile private var active = false

    /**
     * The ICC's "Both": the saved adapter couldn't be reached on an automatic try (unplugged, out of reach). The launcher
     * comes back on screen each time the driver leaves CarPlay, and paging an adapter that isn't there can break up
     * Bluetooth calls, music and wireless CarPlay: no more automatic tries until the driver taps Connect. Kept in memory
     * only, so the next car wake (the ICC starts with the car) tries once again.
     */
    private var quietUntilTap = false

    /** In the ICC's "Both" mode (the head unit reads the car anyway, the adapter only adds to it). */
    private val alongsideHeadUnit: Boolean get() = org.oceanlive.nova.CarSource.current.value == org.oceanlive.nova.Source.HEAD_UNIT_OBD

    private val _state = MutableStateFlow(ObdState())
    val state: StateFlow<ObdState> = _state.asStateFlow()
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
        tracker.flush(System.currentTimeMillis())
        _state.update { it.copy(status = ObdStatus.Idle, message = null, resting = false, snapshot = Snapshot(), movedAdapter = null) }
    }

    /** The launcher came on screen or went away (MainActivity onStart/onStop). Coming back counts as opening the app. */
    fun setForeground(on: Boolean) {
        inForeground = on
        if (on) autoConnect()
    }

    /**
     * Connects to the saved adapter when Nova comes on screen. Never called on a timer, so Nova can't wake
     * a sleeping car (Ocean Live's rule).
     */
    fun autoConnect() {
        if (!initialized || !active) return
        val s = _state.value
        refreshChecks()
        if (!AutoConnect.allowed(s.status, s.adapterAddress != null, userStopped, quietUntilTap && alongsideHeadUnit)) return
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
        stopJob()
        transport.disconnect()
        if (wantConnected) {
            wantConnected = false
            endSession()
        }
        _found.value = emptyList()
        if (missingPermissions().isNotEmpty()) return
        if (!transport.bluetoothOn) return
        if (Build.VERSION.SDK_INT <= 30 && !locationOn()) {
            userStopped = true
            _state.update { it.copy(status = ObdStatus.Error, message = AdapterHelp.SCAN_LOCATION_OFF, resting = false, movedAdapter = null) }
            return
        }
        _state.update { it.copy(status = ObdStatus.Scanning, message = null, resting = false, movedAdapter = null) }
        transport.startScan(
            onFound = { adapter ->
                scope.launch {
                    val list = _found.value.filterNot { it.address == adapter.address } + adapter
                    _found.value = list.sortedWith(compareByDescending<FoundAdapter> { AdapterHelp.looksLikeObd(it.name) }.thenByDescending { it.rssi })
                }
            },
            onFailed = { code ->
                scope.launch {
                    if (_state.value.status == ObdStatus.Scanning) {
                        userStopped = true
                        _state.update { it.copy(status = ObdStatus.Error, message = AdapterHelp.scanFailed(code)) }
                    }
                }
            },
        )
    }

    fun cancelScan() {
        if (!initialized) return
        transport.stopScan()
        if (_state.value.status == ObdStatus.Scanning) _state.update { it.copy(status = ObdStatus.Idle) }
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
        if (!auto) quietUntilTap = false   // the driver tapped Connect (or picked an adapter)
        stopJob()
        wantConnected = true
        userStopped = false
        reconnects = 0
        idleTimer.reset()
        if (address != _state.value.adapterAddress) transport.disconnect()
        Prefs(app).apply { obdAddress = address; obdName = name }
        _state.update { it.copy(status = ObdStatus.Connecting, message = null, resting = false, adapterName = name, adapterAddress = address, movedAdapter = null) }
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
        _state.update { it.copy(adapterName = null, adapterAddress = null) }
        publish()
    }

    private fun stopJob() {
        job?.cancel()
        job = null
        stopDiscovery()
        transport.stopScan()
    }

    /** Ends "Find modules" and the survey: a dropped or closed connection must not let either carry on after a reconnect. */
    private fun stopDiscovery() {
        surveyJob?.cancel()
        moduleScanJob?.cancel()
    }

    private suspend fun runSession(address: String, firstAttempt: Boolean, savedAdapter: Boolean, auto: Boolean = false) {
        var first = firstAttempt
        while (wantConnected) {
            var linkUp = false
            try {
                if (!transport.connected) {
                    if (first && !transport.bluetoothOn) error("Bluetooth is off. Turn it on in the box's settings, then tap Connect.")
                    transport.connect(address)
                }
                linkUp = true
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
                    return
                }
                if (first) {
                    // A first attempt that fails is usually the adapter asleep or held by another app,
                    // the wrong adapter, or the car being off. Never retried by itself.
                    wantConnected = false
                    val failure = AdapterHelp.failure(linkUp, notObd = e is NotObdAdapter, bluetoothOn = transport.bluetoothOn)
                    val text = failure?.let { AdapterHelp.message(it, _state.value.adapterName) }
                    _state.update { it.copy(status = ObdStatus.Error, message = text ?: e.message ?: "Could not connect.", bluetoothOff = !transport.bluetoothOn) }
                    publish()
                    val both = alongsideHeadUnit
                    if (failure == ConnectFailure.Unreachable && auto && both) quietUntilTap = true
                    if (failure == ConnectFailure.Unreachable && savedAdapter && !(auto && both)) lookForMovedAdapter(address)
                    return
                }
                // The adapter dropped while the car was answering: a few short tries, then give up.
                val wait = SleepPolicy.reconnectDelay(++reconnects)
                if (wait == null) {
                    wantConnected = false
                    _state.update { it.copy(status = ObdStatus.Error, message = SleepPolicy.GAVE_UP_MESSAGE) }
                    publish()
                    return
                }
                _state.update { it.copy(status = ObdStatus.Reconnecting, message = e.message) }
                publish()
                delay(wait)
            }
        }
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

    /** Stops reading and lets go of the adapter so the car can sleep. Reconnects only when Nova comes back on screen or on a tap. */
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

    private fun endSession() {
        tracker.flush(System.currentTimeMillis())
        _state.update { it.copy(mode = Mode.Parked) }
    }

    // ── Polling (read-only) ─────────────────────────────────────

    private suspend fun query(command: String, timeoutMs: Long = 4_000): String? = try {
        transport.send(command, timeoutMs)
    } catch (_: TimeoutCancellationException) {
        null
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
            try {
                for (did in Pids.cycle(slowCycle)) {
                    // "Find modules" or the survey asked for the adapter: stop here, they wait for pollReading to clear.
                    if (moduleScanBusy || surveyBusy) { interrupted = true; break }
                    val (got, value) = read(did)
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
                if (idleTimer.shouldStop(tracker.mode, inForeground, carScreen = false, now = snap.time)) {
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
        tracker.update(snap)
        _state.update { it.copy(snapshot = snap, lastUpdate = snap.time, mode = tracker.mode) }
        publish()
    }

    /** Shows the readings on the screens while this is the chosen source. */
    private fun publish() {
        if (!active) return
        val s = _state.value
        val live = s.status == ObdStatus.Live
        val snap = if (live) s.snapshot else Snapshot()
        // Through CarFeed: straight to Hub with the OBD source, merged with the head unit's in the "Both" mode.
        org.oceanlive.nova.CarFeed.obd(if (live) ObdMapping.novaState(true, snap) else NovaState(),
            if (live) ObdMapping.signals(snap, s.mode, Battery.of(Prefs(app).obdBattery)) else emptyMap())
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
                for ((mi, ecu) in modules.withIndex()) {
                    val label = "${ecu.request} (${ecu.name})"
                    checkStillParked(ecu, readSpeed = true)
                    query("22${DidSurvey.VIN_DID}", 1_000)?.let { r -> Elm.didData(r, DidSurvey.VIN_DID) }?.let { v -> if (v.size >= 8 && v !in vins) vins += v }
                    val passStart = System.currentTimeMillis()
                    val mine = mutableListOf<DidSurvey.Hit>()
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
                                if (did == DidSurvey.VIN_DID && a.data.size >= 8 && a.data !in vins) vins += a.data
                                val why = DidSurvey.redaction(did, a.data, vins)
                                val h = DidSurvey.Hit(ecu.request, ecu.response, ecu.name, did, if (why != null) emptyList() else a.data,
                                    redacted = why != null, redactedAs = why ?: "VIN")
                                mine += h; hits += h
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
                    val again = mine.filterNot { it.redacted }
                    if (again.isNotEmpty() && wait > 0) { show("Module ${mi + 1}/${modules.size} $label: waiting to read ${again.size} value(s) again…"); delay(wait) }
                    if (again.isNotEmpty()) checkStillParked(ecu, readSpeed = true)
                    for ((i, h) in again.withIndex()) {
                        if (i % 8 == 0) {
                            if (i > 0) checkStillParked(ecu, readSpeed = false)
                            show("Module ${mi + 1}/${modules.size} $label: second read ${i + 1}/${again.size}")
                        }
                        val a = surveyRead(h.did)
                        val idx = hits.indexOf(h)
                        if (idx >= 0 && a is DidSurvey.Answer.Value) {
                            // A value that now looks like a VIN is dropped altogether, first read included.
                            val why = DidSurvey.redaction(h.did, a.data, vins)
                            hits[idx] = if (why != null) h.copy(first = emptyList(), redacted = true, redactedAs = why) else h.copy(second = a.data)
                        }
                    }
                    results += DidSurvey.ModuleResult(ecu.request, ecu.response, ecu.name, asked, mine.size, refused, skipped, nrcs.toMap())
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
}

/** Pure: the gate of Obd.autoConnect (tested). */
internal object AutoConnect {
    /**
     * Whether coming on screen may connect to the saved adapter: only from Idle (resting included: the car may be awake
     * again) or Error, never while connecting, reading or reconnecting (that would reset the reconnect count and the
     * idle timer), never after the driver tapped Disconnect ([userStopped]), and never while [quiet] (the ICC's "Both"
     * after an automatic try found no adapter: until the driver taps Connect).
     */
    fun allowed(status: ObdStatus, hasAdapter: Boolean, userStopped: Boolean, quiet: Boolean = false): Boolean =
        hasAdapter && !userStopped && !quiet && (status == ObdStatus.Idle || status == ObdStatus.Error)
}
