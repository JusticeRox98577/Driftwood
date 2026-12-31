package org.oceanlive.nova

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import org.oceanlive.nova.car.Signals
import org.oceanlive.nova.link.Build
import org.oceanlive.nova.link.Msg
import org.oceanlive.nova.link.Session
import org.oceanlive.nova.perf.StagedStart
import org.oceanlive.nova.perf.StagedStart.Step
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Owns the Nova link UART for the whole time the box is on: heartbeats (so the supervisor keeps Nova on
 * screen), car data in, shutdown out. Started at boot and by the home screen; never stopped by the app.
 */
class NovaService : Service() {

    sealed interface Command {
        data class WantsNova(val on: Boolean) : Command
        data class TapControl(val bits: Int) : Command
        data object Reopen : Command
        data class Tokens(val tokens: List<ByteArray>) : Command
        class Flash(val target: Int, val image: ByteArray) : Command
        /** SuperNova: pair a phone for remote commands (its public key), or unpair all (empty). */
        class Pair(val publicKey: ByteArray) : Command
        /** Android has begun to shut down: the supervisor may be told. */
        data object ShuttingDown : Command
    }

    private sealed interface Event {
        /** [gen]: which opening of the port it came from (Port.gen); an earlier one's leftovers are ignored. */
        class Bytes(val port: Int, val gen: Int, val data: ByteArray, val len: Int) : Event
        class Cmd(val c: Command) : Event
        class ReaderDied(val port: Int, val gen: Int) : Event
    }

    private val events = LinkedBlockingQueue<Event>()
    /** The longest wait between UART tries on this platform (UartRetry). */
    private val retryCap by lazy { UartRetry.cap(Platform.get(this)) }
    @Volatile private var running = true
    private var loop: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        up = true
        startInForeground()    // first: Android may be counting the seconds (ServiceStart.kt)
        org.oceanlive.nova.car.Driving.load(this)
        CarSource.init(this)   // the saved car data source, also when the service starts Nova before MainActivity
        runCatching { registerReceiver(shutdownReceiver, IntentFilter(Intent.ACTION_SHUTDOWN)) }
        Hub.sink = { events.offer(Event.Cmd(it)) }
        loop = Thread(::run, "nova-link").apply { start() }
        starting.begin(atOnce(), later())
        org.oceanlive.nova.perf.Perf.afterFirstFrame { starting.open() }
    }

    /** Everything the service starts, and stops again when it ends: in two stages, off the main thread (perf/StagedStart.kt). */
    private val starting = StagedStart.onItsThread { line -> Log.i(TAG, line); org.oceanlive.nova.icc.DriveLog.add(line) }

    /**
     * Needed at once, in this order: the car's own parts that only Driftwood handles now, and what a run that was cut off
     * left behind in the car. ICC only. Also in a safe start (CrashGuard.kt), but for the strip.
     */
    private fun atOnce(): List<Step> {
        if (Platform.get(this) != Platform.ICC) return emptyList()
        val c = applicationContext
        val paused = SafeStart.paused
        return listOf(
            // Android can defer the Home activity until Park. Start an already
            // authorized strip from the service too, without asking for access.
            // where the vents were last known to stand, for the pages and the strip (icc/VentMemory.kt); nothing is sent
            Step("vent positions") { org.oceanlive.nova.icc.StockClimate.ventMemory.attach(c) },
            Step("climate strip") { if (!paused && android.provider.Settings.canDrawOverlays(c)) org.oceanlive.nova.icc.ClimateOverlay.start(c) },
            // What this car's update flag reads when idle (icc/VhalBridge.kt), before anything below may write
            Step("update flag") { org.oceanlive.nova.icc.VhalBridge.keepFlashIdle(c) },
            // a side camera view that was open when Driftwood was stopped is closed (icc/SideCamera.kt)
            Step("side camera") { org.oceanlive.nova.icc.SideCamera.atServiceStart(c) },
            // and the camera an older Driftwood held
            Step("camera back") { org.oceanlive.nova.icc.CameraBridge.giveBackLeft(c) },
            // The car's hardware buttons (temperature, fan, volume, home, steering-wheel pads), now that Fisker's home app
            // that handled them is disabled (icc/CarButtonsRunner.kt): read-only polling through the VHAL bridge, nothing
            // without the bridge; Settings, Car buttons switches it off or changes what each button does.
            Step("car buttons", { org.oceanlive.nova.icc.CarButtonsRunner.stop() }) { org.oceanlive.nova.icc.CarButtonsRunner.start(c) },
            // The rear passengers' climate panel, which only Fisker's launcher answered (icc/RearPanelRunner.kt)
            Step("rear panel", { org.oceanlive.nova.icc.RearPanelRunner.stop() }) { org.oceanlive.nova.icc.RearPanelRunner.start(c) },
            // Car, Steering wheel: a move left running because Driftwood was stopped during it gets its 0 now
            // (icc/SteeringAdjust.kt); nothing sent otherwise.
            Step("steering wheel") { org.oceanlive.nova.icc.SteeringAdjustRunner.atServiceStart(c) },
            // "Warm me up" and "Clear the windows" (icc/ClimatePrograms.kt): one that was running goes on, or gives the climate
            // back after a restart of the car's screen. Nothing read or sent when none was.
            Step("climate programs") { org.oceanlive.nova.icc.ClimatePrograms.atServiceStart(c) },
            // Settings, "Camping mode" (icc/CampingMode.kt): nothing starts here; what a run cut off by a restart had changed is
            // put back, and the owner is asked about a Workshop Mode that is still on.
            Step("camping mode") { org.oceanlive.nova.icc.CampingMode.atServiceStart(c) },
            // Settings, "Automatic heated seats": once per car start, seat heat on when it's cold outside (icc/AutoSeatHeat.kt).
            // Off by default (nothing read or sent then); only through VhalBridge.writeClimate. Here, as it has to hear the
            // driver's own seat presses from the first one on.
            Step("heated seats") { org.oceanlive.nova.icc.AutoSeatHeatRunner.atServiceStart(c) },
        )
    }

    /** None of these is needed for the first screen. */
    private fun later(): List<Step> {
        val c = applicationContext
        val paused = SafeStart.paused
        val icc = Platform.get(this) == Platform.ICC
        val steps = ArrayList<Step>()
        // The screen of a parked car starts many times a day: how long it is up and why it woke (a code of the car's own), to
        // tell the car's own wakes from others
        val up = android.os.SystemClock.elapsedRealtime()
        steps += Step("log") {
            org.oceanlive.nova.icc.DriveLog.init(c)
            org.oceanlive.nova.icc.DriveLog.add(org.oceanlive.nova.icc.DriveLog.startLine(up, Platform.sysProp("persist.sys.vps.wkreason")))
        }
        // the car-data bridge has no start of its own: brought up here and kept up while it's installed and on in "Start with
        // the car", with Driftwood or the car's home in front and not on the road (its start presses Home)
        if (icc) steps += Step("bridge") {
            kotlin.concurrent.thread(name = "bridge-start", isDaemon = true) {
                runCatching { org.oceanlive.nova.icc.BridgeSetup.keepRunning(c) { running } }
            }
        }
        // phones plugged in: USB access for CoastPlay
        steps += Step("phones", { org.oceanlive.nova.icc.CoastPlayUsb.stop(c) }) { org.oceanlive.nova.icc.CoastPlayUsb.start(c) }
        if (icc) steps += listOf(
            // Setup tour not finished and Driftwood isn't the home screen: Driftwood to the front once this car start, in
            // Park only (icc/HomeRecovery.kt). Nothing once the tour is done; ICC only (the head unit's own launcher elsewhere).
            Step("home") { org.oceanlive.nova.icc.HomeRecovery.atServiceStart(c) { running } },
            // Pulse Companion restart counter: after N restarts, Driftwood re-enables itself (icc/PulseCompanion.kt).
            Step("companion") { org.oceanlive.nova.icc.PulseCompanion.atServiceStart(c) { running } },
            // Settings, "Start with the car": the owner's apps, in order, once per car start (icc/StartWithCar.kt).
            // Nothing unless the owner switched an app on.
            Step("start with the car") { org.oceanlive.nova.icc.StartWithCar.atServiceStart(c) { running } },
            // Regen braking level: the chosen one again at every car start, in Park (icc/RegenLevel.kt).
            Step("regen") { org.oceanlive.nova.icc.RegenLevel.start(c) },
            // the floating-buttons service (CoastPlay's SHOW/HIDE, the driving lock): back if Android didn't bind it again
            // after this process was restarted (an update, a crash or ANR kill); nothing when it runs or is switched off
            Step("buttons guard") { org.oceanlive.nova.icc.ButtonsGuard.check(c, "Driftwood started") },
            // the X in the car's own camera picture
            Step("camera cross", { org.oceanlive.nova.icc.CameraCrossRunner.stop() }) { org.oceanlive.nova.icc.CameraCrossRunner.start(c) },
            Step("turn camera") { org.oceanlive.nova.icc.TurnCamera.start(c) },     // Settings, off by default (icc/TurnCamera.kt)
            // Settings, "Sound" (media/CarSound.kt): the equalizer and where it plays, once, if the driver ever chose something. Only
            // while Fisker's launcher is hidden.
            Step("sound") { org.oceanlive.nova.media.CarSound.atServiceStart(c) },
            // Settings, Car buttons, "Button lights": the floating buttons' backlight level (icc/ButtonLightsRunner.kt), on
            // by default at 255; once the bridge answers, on change, after sleep and every 5 min. Never Demo.
            Step("button lights", { org.oceanlive.nova.icc.ButtonLightsRunner.stop() }) { org.oceanlive.nova.icc.ButtonLightsRunner.start(c) },
            // Settings, Car buttons, "Ambient lighting": the cabin's ambient lamps (icc/AmbientLightRunner.kt), on by default
            // at brightness 4 (0..15); sent and read back like the button lights. Never Demo.
            Step("ambient light", { org.oceanlive.nova.icc.AmbientLightRunner.stop() }) { org.oceanlive.nova.icc.AmbientLightRunner.start(c) },
            // Settings, "Open the vents again when the car starts" (icc/VentsAtStart.kt): off by default, nothing sent then.
            Step("vents", { org.oceanlive.nova.icc.VentsAtStartRunner.stop() }) { org.oceanlive.nova.icc.VentsAtStartRunner.start(c) },
            // "Automatic brightness" (icc/ScreenLight.kt): the screens by the car's light sensor, where Fisker's launcher is gone,
            // which did it before; on by default. Never Demo.
            Step("brightness", { org.oceanlive.nova.icc.ScreenLightRunner.stop() }) { org.oceanlive.nova.icc.ScreenLightRunner.start(c) },
            // "Theme Android Settings" (icc/DarkSettings.kt): Android's own Settings dark with a dark look, by two add-ons
            // installed in Park; on by default. Not in a safe start.
            Step("dark settings", { org.oceanlive.nova.icc.DarkSettingsRunner.stop() }) { if (!paused) org.oceanlive.nova.icc.DarkSettingsRunner.start(c) },
            // Settings, Car buttons, "Screen orientation": the centre screen turned to the owner's orientation after every start
            // and wake (icc/ScreenAtStart.kt), Park only. "Leave as is" by default (nothing sent then); never Demo.
            Step("screen orientation", { org.oceanlive.nova.icc.ScreenAtStartRunner.stop() }) { org.oceanlive.nova.icc.ScreenAtStartRunner.start(c) },
        )
        // the reverse bridge on known Wi-Fi
        steps += Step("reverse bridge", { org.oceanlive.nova.icc.ReverseAuto.stop(c) }) { org.oceanlive.nova.icc.ReverseAuto.start(c) }
        // Read-only recorders on background threads (they only read Hub/Obd, never send to the car); once per process.
        steps += listOf(
            Step("what's new") { org.oceanlive.nova.ui.WhatsNew.start(c) },          // one line on Home after an update
            Step("12 V guard") { org.oceanlive.nova.car.Battery12VGuard.start(c) },  // the 12 V battery guard
            Step("trips") { org.oceanlive.nova.car.TripLog.start(c) },               // trips and charging history
            Step("chargers") { org.oceanlive.nova.network.OceanNetwork.start(c) },   // how chargers worked for other Oceans (test builds, off until switched on)
            Step("routes") { org.oceanlive.nova.car.TripRoutes.start(c) },           // their routes, only while the owner shares them
        )
        // What was left open as the driver gets out, and the car's health once per start
        if (icc) steps += listOf(
            Step("left open") { org.oceanlive.nova.icc.OpenWatch.start(c) },
            Step("car health") { org.oceanlive.nova.car.HealthWatch.start(c) },
        )
        return steps
    }

    private val shutdownReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { events.offer(Event.Cmd(Command.ShuttingDown)) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        running = false
        up = false
        runCatching { unregisterReceiver(shutdownReceiver) }
        starting.stop()
        loop?.interrupt()
        Hub.sink = null
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_link), NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_nova)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.link_running))
            .setOngoing(true)
            .build()
        // The typed form is API 29+; the Ocean ICC (test installs) is Android 8.1 (API 27).
        if (android.os.Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
    }

    /** One UART with a Nova link: the supervisor's, or (SuperNova) the nRF9151's. */
    private inner class Port(val id: Int, val path: () -> String?, val baud: Int, val onOpen: () -> Unit = {}) {
        var out: FileOutputStream? = null
        private var input: FileInputStream? = null
        private var reader: Thread? = null
        /** Counts openings and closings, so events still queued from an earlier reader can be told apart. */
        var gen = 0
            private set
        var retryAt = 0L
        var error: String? = null
        /** Failed tries in a row (UartRetry: the next wait doubles up to a cap; reset on success and "reconnect"). */
        private var failures = 0
        /** The last failure kind that was logged: the same failure again is not logged again (log once). */
        private var lastLogged: UartRetry.Kind? = null
        /** When the port last opened: a reader that dies at once counts as a failure, not a fresh start. */
        private var openedAt = 0L
        /** Whether the open has held past [UartRetry.STABLE_MS]: only then the failure count and log-once state reset. */
        private var stable = true

        fun write(b: ByteArray) {
            runCatching { out?.write(b) }
        }

        fun close() {
            runCatching { input?.close() }
            runCatching { out?.close() }
            input = null
            out = null
            gen++
            reader?.interrupt()
            reader = null
        }

        /** "Save and reconnect" in Settings: try at once, and log the next failure again. */
        fun reset() { close(); retryAt = 0; failures = 0; lastLogged = null; stable = true }

        /** Called every loop: once an open has held past [UartRetry.STABLE_MS], it counts as a real success. */
        fun settle(now: Long) {
            if (stable || out == null || now - openedAt < UartRetry.STABLE_MS) return
            stable = true
            if (failures > 0) Log.i(TAG, "${path() ?: "?"} open and steady after $failures failed tries")
            failures = 0; lastLogged = null
        }

        private fun failed(now: Long, kind: UartRetry.Kind, why: String, e: Throwable?) {
            failures++
            retryAt = now + UartRetry.delayMs(failures, retryCap)
            error = why
            if (UartRetry.shouldLog(kind, lastLogged)) {
                // a stack trace only the first time anything is logged for this port; later changes are one line
                if (lastLogged == null && e != null) Log.w(TAG, "can't open: $why (retrying with back-off)", e)
                else Log.w(TAG, "can't open: $why (retrying with back-off)")
                lastLogged = kind
            }
        }

        /** The reader stopped (the device went away): try again soon, with back-off if it keeps dying at once. */
        fun readerDied(now: Long) {
            settle(now)
            close()
            if (!stable) failed(now, UartRetry.Kind.READER_DIED, "${path() ?: "?"}: closed right after opening", null)
            else retryAt = now + 1000
        }

        fun open(now: Long) {
            close()
            val p = path() ?: run { retryAt = now + UartRetry.FIRST_MS; return }
            // no device (the ICC and the AI box never have the supervisor UART): no stty, no exception, no stack trace
            if (!File(p).exists()) { failed(now, UartRetry.Kind.MISSING, "$p: not present", null); return }
            try {
                Uart.configure(p, baud)
                val i = FileInputStream(File(p))
                out = FileOutputStream(File(p))
                input = i
                val g = gen
                reader = Thread({
                    val buf = ByteArray(1024)
                    try {
                        while (running) {
                            val n = i.read(buf)
                            if (n < 0) break
                            if (n > 0) events.offer(Event.Bytes(id, g, buf.copyOf(n), n))
                        }
                    } catch (_: Exception) {
                    }
                    events.offer(Event.ReaderDied(id, g))
                }, "nova-uart-$id").apply { isDaemon = true; start() }
                error = null
                openedAt = now
                // failures and log-once reset only when the open holds (settle): a reader that dies at once keeps
                // backing off and isn't logged again every cycle
                stable = false
                onOpen()
            } catch (e: Exception) {
                close()
                failed(now, UartRetry.kindOf(e), "$p: ${e.message}", e)
            }
        }
    }

    private fun run() {
        val prefs = Prefs(this)
        val signals = Signals(Signals.ocean)
        val dev = DevAccess(this) { tokens -> events.offer(Event.Cmd(Command.Tokens(tokens))) }
        var lastDevTick = 0L
        var lastUpdateTick = 0L
        val updater = org.oceanlive.nova.update.Updater(this, role = "box") { target, image ->
            events.offer(Event.Cmd(Command.Flash(target, image)))
        }
        lateinit var session: Session
        lateinit var nrf: Session
        lateinit var sup: Port
        sup = Port(0, { prefs.uart }, Prefs.BAUD) {
            // ask for the frames the dashboard decodes
            for ((bus, f) in signals.filters) session.request(Msg.CAN_FILTER, Build.canFilter(bus, f))
            CarSource.novaPortOpened(this)
        }
        // SuperNova only: the nRF9151's own Nova link (SMARC SER2)
        val nrfPort = Port(1, { if (prefs.product == "supernova") prefs.nrfUart else null }, Prefs.BAUD)
        session = Session(
            send = sup::write,
            firmware = "nova-app ${BuildConfigInfo.version(this)}",
            onState = { Hub.box = it; if (CarSource.current.value == Source.NOVA) Hub.setState(it) },
            onCan = { frames ->
                val tap = frames.filter { it.bus == Msg.BUS_TAP_CAN || it.bus == Msg.BUS_TAP_SERIAL }
                if (tap.isNotEmpty()) Hub.addTap(tap)
                if (signals.feed(frames, SystemClock.elapsedRealtime()) && CarSource.current.value == Source.NOVA) Hub.setSignals(signals.snapshot())
            },
            onShutdown = { Power.shutdown(this) { session.shutdownWanted } },
            onBootHello = { h -> dev.maybeCheckIn(session.state, h, force = true) },
        )
        nrf = Session(
            send = nrfPort::write,
            firmware = "nova-app ${BuildConfigInfo.version(this)}",
            onState = Hub::setNrfState,
            onBootHello = { h -> dev.maybeCheckIn(session.state, h, force = true) },
            linkTimeoutMs = Session.NRF_LINK_TIMEOUT_MS,
        )
        nrf.wantsNova = false // the nRF9151 has no say over the screen
        session.wantsNova = prefs.novaAtStart
        Hub.setWantsNova(prefs.novaAtStart)
        val ports = listOf(sup, nrfPort)
        val sessions = listOf(session, nrf)

        // One look at everything. What goes wrong in it is logged and the loop carries on: without it there is no
        // heartbeat (the factory picture comes back) and no car data until the app is started again.
        fun step() {
            val now = SystemClock.elapsedRealtime()
            for (p in ports) if (p.out == null && now >= p.retryAt) p.open(now)
            for (p in ports) p.settle(now)
            Hub.setLinkError(sup.error)
            // 20 ms only while a port is open (its session needs ticking); with none open (the ICC, the AI box: no UART)
            // wait for the next retry, at most 1 s, instead of waking 50 times a second for nothing. Bytes and commands
            // still wake the loop at once.
            val waitMs = UartRetry.pollWaitMs(ports.any { it.out != null }, now, ports.minOf { it.retryAt })
            when (val e = try { events.poll(waitMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null }) {
                is Event.Bytes -> if (e.gen == ports[e.port].gen) sessions[e.port].receive(e.data, e.len, now)
                is Event.Cmd -> when (val c = e.c) {
                    is Command.WantsNova -> session.wantsNova = c.on
                    is Command.TapControl -> session.request(Msg.TAP_CTL, Build.tapCtl(c.bits))
                    Command.Reopen -> { for (p in ports) p.reset(); for (s in sessions) s.portClosed() }
                    is Command.Tokens -> { session.deliverTokens(c.tokens); nrf.deliverTokens(c.tokens) }
                    is Command.Flash -> try {
                        (if (c.target == Msg.TARGET_NRF) nrf else session).flash(c.target, c.image, now) { ok, why -> updater.flashed(c.target, ok, why) }
                    } catch (e: Exception) {
                        Log.w(TAG, "flash", e)
                        updater.flashed(c.target, false, e.message ?: "couldn't start")
                    }
                    is Command.Pair -> nrf.request(Msg.NRF_PAIR, c.publicKey)
                    Command.ShuttingDown -> session.shuttingDownNow()
                }
                is Event.ReaderDied -> if (e.gen == ports[e.port].gen) { ports[e.port].readerDied(now); sessions[e.port].portClosed() }
                null -> Unit
            }
            session.clusterWanted = Hub.clusterWanted.value
            session.clusterFrameAt = Hub.clusterFrameAt
            // also with the port closed (nothing goes out then): the link times out and an update gives up
            for (s in sessions) s.tick(SystemClock.elapsedRealtime())
            // a signal that isn't heard any more is taken back: its last value would pass for the car's now
            if (signals.expire(SystemClock.elapsedRealtime()) && CarSource.current.value == Source.NOVA) Hub.setSignals(signals.snapshot())
            if (now - lastUpdateTick > 5_000) {
                lastUpdateTick = now
                try { updater.tick(session.state, session.flasher != null || nrf.flasher != null, nrf.state) }
                catch (e: Exception) { Log.w(TAG, "updater", e) }
            }
            if (now - lastDevTick > 60_000) {
                lastDevTick = now
                session.state.bootHello?.let { dev.maybeCheckIn(session.state, it) }
                session.state.cardBootHello?.let { dev.maybeCheckIn(session.state, it) }
                nrf.state.bootHello?.let { dev.maybeCheckIn(session.state, it) }
            }
        }
        while (running) {
            try { step() } catch (e: Exception) {
                Log.w(TAG, "link loop", e)
                SystemClock.sleep(200)      // not a busy loop if it goes wrong every time
            }
        }
        for (p in ports) p.close()
    }

    companion object {
        private const val TAG = "NovaService"
        private const val CHANNEL = "link"

        /** It runs already: MainActivity and the boot receiver both ask for it at a car start. */
        @Volatile private var up = false

        fun start(context: Context) {
            if (!up) ServiceStart.start(context, Intent(context, NovaService::class.java))
        }
    }
}
