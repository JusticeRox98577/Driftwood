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
 *  - tracks: Driftwood's own player while it is playing, else a media key to the active media session.
 *  - home: Driftwood's home screen to the front; held: the centre screen turns (ScreenRotator, Park only).
 * The car's key events (volume roller, left scroll wheel, wheel presses: icc/CarKeys.kt) come through [onKey], from
 * Driftwood's activities and the car keys accessibility service, and do the same actions.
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
    /** Climate writes, one at a time and never on the poller (a write takes ~100-200 ms). */
    private val climate = Executors.newSingleThreadExecutor { r -> Thread(r, "car-buttons-climate").apply { isDaemon = true } }
    /** Presses waiting or running on [climate] (CarButtons.admit). */
    private val queued = AtomicInteger(0)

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

    /**
     * One key event from an activity's dispatchKeyEvent or the car keys service (main thread). Returns whether
     * Driftwood took it: only codes mapped to an action (CarKeys.decide); everything else goes on untouched, and with
     * the car buttons switched off nothing is taken.
     */
    fun onKey(context: Context, code: Int, down: Boolean, repeatCount: Int, where: String = context.javaClass.simpleName): Boolean {
        val c = context.applicationContext
        if (app == null) app = c
        if (down && repeatCount == 0) seenState.value = CarKeys.Seen.Key(code)
        return keyPath(c).on(where, code, down, repeatCount)
    }

    /** Debug lines of the key path and the volume steps (adb logcat -s CarKeys). */
    internal fun keyLog(m: String) { runCatching { android.util.Log.d(CarKeys.TAG, m) } }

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
            bridgeUp = { VhalBridge.availableCached() },
            steering = { code, down, repeat -> SteeringAdjustRunner.keys.on(code, down, repeat) },
        ).also { path = it }
    }

    /** Starts the poller (once; NovaService on the ICC). */
    @Synchronized fun start(context: Context) {
        if (thread?.isAlive == true) return
        val c = context.applicationContext
        app = c
        config = load(c)
        // a "not answering" cached earlier in this process (the bridge was down, then re-started) is not trusted:
        // the poller's first tick asks the bridge itself
        runCatching { VhalBridge.recheck() }
        // whether Fisker's launcher (which acts on the same buttons) is shown: the defaults wait for the answer
        if (ClimateOverlay.launcher.value == null) runCatching { ClimateOverlay.refreshLauncher(c) }
        val gen = ++generation
        thread = Thread({ loop(c, gen) }, "car-buttons").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1; start() }
    }

    /** Counts the pollers: one from before a [stop] that missed its interrupt ends by itself, never two at once. */
    @Volatile private var generation = 0

    @Synchronized fun stop() {
        generation++
        thread?.interrupt(); thread = null
        statusState.value = "Stopped"
    }

    /** Whether the car is on for the buttons: screens interactive, the head unit's ignition not off (unknown: on). */
    private fun carOn(c: Context): Boolean {
        val interactive = runCatching { (c.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive }.getOrNull()
        val ignition = runCatching { org.oceanlive.nova.CarFeed.lastHeadUnitVehicle().first?.ignition }.getOrNull()
        return CarButtons.carOn(interactive, ignition)
    }

    private fun loop(c: Context, gen: Int) {
        val n = CarButtons.BUTTONS.size
        val raw = IntArray(n)
        val replies = arrayOfNulls<String>(n)
        val batch = VhalBridge.prepareBatch(CarButtons.PROPS)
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
                val ok = VhalBridge.readBatchInto(batch, replies, raw)
                if (ok <= 0) {
                    failures++
                    statusState.value = "Bridge not answering"
                    backOff(CarButtons.backoffMs(failures)); continue
                }
                if (failures != 0) { failures = 0 }
                if (statusState.value != LISTENING) statusState.value = LISTENING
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
        if (SteeringAdjust.holdsButton(b, SteeringAdjustRunner.adjusting)) return   // the left pad moves the column (its keys do)
        fireAction(c, b.label, a, repeat)
    }

    private fun fireAction(c: Context, what: String, a: CarButtons.Action, repeat: Boolean) {
        if (!repeat) lastState.value = "$what: ${a.label}"
        when (a) {
            CarButtons.Action.NOTHING -> {}
            CarButtons.Action.VOLUME_UP -> volume(+1, repeat)
            CarButtons.Action.VOLUME_DOWN -> volume(-1, repeat)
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
     * the maximum (worker thread; nulls when nothing is known). [repeat]: a held key's repeat.
     */
    fun volume(dir: Int, repeat: Boolean = false, done: (Int?, Int?) -> Unit = { _, _ -> }) = climateTask(repeat) {
        val c = app
        val now = SystemClock.elapsedRealtime()
        val up = VhalBridge.available()
        // louder while the speakers were turned off from here: the remembered level comes back (AmpMute.upUnmutes)
        if (dir > 0 && c != null && muteState(c).muted && unmuteForUp(c, up, now, done)) return@climateTask
        val step = AmpVolume.step(dir, pendingVol, now - pendingVolAt, up,
            read = { VhalBridge.read(AmpVolume.STATUS) }, write = { VhalBridge.writeVolume(it) })
        keyLog("volume ${if (dir > 0) "+1" else "-1"}${if (repeat) " (repeat)" else ""}: bridge ${if (up) "up" else "not answering"} -> $step")
        when (step) {
            AmpVolume.Step.Android -> { pendingVol = null; androidVolume(c, dir, done) }
            is AmpVolume.Step.Shown -> {
                val plan = step.plan
                ClimateOverlay.flash(AmpVolume.note(plan), c, refresh = !repeat)
                done((plan as? AmpVolume.Plan.AtEnd)?.level ?: (plan as? AmpVolume.Plan.OutOfRange)?.level, AmpVolume.MAX)
            }
            is AmpVolume.Step.Failed -> {
                pendingVol = null                      // the next step rereads the car
                ClimateOverlay.flash("Volume: ${step.message}", c, refresh = !repeat)
                done(null, AmpVolume.MAX)
            }
            is AmpVolume.Step.Sent -> {
                pendingVol = step.value; pendingVolAt = now
                if (c != null) observeVolume(c, step.value)
                ClimateOverlay.flash(AmpVolume.note(AmpVolume.Plan.Send(step.value)), c, refresh = !repeat)
                done(step.value, AmpVolume.MAX)
            }
        }
    }

    // ---- speakers on/off (AmpMute: the middle of the strip's volume place, tapped) ----

    @Volatile private var mute: AmpMute.State? = null

    /** The speakers' on/off state, read from prefs once (it survives a restart). */
    private fun muteState(c: Context): AmpMute.State = mute ?: prefs(c).let { p ->
        AmpMute.State(p.getBoolean(AmpMute.PREF_MUTED, false), p.getInt(AmpMute.PREF_SAVED, -1).takeIf { it >= 0 })
    }.also { mute = it }

    private fun saveMute(c: Context, s: AmpMute.State) {
        if (s == mute) return
        mute = s
        prefs(c).edit().putBoolean(AmpMute.PREF_MUTED, s.muted).putInt(AmpMute.PREF_SAVED, s.saved ?: -1).apply()
    }

    /** When speakers off/on was last sent: readings just after it may still show the old level ([observeVolume]). */
    @Volatile private var muteAt = Long.MIN_VALUE / 2

    /**
     * A volume [current]ly read (the strip's poll, a step sent): turned up elsewhere clears "off from here". Ignored for
     * CarButtons.PENDING_MS after speakers off/on was sent, so a late reading of the old level doesn't undo it.
     */
    fun observeVolume(c: Context, current: Int?) {
        if (SystemClock.elapsedRealtime() - muteAt in 0..CarButtons.PENDING_MS) return
        val s = muteState(c)
        val next = AmpMute.observe(s, current)
        if (next != s) saveMute(c, next)
    }

    /**
     * Pure-ish: whether the strip draws the speaker with a slash for a volume [current]ly read (null: not read). Never
     * without the bridge: Android's media volume isn't what is heard on this car (see [androidVolume]).
     */
    fun mutedShown(c: Context, current: Int?): Boolean =
        VhalBridge.availableCached() == true && AmpMute.isMuted(muteState(c), current)

    /** The volume now: the value just sent while fresh, else the amplifier's reading (null: not read). */
    private fun ampNow(now: Long): Int? {
        val p = pendingVol
        if (p != null && now - pendingVolAt in 0..CarButtons.PENDING_MS) return p
        return AmpVolume.reading((runCatching { VhalBridge.read(AmpVolume.STATUS) }.getOrNull() as? VhalBridge.Result.Ok)?.value)
    }

    /** Sends [level] (amplifier with the bridge [up], else Android's media volume); the level and maximum, or null. */
    private fun setLevel(c: Context, up: Boolean, now: Long, level: Int): Pair<Int, Int?>? {
        if (up) {
            return when (val r = runCatching { VhalBridge.writeVolume(level) }.getOrElse { VhalBridge.Result.Err(it.message ?: "failed") }) {
                is VhalBridge.Result.Err -> {
                    pendingVol = null
                    ClimateOverlay.flash("Volume: ${if (r.message == VhalBridge.NOT_AVAILABLE) "bridge not answering" else r.message}", c)
                    null
                }
                else -> { pendingVol = level; pendingVolAt = now; level to AmpVolume.MAX }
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

    /** Volume up while turned off from here: puts the remembered level back; false when it was an ordinary step. */
    private fun unmuteForUp(c: Context, up: Boolean, now: Long, done: (Int?, Int?) -> Unit): Boolean {
        if (!up) return false   // no bridge: the ordinary step (Android's media volume, nothing flashed)
        val (range, current) = levelNow(c, up, now)
        if (range.last <= 0) return false
        val s = muteState(c)
        val level = AmpMute.upUnmutes(s, current, +1, range) ?: run { observeVolume(c, current); return false }
        val set = setLevel(c, up, now, level) ?: run { done(null, if (up) AmpVolume.MAX else null); return true }
        muteAt = SystemClock.elapsedRealtime()
        saveMute(c, AmpMute.State(false, s.saved))
        ClimateOverlay.flash("Speakers on: volume ${set.first}", c)
        done(set.first, set.second)
        return true
    }

    /**
     * The middle of the strip's volume place tapped: speakers off (volume 0, the level remembered in prefs) or back
     * on (the remembered level, 10 when it was 0 or not known). The amplifier's volume with the bridge, Android's
     * media volume without it. [done] gets the new level and the maximum (worker thread; nulls when it failed).
     */
    fun toggleMute(context: Context, done: (Int?, Int?) -> Unit = { _, _ -> }) = climateTask {
        val c = context.applicationContext ?: context
        val now = SystemClock.elapsedRealtime()
        val up = VhalBridge.available()
        // no bridge: nothing sent, nothing flashed (Android's media volume isn't what is heard on this car)
        if (!up) { keyLog("speakers on/off: bridge not answering, nothing sent"); done(null, null); return@climateTask }
        val (range, current) = levelNow(c, up, now)
        if (range.last <= 0) { ClimateOverlay.flash("Volume not read: nothing sent", c); done(null, null); return@climateTask }
        val t = AmpMute.toggle(muteState(c), current, range)
        val set = setLevel(c, up, now, t.level)
        keyLog("speakers ${if (t.mute) "off" else "on"}: bridge ${if (up) "up" else "not answering"}, ${current ?: "not read"} -> ${t.level}${if (set == null) " (failed)" else ""}")
        if (set == null) { if (!up) ClimateOverlay.flash("Volume: not changed", c); done(null, null); return@climateTask }
        muteAt = SystemClock.elapsedRealtime()
        saveMute(c, t.state)
        ClimateOverlay.flash(if (t.mute) "Speakers off" else "Speakers on: volume ${set.first}", c)
        done(set.first, set.second)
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
     * (a paused or focus-lost in-app source keeps its mode: the keys then go to whatever app plays now).
     */
    private fun media(c: Context, code: Int) {
        main.post {
            val inApp = org.oceanlive.nova.bb.InApp
            if (CarButtons.mediaToInApp(inApp.mode != org.oceanlive.nova.bb.InApp.EXTERNAL, inApp.playing)) {
                when (code) {
                    KeyEvent.KEYCODE_MEDIA_NEXT -> inApp.next()
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> inApp.prev()
                    else -> inApp.toggle()
                }
                return@post
            }
            // The playing app's own controls first: this car's Bluetooth player ignores the system-wide media key.
            if (sessionControl(c, code)) return@post
            val am = audio(c) ?: return@post
            runCatching {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            }
        }
    }

    /** Sends [code] to the best media session's transport controls (needs Driftwood's notification access); false when
     *  there is no session to send to, so the caller falls back to the system media key. */
    private fun sessionControl(c: Context, code: Int): Boolean = runCatching {
        val msm = c.getSystemService(android.media.session.MediaSessionManager::class.java) ?: return false
        val list = msm.getActiveSessions(org.oceanlive.nova.media.Media.component(c))
        val pick = list.maxByOrNull { CarButtons.sessionScore(it.playbackState?.state, it.packageName) } ?: return false
        if (CarButtons.sessionScore(pick.playbackState?.state, pick.packageName) <= 0) return false
        val t = pick.transportControls
        when (code) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> t.skipToNext()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> t.skipToPrevious()
            else -> if (pick.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING) t.pause() else t.play()
        }
        android.util.Log.d("CarKeys", "media $code -> ${pick.packageName}")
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
     * One climate or volume change, off the caller's thread, one at a time (CarButtons.admit): a held button's repeat
     * is dropped while another change is in flight, and when its turn comes too late (CarButtons.stale); a first
     * press may wait behind one. A held rocker never piles up writes behind a slow bridge. True when the change was
     * taken (queued), false when it was dropped (temp / fan / volume / toggleMute return this).
     */
    private fun climateTask(repeat: Boolean = false, job: () -> Unit): Boolean {
        while (true) {
            val n = queued.get()
            if (!CarButtons.admit(n, repeat)) { keyLog("dropped: ${if (repeat) "a repeat" else "a press"} while $n change(s) in flight"); return false }
            if (queued.compareAndSet(n, n + 1)) break
        }
        val at = SystemClock.elapsedRealtime()
        try {
            climate.execute {
                try { if (!CarButtons.stale(at, SystemClock.elapsedRealtime(), repeat)) job() else keyLog("dropped: a stale repeat") }
                catch (e: Throwable) { keyLog("change failed: $e") }
                finally { queued.decrementAndGet() }
            }
        } catch (e: Throwable) { queued.decrementAndGet(); return false }
        return true
    }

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
    fun temp(driverSide: Boolean, dir: Int, repeat: Boolean = false) = climateTask(repeat) {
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
        if (base == null) { ClimateOverlay.flash("${first.label} temperature not read: nothing sent", app, refresh = !repeat); return@climateTask }
        val fahrenheit = runCatching {
            org.oceanlive.nova.cluster.Units.fahrenheit(org.oceanlive.nova.cluster.ClusterConfig.settings.value.units)
        }.getOrDefault(false)
        val target = ClimateControl.stepTempShown(base, dir, fahrenheit) ?: run {
            ClimateOverlay.flash("${first.label} temperature: already the ${if (dir > 0) "warmest" else "coolest"}", app, refresh = !repeat)
            return@climateTask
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
        val text = when {
            err == null -> CarButtons.tempNote(targets, target, fahrenheit)
            else -> "${first.label} temperature: $err"
        }
        ClimateOverlay.flash(text, app, refresh = !repeat)
    }

    /** One fan step ([dir] +1 faster, -1 slower), shared by the fan rocker and the climate strip's Air page. */
    fun fan(dir: Int, repeat: Boolean = false) = climateTask(repeat) {
        val now = SystemClock.elapsedRealtime()
        val pending = pendingFan
        val fresh = pending != null && now - pendingFanAt in 0..CarButtons.PENDING_MS
        val current = if (fresh) null else readDouble(LiveCatalog.FAN)?.toInt()
        val base = CarButtons.base(current, pending, now - pendingFanAt)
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
                ClimateOverlay.flash(if (r is VhalBridge.Result.Err) "A/C: ${r.message}" else "Fan on", app, refresh = !repeat)
            }
            is ClimateControl.FanPlan.Shown -> ClimateOverlay.flash(
                if (base == 1 && dir < 0 && now - acOffAt in 0..AC_OFF_HOLD_MS) "Fan off" else plan.note, app, refresh = !repeat)
            ClimateControl.FanPlan.AcOff -> {
                val r = VhalBridge.writeClimate(ClimateControl.Control.AC, 1)
                if (r !is VhalBridge.Result.Err) { acOffAt = now; fanOffByStrip = true }
                ClimateOverlay.flash(if (r is VhalBridge.Result.Err) "A/C: ${r.message}" else "Fan off", app, refresh = !repeat)
            }
            is ClimateControl.FanPlan.Send -> {
                val next = plan.level
                val r = VhalBridge.writeClimate(ClimateControl.Control.FAN, next)
                if (r is VhalBridge.Result.Err) pendingFan = null else { pendingFan = next; pendingFanAt = now }
                ClimateOverlay.flash(if (r is VhalBridge.Result.Err) "Fan: ${r.message}" else "Fan $next of 7", app, refresh = !repeat)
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
