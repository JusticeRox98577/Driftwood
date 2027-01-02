package org.oceanlive.nova.icc

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.oceanlive.nova.media.Media
import org.oceanlive.nova.message.MessageIcon.CLIMATE
import org.oceanlive.nova.message.MessageIcon.VOLUME

/**
 * Runs the car's buttons (icc/CarButtons.kt) while Driftwood's service runs on the ICC and the car is on (screens
 * interactive, the head unit's ignition not off): a small poller thread reads the 13 button properties in ONE
 * batched, read-only bridge request per tick (VhalBridge.readBatchInto, prepared once; ~6-7 a second when idle,
 * ~12 a second for 2 s after any press), and the press logic decides what fires. Without the bridge (every car but
 * the owner's, the car asleep) it checks again every 0.5-2 s (CarButtons.backoffMs), and at once when any other
 * bridge call gets an answer, and does nothing else. It starts asking as soon as the service starts.
 *
 * What a press does:
 *  - fan: VhalBridge.writeClimate (ClimateControl's recipe and limits, the same path as the climate strip's buttons),
 *    off the poller thread, one at a time; the result shows on the climate display strip ("Fan 3 of 7").
 *  - temperature: ClimateControl.setTemp (VhalBridge.writeTemp): confirmed in the car, any gear like the fan.
 *  - volume: the amplifier's volume (VhalBridge.writeVolume, ICC_MAIVOLSET 0..40, any gear: icc/AmpVolume.kt), one
 *    step from its last reading (AMP_MAIVOLSETSTS) or the value just sent; "Volume 11" on the strip. Without the
 *    bridge: Android's media volume (AudioManager, STREAM_MUSIC) as before.
 *  - tracks: Driftwood's own player while it is playing or was the last to, else the media session that plays or last did
 *    (CarButtons.sessionScore), else a media key.
 *  - home: Driftwood's home screen to the front; held: the centre screen turns (ScreenRotator, Park only).
 * The car's keys (volume roller, left scroll wheel, left pad, wheel presses: icc/CarKeys.kt) come through [onKey] while one
 * of Driftwood's windows has the key focus, and from the car's log ([onLogKey]) over any other app; each press does the
 * same action, once (icc/CarKeyOnce.kt).
 * Presses are acted on at once: a held button's repeat is dropped while a write is still in flight, and a repeat that
 * waited is dropped as stale (CarButtons.admit / stale), so nothing old is ever sent after the owner lets go.
 * Nothing here writes anything else, and the poller's reads are only CarButtons.PROPS.
 */
object CarButtonsRunner {
    private const val TAG = "CarButtons"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var thread: Thread? = null
    @Volatile private var app: Context? = null
    @Volatile private var config: CarButtons.Config = CarButtons.DEFAULTS
    private val engine = CarButtons.Engine()
    /**
     * What presses send, one at a time and never on the poller (a write takes ~100-200 ms). [queued]: presses waiting or
     * running (CarButtons.admit); [askedAt]: when the one that runs was made (elapsedRealtime; the worker's alone).
     */
    private class Lane(name: String) {
        val worker = Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }
        val queued = AtomicInteger(0)
        var askedAt = 0L
    }
    /** Fan and temperature; the volume has one of its own, so that it waits for neither of them. */
    private val air = Lane("car-buttons-climate")
    private val loud = Lane("car-buttons-volume")

    /** What Settings, Car buttons shows live: the buttons held now (bit i = CarButtons.BUTTONS[i]), the last press. */
    private val heldState = MutableStateFlow(0)
    val held: StateFlow<Int> get() = heldState
    private val lastState = MutableStateFlow<String?>(null)
    val last: StateFlow<String?> get() = lastState
    private val statusState = MutableStateFlow("Not started")
    val status: StateFlow<String> get() = statusState
    /** [status] while the bridge answers and presses are acted on. */
    const val LISTENING = "Listening"
    /** Learn mode: the last button property or key Driftwood saw pressed (whatever it does, Nothing included). */
    private val seenState = MutableStateFlow<CarKeys.Seen?>(null)
    val seen: StateFlow<CarKeys.Seen?> get() = seenState

    private fun prefs(c: Context) = c.getSharedPreferences("nova", Context.MODE_PRIVATE)

    fun enabled(c: Context): Boolean = prefs(c).getBoolean(CarButtons.ENABLED_KEY, true)
    /** The owner's switch in Settings: the owner's choice from then on (FiskerLauncher.defaultMayAct). */
    fun setEnabled(c: Context, on: Boolean) { prefs(c).edit().putBoolean(CarButtons.ENABLED_KEY, on).apply() }
    /** The same switch from CoastPlay (icc/SettingsProvider.kt): on is the default again, not the owner's choice. */
    fun setEnabledByCoastPlay(c: Context, on: Boolean) {
        val e = prefs(c).edit()
        CarButtons.savedFromCoastPlay(on)?.let { e.putBoolean(CarButtons.ENABLED_KEY, it) } ?: e.remove(CarButtons.ENABLED_KEY)
        e.apply()
    }

    /** Whether a press on the car's Home button opens Driftwood now: the buttons are read and followed, and it has that job. */
    fun opensHome(c: Context): Boolean = thread?.isAlive == true && enabled(c) && config.pushes[CarButtons.Button.HOME] == CarButtons.Action.HOME &&
        FiskerLauncher.defaultMayAct(prefs(c).contains(CarButtons.ENABLED_KEY), ClimateOverlay.launcher.value) && VhalBridge.lately()

    /** Stricter than [opensHome], for a view nothing else leads out of: Home's own value was read a moment ago too. */
    fun homeWorks(c: Context): Boolean = statusState.value == LISTENING && enabled(c) && SystemClock.elapsedRealtime() - homeReadAt <= HOME_READ_MS &&
        config.action(CarButtons.Button.HOME, CarButtons.UP) == CarButtons.Action.HOME
    /** When the Home button's own value was last read: a bridge may answer everything else. */
    @Volatile private var homeReadAt = Long.MIN_VALUE / 2
    private const val HOME_READ_MS = 8_000L

    /** The owner's saved choices. */
    fun load(c: Context): CarButtons.Config {
        val all = prefs(c).all
        val saved = HashMap<String, String?>()
        for ((k, v) in all) if (k.startsWith(CarButtons.PREFIX)) saved[k] = v?.toString()
        return CarButtons.fromSaved(saved)
    }

    /**
     * Held while the choices are read or saved: Settings and SettingsProvider (binder threads) both do, and a read that
     * overlaps a save must not put the old choices back into [keys].
     */
    private val choicesLock = Any()

    /** Runs [block] (a read, then saves) with no other save in between. */
    fun <T> changing(block: () -> T): T = synchronized(choicesLock, block)

    /** Saves [cfg]; with [was], only what differs from it (another app changed something: the rest isn't the owner's choice). */
    fun save(c: Context, cfg: CarButtons.Config, was: CarButtons.Config? = null) = synchronized(choicesLock) {
        val e = prefs(c).edit()
        for ((k, v) in CarButtons.toSaved(cfg, was)) e.putString(k, v)
        e.apply()
        config = cfg
    }

    // ---- key events (icc/CarKeys.kt) ----

    @Volatile private var keys: CarKeys.Config? = null

    fun loadKeys(c: Context): CarKeys.Config = synchronized(choicesLock) {
        val saved = HashMap<String, String?>()
        for ((k, v) in prefs(c).all) if (k.startsWith(CarKeys.PREFIX)) saved[k] = v?.toString()
        CarKeys.fromSaved(saved).also { keys = it }
    }

    fun saveKeys(c: Context, cfg: CarKeys.Config) = synchronized(choicesLock) {
        val e = prefs(c).edit()
        for (k in prefs(c).all.keys) if (k.startsWith(CarKeys.PREFIX)) e.remove(k)
        for ((k, v) in CarKeys.toSaved(cfg)) e.putString(k, v)
        e.apply()
        keys = cfg
    }

    /** Keeps a press that comes both ways, as an event and in the car's log, to one act. */
    private val once = CarKeyOnce()

    /** The log's keys are followed on a thread of their own: Driftwood opening a page keeps the main one busy for a second. */
    private val keyThread by lazy { Handler(android.os.HandlerThread("car-keys").apply { start() }.looper) }
    /** [e] from the car's log (any thread), handled in the order it came. */
    internal fun postLogKey(c: Context, e: CarKeyLog.Event, at: Long, proven: Boolean) {
        keyThread.post { runCatching { onLogKey(c, e, at, proven) }.onFailure { keyLog("key ${e.code} from ${CarKeyLogReader.WHERE} failed: $it") } }
    }

    /**
     * One key event from an activity's dispatchKeyEvent or the car keys service (main thread), or passed on by CoastPlay
     * (SettingsProvider.call, a binder thread), sent at [eventTime]
     * (KeyEvent.getEventTime). Returns whether Driftwood took it: only codes mapped to an action (CarKeys.decide);
     * everything else goes on untouched, and with the car buttons switched off nothing is taken.
     */
    fun onKey(context: Context, code: Int, down: Boolean, repeatCount: Int, where: String = context.javaClass.simpleName, eventTime: Long = 0L): Boolean {
        val c = context.applicationContext
        if (app == null) app = c
        val (at, near) = CarKeyOnce.sentAt(eventTime, SystemClock.uptimeMillis(), SystemClock.elapsedRealtime())
        return once.window(code, down, repeatCount, at, near) { r -> hand(c, where, code, down, r, repeatCount) }
    }

    /**
     * One key line of the car's log, written at [at] since boot ([postLogKey]; [proven]: see CarKeyLogReader.takes).
     * The same path as [onKey]; while Driftwood has the focus the event itself comes, and this waits for it.
     */
    internal fun onLogKey(c: Context, e: CarKeyLog.Event, at: Long, proven: Boolean) {
        if (app == null) app = c
        val waits = once.log(e.code, e.down, e.repeat, at, KeyFocus.held.value,
            may = { CarKeyLogReader.takes(c, e.code, (keys ?: loadKeys(c)).action(e.code), proven) },
        ) { r -> hand(c, CarKeyLogReader.WHERE, e.code, e.down, r, e.repeat) } ?: return
        keyThread.postDelayed({
            once.settle(e.code, waits, CarKeyOnce.actsAlone(KeyFocus.held.value, KeyFocus.changedAtMs, at)) { down, r ->
                hand(c, CarKeyLogReader.WHERE, e.code, down, r, e.repeat)
            }
        }, CarKeyOnce.WAIT_MS)
    }

    /** One event of a press into the key path, whichever way it came; [sent]: the repeat count the car gave. */
    private fun hand(c: Context, where: String, code: Int, down: Boolean, repeat: Int, sent: Int): Boolean {
        if (down && repeat == 0) seenState.value = CarKeys.Seen.Key(code)
        return keyPath(c).on(where, code, down, repeat, sent)
    }

    /** Debug lines of the key path and the volume steps (adb logcat -s CarKeys). */
    internal fun keyLog(m: String) { runCatching { android.util.Log.d(CarKeys.TAG, m) } }

    /**
     * What the last track buttons did, and volumes the car didn't keep, with the time since boot: in [keyLog] and, in memory
     * only, for the Media sources check (ui/AdbScreen.kt), which the owner sends.
     */
    private val notes = ArrayDeque<String>()
    private const val NOTES = 30
    private fun note(m: String) {
        keyLog(m)
        synchronized(notes) { while (notes.size >= NOTES) notes.removeFirst(); notes.addLast("${SystemClock.elapsedRealtime() / 100 / 10.0} s: $m") }
    }
    fun lastNotes(): List<String> = synchronized(notes) { notes.toList() }

    /** Each held key's choice from its first down to its up, and the stages after it (CarKeys.Path). */
    @Volatile private var path: CarKeys.Path? = null
    private fun keyPath(c: Context): CarKeys.Path = path ?: synchronized(this) {
        path ?: CarKeys.Path(
            enabled = { enabled(c) },
            config = { keys ?: loadKeys(c) },
            mediaToInApp = {
                val inApp = org.oceanlive.nova.bb.InApp
                CarButtons.mediaToInApp(inApp.mode != org.oceanlive.nova.bb.InApp.EXTERNAL, inApp.playing)
            },
            log = ::keyLog,
            fire = { code, a, repeat -> fireAction(c, CarKeys.label(code), a, repeat) },
            bridgeUp = { VhalBridge.lately() },
            steering = { code, down, repeat -> SteeringAdjustRunner.keys.on(code, down, repeat) },
            call = { code, down, repeat -> CallKeys.on(c, code, down, repeat) },
        ).also { path = it }
    }

    /** Starts the poller (once; NovaService on the ICC). */
    @Synchronized fun start(context: Context) {
        val c = context.applicationContext
        CarKeyLogReader.start(c)                 // the keys over other apps, from the car's log (once, like this)
        if (thread?.isAlive == true) return
        app = c
        config = load(c)
        watchLauncher(c)
        // a "not answering" cached earlier in this process (the bridge was down, then re-started) is not trusted:
        // the poller's first tick asks the bridge itself
        runCatching { VhalBridge.recheck() }
        // whether Fisker's launcher (which acts on the same buttons) is shown: the defaults wait for the answer
        if (ClimateOverlay.launcher.value == null) runCatching { ClimateOverlay.refreshLauncher(c) }
        val gen = ++generation
        thread = Thread({ loop(c, gen) }, "car-buttons").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1; start() }
    }

    /**
     * Fisker's launcher hidden, brought back or switched off, by whoever (a shell, a car update): it handles the same buttons
     * and keys, so whether they are Driftwood's is looked at again at once. The climate bar on screen stays when it comes
     * back, as after Settings' own "Bring back" (Fisker's returns with the screen's restart).
     */
    private val launcherWatch = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) {
            if (i.data?.schemeSpecificPart != FiskerLauncher.PACKAGE) return
            DriveLog.add("Fisker's launcher: ${i.action?.substringAfterLast('.')}")
            ClimateOverlay.refreshLauncher(c, keepBar = true)
        }
    }

    private fun watchLauncher(c: Context) {
        runCatching { c.unregisterReceiver(launcherWatch) }                       // never twice
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(c, launcherWatch, android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_PACKAGE_ADDED); addAction(android.content.Intent.ACTION_PACKAGE_REMOVED)
                addAction(android.content.Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package")
            }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { keyLog("Fisker's launcher isn't watched: $it") }
    }

    /** Counts the pollers: one from before a [stop] that missed its interrupt ends by itself, never two at once. */
    @Volatile private var generation = 0

    @Synchronized fun stop() {
        generation++
        CarKeyLogReader.stop()
        app?.let { c -> runCatching { c.unregisterReceiver(launcherWatch) } }
        thread?.interrupt(); thread = null
        statusState.value = "Stopped"
    }

    /** Whether the car is on for the buttons: screens interactive, the head unit's ignition not off (unknown: on). */
    internal fun carOn(c: Context): Boolean {
        val interactive = runCatching { (c.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive }.getOrNull()
        val ignition = runCatching { org.oceanlive.nova.CarFeed.lastHeadUnitVehicle().first?.ignition }.getOrNull()
        return CarButtons.carOn(interactive, ignition)
    }

    /** Which camera view the car sends (GatedWrites.viewSent), read with the buttons every [VIEW_MS]. */
    private val VIEW by lazy { listOf(GatedWrites.VIEW_SHOWN, GatedWrites.VIEW_STATUS).map { VhalProps.byName.getValue(it) } }
    private const val VIEW_MS = 1_000L
    @Volatile private var viewNow = 0
    @Volatile private var viewAt = Long.MIN_VALUE / 2
    /** That view, if it was read in the last [ms]; else null. */
    fun viewSent(ms: Long): Int? = viewNow.takeIf { SystemClock.elapsedRealtime() - viewAt in 0..ms }

    private fun loop(c: Context, gen: Int) {
        val n = CarButtons.BUTTONS.size
        val raw = IntArray(n)
        val replies = arrayOfNulls<String>(n)
        val batch = VhalBridge.prepareBatch(CarButtons.PROPS)
        // now and then with which camera view the car sends: two lines more on a connection that is made anyway
        val more = VhalBridge.prepareBatch(CarButtons.PROPS + VIEW)
        val moreRaw = IntArray(n + VIEW.size); val moreReplies = arrayOfNulls<String>(n + VIEW.size)
        var moreAt = Long.MIN_VALUE / 2; var moreFailed = 0; var moreLast = false
        if (batch == null) { statusState.value = "Stopped (button list refused)"; return }
        var failures = 0
        var lastActiveAt: Long? = null
        val sink = CarButtons.Sink { b, dir, action, repeat -> fire(c, b, dir, action, repeat) }
        try {
            while (!Thread.currentThread().isInterrupted && gen == generation) {
                if (!enabled(c)) { statusState.value = "Off"; engine.reset(); publishHeld(0); Thread.sleep(2_000); continue }
                // Fisker's launcher (and its input service) shown: it acts on these same buttons, so by default
                // Driftwood leaves them to it (both acting would double each step and turn the screen twice). The owner
                // switching "Use the car's buttons" in Settings saves the choice, and then Driftwood acts as well
                // (CoastPlay switching it on doesn't: CarButtons.savedFromCoastPlay).
                if (!FiskerLauncher.defaultMayAct(prefs(c).contains(CarButtons.ENABLED_KEY), ClimateOverlay.launcher.value)) {
                    val notYet = ClimateOverlay.launcher.value == null
                    statusState.value = if (notYet) "Looking for Fisker's launcher"
                        else "Left to Fisker's launcher while it is shown (switch Use the car's buttons off and on to use them anyway)"
                    engine.reset(); publishHeld(0); Thread.sleep(if (notYet) 250 else 2_000); continue
                }
                if (!carOn(c)) {
                    statusState.value = "Car off: paused"; engine.reset(); publishHeld(0); lastActiveAt = null
                    Thread.sleep(CarButtons.CAR_OFF_MS); continue
                }
                val t0 = SystemClock.elapsedRealtime()
                if (!VhalBridge.available()) {
                    failures++; engine.reset(); publishHeld(0)
                    statusState.value = "Waiting for the vehicle-data bridge"
                    backOff(CarButtons.absentBackoffMs(failures)); continue
                }
                val withView = more != null && moreFailed < 2 && t0 - moreAt >= VIEW_MS
                val ok = if (!withView) VhalBridge.readBatchInto(batch, replies, raw) else {
                    moreAt = t0
                    VhalBridge.readBatchInto(more, moreReplies, moreRaw).also { got ->
                        moreRaw.copyInto(raw, 0, 0, n)
                        if (got > 0) GatedWrites.viewSent(moreRaw[n].takeIf { it != CarButtons.UNREAD }, moreRaw[n + 1].takeIf { it != CarButtons.UNREAD })?.let { viewNow = it; viewAt = t0 }
                    }
                }
                // a car that leaves the camera's question open mustn't lose its buttons over it: asked again without, at once
                if (withView && ok <= 0) { moreLast = true; continue }
                if (withView) moreFailed = 0 else if (moreLast && ok > 0) moreFailed++
                moreLast = false
                if (ok <= 0) {
                    failures++
                    statusState.value = "Bridge not answering"
                    backOff(CarButtons.backoffMs(failures)); continue
                }
                if (failures != 0) { failures = 0 }
                if (statusState.value != LISTENING) statusState.value = LISTENING
                if (raw[CarButtons.Button.HOME.ordinal] != CarButtons.UNREAD) homeReadAt = t0
                engine.tick(raw, t0, config, sink)
                var bits = 0
                for (i in 0 until n) {
                    if (raw[i] != 0 && raw[i] != CarButtons.UNREAD) lastActiveAt = t0
                    if (engine.held(i) != CarButtons.NONE) bits = bits or (1 shl i)
                }
                // learn mode: a button newly held (Nothing included)
                val fresh = bits and heldState.value.inv()
                if (fresh != 0) seenState.value = CarKeys.Seen.Prop(CarButtons.BUTTONS[Integer.numberOfTrailingZeros(fresh)])
                publishHeld(bits)
                val spent = SystemClock.elapsedRealtime() - t0
                val tick = CarButtons.tickMs(t0, lastActiveAt)
                if (spent < tick) Thread.sleep(tick - spent)
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            runCatching { android.util.Log.w(TAG, "car buttons stopped", e) }
            if (gen == generation) statusState.value = "Stopped (error)"
        }
    }

    /**
     * Waits [waitMs] (CarButtons.backoffMs, or absentBackoffMs with no bridge at all), but stops as soon as another bridge call (the strip, a screen, Check
     * again) got an answer while the bridge was down: the bridge is back, so the buttons work again at once. If the
     * bridge was already up (it answers, but every button reads as an error) the full wait runs
     * (CarButtons.backoffEndsEarly).
     */
    private fun backOff(waitMs: Long) {
        val until = SystemClock.elapsedRealtime() + waitMs
        val slice = CarButtons.backoffSliceMs(waitMs)
        val wasUp = VhalBridge.availableCached() == true
        while (true) {
            val left = until - SystemClock.elapsedRealtime()
            if (left <= 0) return
            Thread.sleep(minOf(left, slice))
            if (CarButtons.backoffEndsEarly(wasUp, VhalBridge.availableCached())) return
        }
    }

    private fun publishHeld(bits: Int) { if (heldState.value != bits) heldState.value = bits }

    private fun fire(c: Context, b: CarButtons.Button, dir: Int, a: CarButtons.Action, repeat: Boolean) {
        if (SteeringAdjust.holdsButton(b, SteeringAdjustRunner.adjusting)) return
        fireAction(c, b.label, a, repeat)
    }

    private fun fireAction(c: Context, what: String, a: CarButtons.Action, repeat: Boolean) {
        if (!repeat) lastState.value = "$what: ${a.label}"
        when (a) {
            CarButtons.Action.NOTHING -> {}
            CarButtons.Action.VOLUME_UP -> volume(+1, repeat) { v, m -> ClimateOverlay.volumeShown(v, m) }
            CarButtons.Action.VOLUME_DOWN -> volume(-1, repeat) { v, m -> ClimateOverlay.volumeShown(v, m) }
            CarButtons.Action.NEXT_TRACK -> media(c, KeyEvent.KEYCODE_MEDIA_NEXT)
            CarButtons.Action.PREVIOUS_TRACK -> media(c, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            CarButtons.Action.PLAY_PAUSE -> media(c, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            CarButtons.Action.HOME -> main.post {
                runCatching { org.oceanlive.nova.ui.openDriftwoodAt(c, org.oceanlive.nova.ui.Tab.HOME, null) }
            }
            CarButtons.Action.DRIVER_WARMER -> temp(true, +1, repeat)
            CarButtons.Action.DRIVER_COOLER -> temp(true, -1, repeat)
            CarButtons.Action.PASSENGER_WARMER -> temp(false, +1, repeat)
            CarButtons.Action.PASSENGER_COOLER -> temp(false, -1, repeat)
            CarButtons.Action.FAN_UP -> fan(+1, repeat)
            CarButtons.Action.FAN_DOWN -> fan(-1, repeat)
            CarButtons.Action.ROTATE_SCREEN -> ScreenRotator.toggle(c)
            CarButtons.Action.CAR_VOICE -> main.post { runCatching { org.oceanlive.nova.ui.VoiceUi.carKey(c) } }
        }
    }

    // ---- media ----

    private fun audio(c: Context) = c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    @Volatile private var pendingVol: Int? = null
    @Volatile private var pendingVolAt = 0L

    /**
     * One volume step ([dir] +1 louder, -1 quieter), shared by every volume action (the volume roller, the left scroll
     * wheel, the floating buttons' VOLUME actions, the climate strip's speaker): the amplifier's volume through
     * VhalBridge.writeVolume (any gear, 0..40, one step from the last reading or the value just sent: AmpVolume.plan),
     * "Volume 11" on the strip. Without the bridge: Android's media volume, as before. [done] gets the new level and
     * the maximum (worker thread; nulls when nothing is known). [repeat]: a held key's repeat. Presses that come while one
     * is being sent go out together after it ([roll]); true for those too.
     */
    fun volume(dir: Int, repeat: Boolean = false, done: (Int?, Int?) -> Unit = { _, _ -> }): Boolean {
        val c = app
        if (AmpVolume.inCall(c)) {
            if (repeat) return task(loud, true) { phoneVolume(c, dir, 1, done) }
            if (!phoneRoll.press(dir)) return true
            val taken = task(loud) {
                val steps = phoneRoll.take()
                if (steps != 0) phoneVolume(c, Integer.signum(steps), kotlin.math.abs(steps), done)
            }
            if (!taken) phoneRoll.take()
            return taken
        }
        if (repeat) return task(loud, true) { volumeStep(dir, 1, true, done) }
        if (!roll.press(dir)) return true                          // the one that waits takes it along
        val taken = task(loud) { roll.take().let { n -> if (n != 0) volumeStep(Integer.signum(n), Math.abs(n), false, done) } }
        if (!taken) roll.take()
        return taken
    }
    private val phoneRoll = AmpVolume.Roll()

    /** The level last sent in a call, and when: the car tells it only half a second later, and the next click goes on from it. */
    private var callSent: Int? = null
    private var callSentAt = 0L

    private fun phoneVolume(c: Context?, dir: Int, presses: Int, done: (Int?, Int?) -> Unit): Int? {
        val now = SystemClock.elapsedRealtime()
        val sent = callSent?.takeIf { now - callSentAt in 0..CarButtons.PENDING_MS }
        val plan = AmpVolume.plan(if (sent == null) AmpVolume.phoneLevel() else null, sent, now - callSentAt, dir, presses)
        if (!AmpVolume.inCall(c)) return null
        if (plan is AmpVolume.Plan.Send && !phoneTo(c, plan.value)) { callSent = null; ClimateOverlay.flash(AmpVolume.note(AmpVolume.Plan.NotRead), c, icon = VOLUME); return null }
        val level = when (plan) {
            is AmpVolume.Plan.Send -> plan.value
            is AmpVolume.Plan.AtEnd -> plan.level
            else -> null
        }
        ClimateOverlay.flash(AmpVolume.note(plan), c, icon = VOLUME)
        done(level, AmpVolume.MAX)
        return level
    }

    private fun phoneTo(c: Context?, level: Int): Boolean =
        VhalBridge.callLevel(level) { AmpVolume.inCall(c) }.isOk.also { if (it) { callSent = level; callSentAt = SystemClock.elapsedRealtime() } }

    private val roll = AmpVolume.Roll()
    /** A step that took this long from the key to the car's answer is worth a line. */
    private const val SLOW_MS = 700L

    /** The amplifier's level as last read, and when that was asked for: a press goes by it (AmpVolume.ahead). */
    private class LevelRead(val level: Int?, val asked: Long)
    @Volatile private var levelRead: LevelRead? = null

    /**
     * A level didn't go through, or got no answer in time: the car may have taken it all the same. So nothing read or sent before
     * counts any more, and what is asked for right now may still be the old one: the next step asks the car.
     */
    private fun levelLost() { pendingVolAt = SystemClock.elapsedRealtime(); pendingVol = null; levelRead = null }

    /** The level a press starts from without asking for it, or null. */
    private fun levelAhead(now: Long): Int? = levelRead?.let { AmpVolume.ahead(it.level, it.asked, pendingVolAt.takeIf { t -> t != 0L }, now) }

    /** What a press has to know and nobody read lately, on one connection: the level, the mute, and whether the car takes writes now. */
    private fun readForPress(c: Context?) {
        val asked = SystemClock.elapsedRealtime()
        // a mute that never answers would hold each press up: left out, as the strip leaves it out
        val mute = !muteSilent(asked)
        val r = VhalBridge.readForPress(if (mute) PRESS else PRESS.filter { it.name != VhalBridge.WriteRules.MUTE_STATUS })
        val level = r.first()
        VhalBridge.flashRead(r.last())
        if (level is VhalBridge.Result.Ok) levelRead = LevelRead(AmpVolume.reading(level.value), asked)
        if (mute && c != null && asked - muteAt !in 0..CarButtons.PENDING_MS) tookMute(c, r[1], null, muteAt, asked)
        pressRead = level
    }
    private val PRESS by lazy { listOf(AmpVolume.STATUS, VhalBridge.WriteRules.MUTE_STATUS, VhalBridge.FLASH_FLAG).map { VhalProps.byName.getValue(it) } }
    /** The answer for the level in [readForPress], for the step that asked (the worker's alone). */
    private var pressRead: VhalBridge.Result? = null

    /** [presses] volume steps in direction [dir], as one level (worker thread). */
    private fun volumeStep(dir: Int, presses: Int, repeat: Boolean, done: (Int?, Int?) -> Unit) {
        val c = app
        val now = SystemClock.elapsedRealtime()
        if (AmpVolume.inCall(c)) return
        val up = VhalBridge.atHand()
        // the first notch in a while: all it has to know in one go, or nothing at all when the strip has just read it
        val fresh = pendingVol != null && now - pendingVolAt in 0..CarButtons.PENDING_MS
        pressRead = null
        if (up && !fresh && levelAhead(now) == null) readForPress(c)
        // louder while the speakers are off, whoever turned them off: they come back on, at the level they had (AmpMute.upUnmutes)
        if (dir > 0 && c != null) {
            if (up && offNow(c) && unmuteForUp(c, now, done)) return
            if (!up && muteState(c).muted) ClimateOverlay.flash(AmpMute.OFF_NO_BRIDGE, c, refresh = !repeat, icon = VOLUME)
        }
        val step = AmpVolume.step(dir, pendingVol, now - pendingVolAt, up, presses,
            read = { levelAhead(now)?.let { VhalBridge.Result.Ok("$it") } ?: pressRead?.takeIf { r -> r != VhalBridge.Result.Err(VhalBridge.NO_REPLY) } ?: VhalBridge.read(AmpVolume.STATUS) }, write = { if (AmpVolume.inCall(c)) VhalBridge.Result.Err("refused") else VhalBridge.writeVolume(it) })
        val took = SystemClock.elapsedRealtime() - loud.askedAt
        val line = "volume ${if (dir > 0) "+" else "-"}$presses${if (repeat) " (repeat)" else ""}: bridge ${if (up) "up" else "not answering"} -> $step, $took ms after the key"
        // a slow one is kept for the owner's report
        if (took >= SLOW_MS) note(line) else keyLog(line)
        when (step) {
            AmpVolume.Step.Android -> { pendingVol = null; repeat(presses - 1) { androidVolume(c, dir) { _, _ -> } }; androidVolume(c, dir, done) }
            is AmpVolume.Step.Shown -> {
                val plan = step.plan
                ClimateOverlay.flash(AmpVolume.note(plan), c, refresh = !repeat, icon = VOLUME)
                done((plan as? AmpVolume.Plan.AtEnd)?.level ?: (plan as? AmpVolume.Plan.OutOfRange)?.level, AmpVolume.MAX)
            }
            is AmpVolume.Step.Failed -> {
                levelLost()
                ClimateOverlay.flash("Volume: ${step.message}", c, refresh = !repeat, icon = VOLUME)
                done(null, AmpVolume.MAX)
            }
            is AmpVolume.Step.Sent -> {
                pendingVol = step.value; pendingVolAt = SystemClock.elapsedRealtime()
                if (c != null) saveMute(c, AmpMute.sent(muteState(c), step.value))
                flashSent(AmpVolume.note(AmpVolume.Plan.Send(step.value)), volumeSent(c, step.value, AmpVolume.MAX), c, repeat)
                done(step.value, AmpVolume.MAX)
            }
        }
    }

    // ---- speakers on/off (AmpMute: the middle of the strip's volume place, tapped) ----

    /** Tests: as after a start of Driftwood on [c] (null: none yet), with nothing kept but its settings. */
    internal fun startedForTest(c: Context?) {
        app = c; mute = null; muteAt = Long.MIN_VALUE / 2; ampRead = null; ampReadAt = Long.MIN_VALUE / 2; ampNoAnswer = 0; pendingVol = null; pendingVolAt = 0L
        levelRead = null; pairSilent = 0
    }

    @Volatile private var mute: AmpMute.State? = null

    /** The speakers' on/off state, read from prefs once (it survives a restart). */
    private fun muteState(c: Context): AmpMute.State = mute ?: prefs(c).let { p ->
        val off = p.getBoolean(AmpMute.PREF_MUTED, false)
        // up to 2.5.2 the third wasn't kept, and off was the level 0
        AmpMute.State(off, p.getInt(AmpMute.PREF_SAVED, -1).takeIf { it >= 0 }, p.getBoolean(AmpMute.PREF_SEEN, off))
    }.also { mute = it }

    private fun saveMute(c: Context, s: AmpMute.State) {
        if (s == mute) return
        mute = s
        prefs(c).edit().putBoolean(AmpMute.PREF_MUTED, s.muted).putInt(AmpMute.PREF_SAVED, s.saved ?: -1)
            .putBoolean(AmpMute.PREF_SEEN, s.seen).apply()
    }

    /** When speakers off/on was last sent: a reading just after it may still be the old one ([muteNow]). */
    @Volatile private var muteAt = Long.MIN_VALUE / 2
    /** The amplifier's own mute as last read since then (null: not read), and when it was asked for. */
    @Volatile private var ampRead: Boolean? = null
    @Volatile private var ampReadAt = Long.MIN_VALUE / 2
    /** How often in a row it got no answer: after [NO_ANSWERS] it is asked only every [NO_ANSWER_MS], or each press would wait for it. */
    @Volatile private var ampNoAnswer = 0
    private const val NO_ANSWERS = 3
    private const val NO_ANSWER_MS = 60_000L
    private fun muteSilent(now: Long) = ampNoAnswer >= NO_ANSWERS && now - ampReadAt in 0..NO_ANSWER_MS
    /** A reading and a tap that come together: the tap counts. */
    private val muteLock = Any()

    /**
     * The speakers as the car has them at the level [current]ly read: the amplifier's own mute is read, except for
     * CarButtons.PENDING_MS after speakers off/on was sent. Off the main thread.
     */
    private fun muteNow(c: Context, current: Int?): AmpMute.State {
        val sentAt = muteAt; val asked = SystemClock.elapsedRealtime()
        if (asked - sentAt in 0..CarButtons.PENDING_MS) return muteState(c)
        if (muteSilent(asked)) return muteState(c)
        // with it, on the same connection, what every write has to know first (VhalBridge.flashing): the next press needn't ask
        val r = if (pairSilent >= 2) runCatching { VhalBridge.read(VhalBridge.WriteRules.MUTE_STATUS) }.getOrNull()
            else runCatching { VhalBridge.readBatch(PRESS.drop(1)) }.getOrNull()?.also { VhalBridge.flashRead(it.getOrNull(1)) }?.firstOrNull()
        // twice in a row no answer: one of the two never gives one, so from then on each is asked for by itself
        if (pairSilent < 2) pairSilent = if ((r as? VhalBridge.Result.Err)?.message == VhalBridge.NO_REPLY) pairSilent + 1 else 0
        return tookMute(c, r, current, sentAt, asked)
    }
    @Volatile private var pairSilent = 0

    /** The amplifier's own mute was read ([r]), asked for at [asked], when the last speakers off/on had gone out at [sentAt]. */
    private fun tookMute(c: Context, r: VhalBridge.Result?, current: Int?, sentAt: Long, asked: Long): AmpMute.State {
        if ((r as? VhalBridge.Result.Err)?.message == VhalBridge.NO_REPLY) ampNoAnswer++ else ampNoAnswer = 0
        val amp = AmpMute.reading((r as? VhalBridge.Result.Ok)?.value)
        synchronized(muteLock) {
            if (muteAt != sentAt) return muteState(c)               // a tap went out meanwhile: that one counts
            ampRead = amp; ampReadAt = asked
            val s = muteState(c); val next = AmpMute.observe(s, current, amp)
            if (s.muted != next.muted) note("speakers: the car says they are ${if (next.muted) "off" else "on"} now (volume $current)")
            saveMute(c, next)
            return next
        }
    }

    /**
     * Before the volume goes up: whether the speakers are off, also when somebody else muted them. The car is asked only when
     * nobody has for AmpVolume.AHEAD_MS (the strip does every two seconds): a press waits for no answer it needn't. Turned on from
     * here but still read as muted: that is sent once more, so that no level rises unheard. Off the main thread, with the bridge.
     */
    private fun offNow(c: Context): Boolean {
        if (muteState(c).muted) return true
        if (SystemClock.elapsedRealtime() - ampReadAt !in 0..AmpVolume.AHEAD_MS && muteNow(c, null).muted) return true
        if (ampRead == true) { ampRead = null; VhalBridge.writeMute(false) }
        return false
    }

    /**
     * The strip read the volume ([current]) with a reading asked for at [asked] (elapsedRealtime): the speakers may have been
     * turned off or on elsewhere, and the car may not have kept the level sent last (AmpVolume.notKept). Then that one
     * doesn't count any more, the strip says so, and this is true: its number is the reading's. Off the main thread.
     */
    fun observeVolume(c: Context, current: Int?, asked: Long): Boolean {
        val off = muteState(c).muted
        if (current != null) levelRead = LevelRead(current, asked)
        if (current != null && !muteNow(c, current).muted && off) ClimateOverlay.flash(AmpMute.note(mute = false, current), c, icon = VOLUME)
        val sent = pendingVol; val sentAt = pendingVolAt
        if (sent == null || current == null || !AmpVolume.notKept(sent, asked - sentAt, current) || pendingVolAt != sentAt) return false
        pendingVol = null
        ClimateOverlay.flash(AmpVolume.notKeptNote(sent, current), c, icon = VOLUME)
        note("volume: sent $sent, the car says $current (Fisker's launcher: ${ClimateOverlay.launcher.value ?: "not looked for yet"})")
        return true
    }

    /** The speakers are off, as last sent or read. */
    fun speakersOff(c: Context): Boolean = muteState(c).muted

    /**
     * Pure-ish: whether the strip draws the speaker with a slash for a volume [current]ly read (null: not read). Without the
     * bridge only what the car last said about the speakers counts: Android's media volume isn't what is heard on this car
     * (see [androidVolume]).
     */
    fun mutedShown(c: Context, current: Int?): Boolean =
        AmpMute.isMuted(muteState(c), current.takeIf { VhalBridge.availableCached() == true })

    /** The volume now: the value just sent while fresh, else the amplifier's reading (null: not read). */
    private fun ampNow(now: Long): Int? {
        val p = pendingVol
        if (p != null && now - pendingVolAt in 0..CarButtons.PENDING_MS) return p
        return levelAhead(now) ?: AmpVolume.reading((runCatching { VhalBridge.read(AmpVolume.STATUS) }.getOrNull() as? VhalBridge.Result.Ok)?.value)
    }

    /** Sends [level] (amplifier with the bridge [up], else Android's media volume); the level and maximum, or null. */
    private fun setLevel(c: Context, up: Boolean, now: Long, level: Int): Pair<Int, Int?>? {
        if (up) {
            return when (val r = runCatching { VhalBridge.writeVolume(level) }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }) {
                is VhalBridge.Result.Err -> {
                    levelLost()
                    ClimateOverlay.flash("Volume: ${if (r.message == VhalBridge.NOT_AVAILABLE) "bridge not answering" else r.message}", c, icon = VOLUME)
                    null
                }
                else -> { pendingVol = level; pendingVolAt = SystemClock.elapsedRealtime(); level to AmpVolume.MAX }
            }
        }
        val am = audio(c) ?: return null
        return runCatching {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
            am.getStreamVolume(AudioManager.STREAM_MUSIC) to am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        }.getOrNull()
    }

    /** The volume range and the level now: the amplifier's (0..40) with the bridge [up], else Android's media volume. */
    private fun levelNow(c: Context, up: Boolean, now: Long): Pair<IntRange, Int?> {
        if (up) return AmpVolume.RANGE to ampNow(now)
        val am = audio(c) ?: return (0..0) to null
        val max = runCatching { am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: return (0..0) to null
        return (0..max) to runCatching { am.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
    }

    /**
     * Turns the speakers off or on as [t] says: the amplifier's own mute (VhalBridge.writeMute), then the level that comes
     * with it; or off by the level 0 alone. False when the car refused; the strip then says why.
     */
    private fun speakers(c: Context, now: Long, t: AmpMute.Toggle): Boolean {
        val r = t.amp?.let { VhalBridge.writeMute(it) }
        if (r is VhalBridge.Result.Err) {
            // no answer: it may have gone through all the same, so the next reading says
            if (VhalBridge.unanswered(r.message)) saveMute(c, muteState(c).copy(seen = true))
            ClimateOverlay.flash("Speakers: ${if (r.message == VhalBridge.NOT_AVAILABLE) "bridge not answering" else r.message}", c, icon = VOLUME)
            return false
        }
        val ok = t.level == null || setLevel(c, true, now, t.level) != null
        if (!ok && t.mute) return false
        synchronized(muteLock) {
            muteAt = SystemClock.elapsedRealtime(); ampRead = null
            // back on, but not the level: the next tap sends both again
            saveMute(c, if (ok) t.state else muteState(c).copy(seen = true))
        }
        return ok
    }

    /** Volume up while the speakers are off: turns them on; false when it was an ordinary step. */
    private fun unmuteForUp(c: Context, now: Long, done: (Int?, Int?) -> Unit): Boolean {
        val (range, current) = levelNow(c, true, now)
        val t = AmpMute.upUnmutes(muteNow(c, current), current, +1, range) ?: return false
        if (!speakers(c, now, t)) { done(null, AmpVolume.MAX); return true }
        val level = t.level ?: current
        val note = AmpMute.note(t.mute, level)
        if (level != null) flashSent(note, volumeSent(c, level, AmpVolume.MAX), c) else ClimateOverlay.flash(note, c, icon = VOLUME)
        done(level, AmpVolume.MAX)
        return true
    }

    /**
     * Quick settings' volume slider, and a level said by voice: [level] to the amplifier, as the last value sent from here, so
     * a step during or right after it goes on from there (one after the other, with the steps). Above 0 it turns the speakers
     * on. [call]: it is meant for the call's volume; not sent if that isn't so any more. Waits until it is sent; false when the car didn't take it. Off the main thread.
     */
    fun slideTo(c: Context, level: Int, call: Boolean = AmpVolume.inCall(c)): Boolean {
        return runCatching { loud.worker.submit(java.util.concurrent.Callable {
            call == AmpVolume.inCall(c) && slide(c, level, call)
        }).get() }.getOrDefault(false)
    }

    private fun slide(c: Context, level: Int, call: Boolean): Boolean {
        if (call) {
            return phoneTo(c, level).also { if (it) ClimateOverlay.volumeShown(level, AmpVolume.MAX) }
        }
        if (VhalBridge.writeVolume(level) is VhalBridge.Result.Err) { levelLost(); return false }
        val now = SystemClock.elapsedRealtime()
        pendingVol = level; pendingVolAt = now
        if (level == 0) saveMute(c, AmpMute.sent(muteState(c), level))
        else if (offNow(c)) speakers(c, now, AmpMute.Toggle(null, AmpMute.State(false, muteState(c).saved), mute = false))
        ClimateOverlay.volumeShown(level, AmpVolume.MAX)
        return true
    }

    /**
     * The middle of the strip's volume place tapped: speakers off (the amplifier's mute and its level stays, or the level 0
     * where the mute may not go out yet: VhalBridge.mayMute) or back on (with the remembered level when the level is 0:
     * AmpMute.toggle). Only with the bridge. [done] gets the level and the maximum (worker thread; nulls when it failed).
     */
    fun toggleMute(context: Context, done: (Int?, Int?) -> Unit = { _, _ -> }) = mute(context, null) { _, v, m -> done(v, m) }

    /**
     * Speakers off ([off]) or on, as it was said ("mute", "unmute"): nothing goes out when they are so already. null: the
     * other way round, for a tap. [done] also hears whether it worked.
     */
    fun mute(context: Context, off: Boolean?, done: (Boolean, Int?, Int?) -> Unit) = task(loud) {
        val c = context.applicationContext ?: context
        val now = SystemClock.elapsedRealtime()
        val up = VhalBridge.atHand()
        // no bridge: nothing sent, nothing flashed (Android's media volume isn't what is heard on this car)
        // a tap that waited until a call ran: the music isn't what it was meant for any more
        if (off == null && AmpVolume.inCall(c)) { done(false, null, null); return@task }
        if (!up) { keyLog("speakers on/off: bridge not answering, nothing sent"); done(false, null, null); return@task }
        val (range, current) = levelNow(c, up, now)
        val s = muteNow(c, current)
        if (off != null && AmpMute.isMuted(s, current) == off) {
            // turned on from here, but the car still says muted: once more, as with louder (offNow)
            if (!off && ampRead == true) { ampRead = null; VhalBridge.writeMute(false) }
            done(true, current, AmpVolume.MAX); return@task
        }
        val t = AmpMute.toggle(s, current, VhalBridge.mayMute(), range)
        val ok = speakers(c, now, t)
        keyLog("speakers ${if (t.mute) "off" else "on"}: volume ${current ?: "not read"}${t.level?.let { " -> $it" } ?: ""}${if (ok) "" else " (failed)"}")
        if (!ok) { done(false, null, null); return@task }
        val level = t.level ?: current
        val note = AmpMute.note(t.mute, level)
        if (level != null) flashSent(note, volumeSent(c, level, AmpVolume.MAX), c) else ClimateOverlay.flash(note, c, icon = VOLUME)
        done(true, level, AmpVolume.MAX)
    }

    /**
     * Android's media volume (no bridge: every car but the owner's). No level is flashed and no volume panel shown:
     * on this car Android's media volume isn't what is heard (AmpVolume), so a level there would claim a change that
     * didn't happen.
     */
    private fun androidVolume(c: Context?, dir: Int, done: (Int?, Int?) -> Unit) {
        if (c == null) { done(null, null); return }
        ClimateActions.volume(c, dir) { v, m -> done(v, m) }
    }

    /**
     * Driftwood's own player while it is playing (it has no media session), else the key to the active media session
     * (a paused or focus-lost in-app source keeps its mode: the keys then go to whatever app plays now, and only when
     * none does and the last key went to Driftwood's player, back to that).
     */
    private fun media(c: Context, code: Int) {
        // it talks to the player itself: music would start into a phone call
        if (org.oceanlive.nova.phone.Calls.live) { note("key $code: nothing, a call is on"); return }
        // before what the main thread still has to draw: a page of Driftwood that opens would hold the song up
        main.postAtFrontOfQueue {
            val inApp = org.oceanlive.nova.bb.InApp
            val own = inApp.mode != org.oceanlive.nova.bb.InApp.EXTERNAL
            val ownPlays = CarButtons.mediaToInApp(own, inApp.playing)
            val ownLast = own && Media.last.value?.pkg == c.packageName
            // The playing app's own controls first: this car's Bluetooth player ignores the system-wide media key.
            if (!ownPlays && sessionControl(c, code, over = if (ownLast) CarButtons.LAST_PAUSED else 0)) return@postAtFrontOfQueue
            if (ownPlays || ownLast) {
                Media.lastIsOwn(c.packageName)
                when (code) {
                    KeyEvent.KEYCODE_MEDIA_NEXT -> inApp.next()
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> inApp.prev()
                    else -> inApp.toggle()
                }
                return@postAtFrontOfQueue
            }
            val am = audio(c) ?: return@postAtFrontOfQueue
            note(CarButtons.mediaLine(code, "media key", null, emptyList()))
            runCatching {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            }
        }
    }

    /** Sends [code] to the best media session's transport controls (needs Driftwood's notification access); false when
     *  there is no session to send to (none that counts more than [over]), so the caller falls back to the system media key. */
    private fun sessionControl(c: Context, code: Int, over: Int): Boolean = runCatching {
        val msm = c.getSystemService(android.media.session.MediaSessionManager::class.java) ?: return false
        val front = BackButtonService.frontApp.value ?: BackButtonService.frontPackage
        val coast = BackButtonService.coastUp.value
        val last = Media.last.value?.pkg; val aside = Media.besidesCoast.value
        val list = msm.getActiveSessions(Media.component(c))
        val states = list.map { it.playbackState?.state }
        val at = CarButtons.bestSession(list.mapIndexed { i, m ->
            CarButtons.Session(m.packageName, states[i], CarButtons.sessionFront(m.packageName, front, coast, aside), m.packageName == last) {
                !m.metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE).isNullOrBlank()
            }
        }, over) ?: return false
        val m = list[at]
        val t = m.transportControls
        val did = when (code) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> { t.skipToNext(); "next" }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { t.skipToPrevious(); "previous" }
            else -> if (CarButtons.sessionActive(states[at])) { t.pause(); "pause" } else { Media.playOn(m); "play" }
        }
        if (m.packageName != last) Media.lastIs(m)                // the next press is about this one too, also once it is paused
        note(CarButtons.mediaLine(code, did, m.packageName, list.mapIndexed { i, s -> s.packageName to states[i] }))
        true
    }.getOrDefault(false)

    // ---- climate (fan: VhalBridge.writeClimate; temperature: ClimateControl.setTemp / VhalBridge.writeTemp) ----

    @Volatile private var pendingTemp: Double? = null
    @Volatile private var pendingTempAt = 0L
    @Volatile private var pendingTempSide: Boolean? = null
    @Volatile private var pendingFan: Int? = null
    @Volatile private var pendingFanAt = 0L
    /** The linked reading, read once per hold (a held rocker's repeats reuse it while fresh). */
    @Volatile private var syncRead: Boolean? = null
    @Volatile private var syncReadAt = Long.MIN_VALUE / 2

    /**
     * One climate or volume change on its [Lane], off the caller's thread, one at a time (CarButtons.admit): a held button's repeat
     * is dropped while another change is in flight, and when its turn comes too late (CarButtons.stale); a first
     * press may wait behind one. A held rocker never piles up writes behind a slow bridge. True when the change was
     * taken (queued), false when it was dropped (temp / fan / volume / toggleMute return this).
     */
    private fun task(lane: Lane, repeat: Boolean = false, waits: Boolean = false, job: () -> Unit): Boolean {
        val queued = lane.queued
        while (true) {
            val n = queued.get()
            if (!waits && !CarButtons.admit(n, repeat)) { keyLog("dropped: ${if (repeat) "a repeat" else "a press"} while $n change(s) in flight"); return false }
            if (queued.compareAndSet(n, n + 1)) break
        }
        val at = SystemClock.elapsedRealtime()
        try {
            lane.worker.execute {
                try { if (!CarButtons.stale(at, SystemClock.elapsedRealtime(), repeat)) { lane.askedAt = at; job() } else keyLog("dropped: a stale repeat") }
                catch (e: Throwable) { keyLog("change failed: $e") }
                finally { queued.decrementAndGet() }
            }
        } catch (e: Throwable) { queued.decrementAndGet(); return false }
        return true
    }

    /** [text] about [v], which was just sent: the Stock look's strip shows the value itself. In a [task]. */
    private fun flashSent(text: String, v: ClimatePages.Sent, c: Context?, repeat: Boolean = false) =
        ClimateOverlay.flash(text, c, refresh = !repeat, sent = v, asked = (if (v is ClimatePages.Sent.Volume) loud else air).askedAt,
            icon = if (v is ClimatePages.Sent.Volume) VOLUME else CLIMATE)
    private fun volumeSent(c: Context?, level: Int, max: Int?) = ClimatePages.Sent.Volume(level, max, c != null && mutedShown(c, level))

    /** The climate module's "temperatures linked" reading (LiveCatalog: Temperatures linked). */
    private const val SYNC_STATUS = "FISKER_BUS1_ECC_SYNCSTS"

    private fun readDouble(prop: String): Double? =
        (runCatching { VhalBridge.read(prop) }.getOrNull() as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }

    /**
     * One temperature step for [driverSide] ([dir] +1 warmer, -1 cooler), shared by the rockers and the climate
     * strip's temperatures: from the last value sent here (fresh, and only after it was accepted) or the car's reading;
     * both sides when linked. Sent through ClimateControl.setTemp (VhalBridge.writeTemp, any gear, LO..HI).
     * [repeat]: a held rocker's repeat (the linked state isn't reread, the strip isn't reread).
     */
    fun temp(driverSide: Boolean, dir: Int, repeat: Boolean = false): Boolean =
        gathered(if (driverSide) driverRoll else passengerRoll, dir, repeat) { d, n -> tempStep(driverSide, d, n, repeat) }

    /** Quick taps while a change is being sent (it takes up to half a second) go out together after it: none is lost. As the volume's [roll]. */
    private val driverRoll = AmpVolume.Roll(CLIMATE_ROLL)
    private val passengerRoll = AmpVolume.Roll(CLIMATE_ROLL)
    private val fanRoll = AmpVolume.Roll(CLIMATE_ROLL)
    private const val CLIMATE_ROLL = 8
    /** [step]: the direction, and how many. */
    private fun gathered(roll: AmpVolume.Roll, dir: Int, repeat: Boolean, step: (Int, Int) -> Unit): Boolean {
        if (repeat) return task(air, true) { step(dir, 1) }
        if (!roll.press(dir)) return true                          // the one that waits takes it along
        // each roll waits once at most, so nothing piles up: its turn always comes
        return task(air, waits = true) { roll.take().let { n -> if (n != 0) step(Integer.signum(n), Math.abs(n)) } }.also { if (!it) roll.take() }
    }

    private fun tempStep(driverSide: Boolean, dir: Int, presses: Int, repeat: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val synced = if (repeat && now - syncReadAt in 0..CarButtons.PENDING_MS) syncRead
            else readDouble(SYNC_STATUS)?.let { it == 1.0 }.also { syncRead = it; syncReadAt = now }
        val targets = CarButtons.tempTargets(driverSide, synced)
        val first = targets.first()
        // a value sent from here counts only for the same side (or both, linked)
        val side = if (targets.size > 1) null else driverSide
        val pending = if (pendingTempSide == side) pendingTemp else null
        val fresh = pending != null && now - pendingTempAt in 0..CarButtons.PENDING_MS
        val current = if (fresh) null else readDouble(first.status)?.takeIf { it in 15.0..35.0 }
        val base = CarButtons.base(current, pending, now - pendingTempAt)
        if (base == null) { ClimateOverlay.flash("${first.label} temperature not read: nothing sent", app, refresh = !repeat); return }
        val fahrenheit = runCatching {
            org.oceanlive.nova.cluster.Units.fahrenheit(org.oceanlive.nova.cluster.ClusterConfig.settings.value.units)
        }.getOrDefault(false)
        val target = ClimateControl.stepsTempShown(base, dir, presses, fahrenheit) ?: run {
            ClimateOverlay.flash("${first.label} temperature: already the ${if (dir > 0) "warmest" else "coolest"}", app, refresh = !repeat)
            return
        }
        var err: String? = null
        for (t in targets) {
            val r = ClimateControl.setTemp(t, target)
            if (r is VhalBridge.Result.Err) { err = r.message; break }
        }
        if (err == null) {
            pendingTemp = target; pendingTempAt = now; pendingTempSide = side
        } else {
            pendingTemp = null; pendingTempSide = null      // the next step rereads the car
        }
        if (err == null) flashSent(CarButtons.tempNote(targets, target, fahrenheit),
            ClimatePages.Sent.Temp(ClimateControl.Temp.DRIVER in targets, ClimateControl.Temp.PASSENGER in targets, target), app, repeat)
        else ClimateOverlay.flash("${first.label} temperature: $err", app, refresh = !repeat)
    }

    /** The temperature of [driverSide] and the fan as just sent, while the car's readings may still be the old ones; null: nothing lately. */
    fun sentTemp(driverSide: Boolean): Double? = pendingTemp?.takeIf { (pendingTempSide ?: driverSide) == driverSide && SystemClock.elapsedRealtime() - pendingTempAt in 0..CarButtons.PENDING_MS }
    fun sentFan(): Int? = pendingFan?.takeIf { SystemClock.elapsedRealtime() - pendingFanAt in 0..CarButtons.PENDING_MS }

    /** One fan step ([dir] +1 faster, -1 slower), shared by the fan rocker and the climate strip's Air page. */
    fun fan(dir: Int, repeat: Boolean = false): Boolean = gathered(fanRoll, dir, repeat) { d, n -> fanStep(d, n, repeat) }

    private fun fanStep(dir: Int, presses: Int, repeat: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val pending = pendingFan
        val fresh = pending != null && now - pendingFanAt in 0..CarButtons.PENDING_MS
        val current = if (fresh) null else readDouble(LiveCatalog.FAN)?.toInt()
        val from = CarButtons.base(current, pending, now - pendingFanAt)
        // several at once: all but the last are only counted, the last is what is sent
        val base = if (fanOffByStrip) from else ClimateControl.fanBase(from, dir, presses)
        // lowering past 1 turns the A/C off (ClimateControl.fanPlan): only on a first press, only when the A/C reads
        // on, and not again right after (its reading can lag, and a second press would turn it back on)
        val offByStrip = fanOffByStrip
        val acOn = when {
            offByStrip -> when {
                // the A/C was just pressed (off or on): its reading can lag, so no second press yet
                repeat || now - acOffAt in 0..AC_OFF_HOLD_MS || now - acOnAt in 0..AC_OFF_HOLD_MS -> null
                else -> acReading()
            }
            base == 1 && dir < 0 -> if (repeat || now - acOffAt in 0..AC_OFF_HOLD_MS) false else acReading()
            else -> null
        }
        if (offByStrip && acOn == true) fanOffByStrip = false          // turned back on some other way
        when (val plan = ClimateControl.fanPlan(base, dir, acOn, fanOffByStrip)) {
            ClimateControl.FanPlan.AcOn -> {
                val r = VhalBridge.writeClimate(ClimateControl.Control.AC, 1)
                if (r !is VhalBridge.Result.Err) { acOnAt = now; fanOffByStrip = false }
                if (r is VhalBridge.Result.Err) ClimateOverlay.flash("A/C: ${r.message}", app, refresh = !repeat)
                else flashSent("Fan on", ClimatePages.Sent.Fan(null, off = false), app, repeat)
            }
            is ClimateControl.FanPlan.Shown -> ClimateOverlay.flash(
                if (base == 1 && dir < 0 && now - acOffAt in 0..AC_OFF_HOLD_MS) "Fan off" else plan.note, app, refresh = !repeat)
            ClimateControl.FanPlan.AcOff -> {
                val r = VhalBridge.writeClimate(ClimateControl.Control.AC, 1)
                if (r !is VhalBridge.Result.Err) { acOffAt = now; fanOffByStrip = true }
                if (r is VhalBridge.Result.Err) ClimateOverlay.flash("A/C: ${r.message}", app, refresh = !repeat)
                else flashSent("Fan off", ClimatePages.Sent.Fan(null, off = true), app, repeat)
            }
            is ClimateControl.FanPlan.Send -> {
                val next = plan.level
                val r = VhalBridge.writeClimate(ClimateControl.Control.FAN, next)
                if (r is VhalBridge.Result.Err) pendingFan = null else { pendingFan = next; pendingFanAt = now }
                if (r is VhalBridge.Result.Err) ClimateOverlay.flash("Fan: ${r.message}", app, refresh = !repeat)
                else flashSent("Fan $next of 7", ClimatePages.Sent.Fan(next, off = false), app, repeat)
            }
        }
    }

    /** The A/C reading, read only for a step down from fan 1. */
    private val AC_STATUS = LiveCatalog.CLIMATE_STATUS.getValue(ClimateControl.Control.AC)
    /** After the A/C was turned off from a fan step, no A/C press for this long (no toggling it back on). */
    private const val AC_OFF_HOLD_MS = 4_000L
    @Volatile private var acOffAt = Long.MIN_VALUE / 2
    @Volatile private var acOnAt = Long.MIN_VALUE / 2
    /** The fan was turned off from the strip (lowering past 1 pressed the A/C off): the strip shows Off until it's on. */
    @Volatile var fanOffByStrip = false
    private fun acReading(): Boolean? =
        ClimatePages.onOff((runCatching { VhalBridge.read(AC_STATUS) }.getOrNull() as? VhalBridge.Result.Ok)?.value)
}
