package org.oceanlive.nova.icc

/**
 * The car's hardware buttons, now that Fisker's home app (FiskerHome, whose FiskerInputService handled them) is
 * disabled: the "floating buttons" under the climate display (driver and passenger temperature rockers, fan rocker,
 * volume, home) and the two 4-way pads on the steering wheel. Driftwood reads their press states through the owner's
 * VHAL bridge (read-only, one batched request per tick: icc/CarButtonsRunner.kt) and acts on them.
 *
 * This file is the pure part, tested without Android (CarButtonsTest): which properties, how a value decodes, edges,
 * auto-repeat, debounce, the owner's choices and how they are saved.
 *
 * Measured on the owner's car (polling ~3x a second while the owner pressed each button): values are press states,
 * back to 0 on release. Rockers give 1 and 2 (most likely 1 = up, 2 = down; each rocker can be flipped in Settings,
 * Car buttons, because the driver rocker's order was ambiguous). The pads and Home give 1 while pressed. Volume and
 * the left pad never reported here: volume reaches Android as key events (287/288, icc/CarKeys.kt), and so do the
 * left scroll wheel and both wheel presses. The right pad's top (cruise control) and innermost (drive mode) buttons
 * are the car's own: by default Driftwood does nothing on any pad property.
 *
 * Home held (800 ms or more, [LONG_PRESS_MS]) turns the centre screen (icc/ScreenRotation.kt, Park only); a short
 * press stays "Driftwood home".
 */
object CarButtons {
    enum class Kind { ROCKER, PUSH }

    /** One physical button: its [VhalProps] entry ([prop], [id]) and how it reports. */
    enum class Button(val prop: String, val id: Int, val kind: Kind, val label: String) {
        DRIVER_TEMP("FISKER_BUS1_FLOATINGBUTTONS_LET", 557843070, Kind.ROCKER, "Driver temperature rocker"),
        PASSENGER_TEMP("FISKER_BUS1_FLOATINGBUTTONS_RIT", 557843072, Kind.ROCKER, "Passenger temperature rocker"),
        FAN("FISKER_BUS1_FLOATINGBUTTONS_FANCTRL", 557843073, Kind.ROCKER, "Fan rocker"),
        VOLUME("FISKER_BUS1_FLOATINGBUTTONS_VOLCTRL", 557843076, Kind.ROCKER, "Volume rocker"),
        HOME("FISKER_BUS1_FLOATINGBUTTONS_HOMECTRL", 557843077, Kind.PUSH, "Home button"),
        RIGHT_UP("FISKER_BUS1_MFS_RIBTNNORTH", 557842800, Kind.PUSH, "Wheel, right pad up"),
        RIGHT_DOWN("FISKER_BUS1_MFS_RIBTNSOUTH", 557842801, Kind.PUSH, "Wheel, right pad down"),
        RIGHT_LEFT("FISKER_BUS1_MFS_RIBTNWEST", 557842802, Kind.PUSH, "Wheel, right pad left"),
        RIGHT_RIGHT("FISKER_BUS1_MFS_RIBTNEAST", 557842803, Kind.PUSH, "Wheel, right pad right"),
        LEFT_UP("FISKER_BUS1_MFS_LEBTNNORTH", 557842793, Kind.PUSH, "Wheel, left pad up"),
        LEFT_DOWN("FISKER_BUS1_MFS_LEBTNSOUTH", 557842794, Kind.PUSH, "Wheel, left pad down"),
        LEFT_LEFT("FISKER_BUS1_MFS_LEBTNWEST", 557842795, Kind.PUSH, "Wheel, left pad left"),
        LEFT_RIGHT("FISKER_BUS1_MFS_LEBTNEAST", 557842796, Kind.PUSH, "Wheel, left pad right"),
    }

    val BUTTONS: List<Button> = Button.entries.toList()

    /** The [VhalProps] entries read each tick, in [Button] order (exact entries: VhalBridge.readBatch checks). */
    val PROPS: List<VhalProps.Prop> by lazy { BUTTONS.map { VhalProps.byName.getValue(it.prop) } }

    /** What one press does. [repeats]: it repeats while the button is held (temperature, fan, volume). */
    enum class Action(val label: String, val repeats: Boolean) {
        NOTHING("Nothing", false),
        VOLUME_UP("Volume up", true),
        VOLUME_DOWN("Volume down", true),
        NEXT_TRACK("Next track", false),
        PREVIOUS_TRACK("Previous track", false),
        PLAY_PAUSE("Play / pause", false),
        HOME("Driftwood home screen", false),
        DRIVER_WARMER("Driver warmer", true),
        DRIVER_COOLER("Driver cooler", true),
        PASSENGER_WARMER("Passenger warmer", true),
        PASSENGER_COOLER("Passenger cooler", true),
        FAN_UP("Fan faster", true),
        FAN_DOWN("Fan slower", true),
        /** Turns the centre screen between portrait and landscape (icc/ScreenRotation.kt): known Park only. */
        ROTATE_SCREEN("Rotate screen", false),
        /** Listens for a command for the car and nothing else (voice/CarVoice.kt). */
        CAR_VOICE("Car commands by voice", false),
    }

    /** What a rocker does: its up and down halves. */
    enum class Rocker(val label: String, val up: Action, val down: Action) {
        NOTHING("Nothing", Action.NOTHING, Action.NOTHING),
        DRIVER_TEMP("Driver temperature", Action.DRIVER_WARMER, Action.DRIVER_COOLER),
        PASSENGER_TEMP("Passenger temperature", Action.PASSENGER_WARMER, Action.PASSENGER_COOLER),
        FAN("Fan speed", Action.FAN_UP, Action.FAN_DOWN),
        VOLUME("Volume", Action.VOLUME_UP, Action.VOLUME_DOWN),
        TRACKS("Tracks (up: next)", Action.NEXT_TRACK, Action.PREVIOUS_TRACK),
    }

    /** The choices Settings offers for a push button (a short list). */
    val PUSH_CHOICES: List<Action> = Action.entries.toList()
    val ROCKER_CHOICES: List<Rocker> = Rocker.entries.toList()

    // ---- decoding ----

    const val UP = 1
    const val DOWN = -1
    const val NONE = 0
    /** A tick's value that wasn't read (an error, no reply): the button keeps its state. */
    const val UNREAD = Int.MIN_VALUE

    /**
     * Pure: a reading as a direction: [NONE] for 0; a rocker's 1 is [UP] and 2 is [DOWN] (swapped when [flipped]),
     * anything else on a rocker is [NONE] (an unknown code never acts); a push button is pressed ([UP]) on any
     * non-zero value. [UNREAD] stays [UNREAD].
     */
    fun decode(kind: Kind, raw: Int, flipped: Boolean): Int = when {
        raw == UNREAD -> UNREAD
        raw == 0 -> NONE
        kind == Kind.PUSH -> UP
        raw == 1 -> if (flipped) DOWN else UP
        raw == 2 -> if (flipped) UP else DOWN
        else -> NONE
    }

    /** Pure: a bridge reply's value text as an int ("1", "2.0"), or [UNREAD]. */
    fun rawValue(text: String?): Int {
        val t = text?.trim() ?: return UNREAD
        t.toIntOrNull()?.let { return it }
        val d = t.toDoubleOrNull() ?: return UNREAD
        return if (d.isFinite() && d == Math.floor(d) && kotlin.math.abs(d) < 1e6) d.toInt() else UNREAD
    }

    // ---- the owner's choices ----

    data class Config(
        val rockers: Map<Button, Rocker>,
        val pushes: Map<Button, Action>,
        val flipped: Set<Button>,
        /** What a push button does when held [LONG_PRESS_MS] (NOTHING or missing: no hold action, presses fire at once). */
        val longs: Map<Button, Action> = emptyMap(),
    ) {
        /** Pure: what [b] does in direction [dir] (UP or DOWN). */
        fun action(b: Button, dir: Int): Action = when (b.kind) {
            Kind.ROCKER -> (rockers[b] ?: Rocker.NOTHING).let { if (dir == UP) it.up else if (dir == DOWN) it.down else Action.NOTHING }
            Kind.PUSH -> if (dir == UP) pushes[b] ?: Action.NOTHING else Action.NOTHING
        }
        fun isFlipped(b: Button) = b in flipped
        /** Pure: [b]'s hold action, or null when it has none (then a press fires at once). */
        fun long(b: Button): Action? = if (b.kind == Kind.PUSH) longs[b]?.takeIf { it != Action.NOTHING } else null
    }

    /** Held this long, a push button with a hold action does that instead of its press (Home: rotate the screen). */
    const val LONG_PRESS_MS = 800L

    /**
     * The defaults: the rockers do what they're printed for (the volume rocker property never changes on the car: the
     * volume comes as keys, CarKeys); Home: Driftwood's home, held: rotate the screen. Both pads: nothing. The right
     * pad's top is cruise control and its innermost button the drive mode: the car handles them;
     * the left pad's properties never reported. Each can be given an action in Settings, Car buttons.
     */
    val DEFAULTS = Config(
        rockers = mapOf(Button.DRIVER_TEMP to Rocker.DRIVER_TEMP, Button.PASSENGER_TEMP to Rocker.PASSENGER_TEMP,
            Button.FAN to Rocker.FAN, Button.VOLUME to Rocker.VOLUME),
        pushes = mapOf(Button.HOME to Action.HOME,
            Button.RIGHT_UP to Action.NOTHING, Button.RIGHT_DOWN to Action.NOTHING,
            Button.RIGHT_RIGHT to Action.NOTHING, Button.RIGHT_LEFT to Action.NOTHING,
            Button.LEFT_UP to Action.NOTHING, Button.LEFT_DOWN to Action.NOTHING,
            Button.LEFT_RIGHT to Action.NOTHING, Button.LEFT_LEFT to Action.NOTHING),
        flipped = emptySet(),
        longs = mapOf(Button.HOME to Action.ROTATE_SCREEN),
    )

    /** The saved keys ("nova" prefs): carButtons.<BUTTON> = the action's name, carButtons.<BUTTON>.flip = "1". */
    const val PREFIX = "carButtons."
    const val ENABLED_KEY = "carButtonsOn"
    /**
     * Pure: what CoastPlay turning "Use the car's buttons" [on] or off saves at [ENABLED_KEY]. Off is kept; on goes back to
     * the default (null: the key goes), never saved as the owner's choice: that one makes Driftwood act on the buttons
     * next to Fisker's launcher, so each press would act twice.
     */
    fun savedFromCoastPlay(on: Boolean): Boolean? = if (on) null else false
    fun actionKey(b: Button) = PREFIX + b.name
    fun flipKey(b: Button) = PREFIX + b.name + ".flip"
    fun longKey(b: Button) = PREFIX + b.name + ".long"

    /** Pure: the config from saved strings (anything missing or unknown: the default for that button). */
    fun fromSaved(saved: Map<String, String?>): Config {
        val rockers = HashMap<Button, Rocker>(); val pushes = HashMap<Button, Action>(); val flipped = HashSet<Button>()
        val longs = HashMap<Button, Action>()
        for (b in BUTTONS) {
            val v = saved[actionKey(b)]
            when (b.kind) {
                Kind.ROCKER -> rockers[b] = Rocker.entries.firstOrNull { it.name == v } ?: DEFAULTS.rockers[b] ?: Rocker.NOTHING
                Kind.PUSH -> {
                    pushes[b] = Action.entries.firstOrNull { it.name == v } ?: DEFAULTS.pushes[b] ?: Action.NOTHING
                    val l = saved[longKey(b)]
                    // only real hold actions are kept (NOTHING saved: no hold action, the press fires at once)
                    val la = Action.entries.firstOrNull { it.name == l } ?: DEFAULTS.longs[b]
                    if (la != null && la != Action.NOTHING) longs[b] = la
                }
            }
            if (b.kind == Kind.ROCKER && saved[flipKey(b)] == "1") flipped += b
        }
        return Config(rockers, pushes, flipped, longs)
    }

    /** Pure: [c] as the strings saved, but only those that differ from [was] when it is given. */
    fun toSaved(c: Config, was: Config?): Map<String, String> {
        val before = was?.let { toSaved(it) }.orEmpty()
        return toSaved(c).filter { (k, v) -> before[k] != v }
    }

    /** Pure: [c] as the strings saved (every button, so a later default change doesn't move the owner's choice). */
    fun toSaved(c: Config): Map<String, String> = buildMap {
        for (b in BUTTONS) {
            when (b.kind) {
                Kind.ROCKER -> put(actionKey(b), (c.rockers[b] ?: Rocker.NOTHING).name)
                Kind.PUSH -> {
                    put(actionKey(b), (c.pushes[b] ?: Action.NOTHING).name)
                    put(longKey(b), (c.longs[b] ?: Action.NOTHING).name)
                }
            }
            if (b.kind == Kind.ROCKER) put(flipKey(b), if (b in c.flipped) "1" else "0")
        }
    }

    // ---- edges, repeat, debounce ----

    /** The poll while a button is (or was just) in use: about 12 a second. */
    const val TICK_MS = 80L
    /**
     * The poll while nothing is pressed: about 6-7 a second (the bridge's ~20 a second are shared by every screen), so
     * a first press is seen within ~150 ms.
     */
    const val IDLE_TICK_MS = 150L
    /** After a non-zero reading, the poll stays fast this long. */
    const val ACTIVE_MS = 2_000L
    /** The check while the car is off or its screens are dark (nothing is polled then). */
    const val CAR_OFF_MS = 3_000L

    /**
     * Pure: how long until the next poll: fast ([TICK_MS]) for [ACTIVE_MS] after the last non-zero reading
     * ([lastActiveAt], null: none yet), else [IDLE_TICK_MS].
     */
    fun tickMs(now: Long, lastActiveAt: Long?): Long =
        if (lastActiveAt != null && now - lastActiveAt in 0..ACTIVE_MS) TICK_MS else IDLE_TICK_MS

    /**
     * Pure: whether to poll the buttons at all: the head unit's screens are on ([interactive]) and the head unit's
     * own ignition reading ([ignition], null: none) doesn't say off. Unknown counts as on (the Ocean's ICC only runs
     * while the car is awake), a known "off" or a dark screen stops the poll.
     */
    fun carOn(interactive: Boolean?, ignition: Boolean?): Boolean = interactive != false && ignition != false
    /** A held rocker starts repeating after this… */
    const val REPEAT_DELAY_MS = 500L
    /** …and then repeats this often. */
    const val REPEAT_EVERY_MS = 300L
    /** A press of the same button the same way this soon after the last is a bounce and ignored. */
    const val DEBOUNCE_MS = 120L
    /** Held longer than this (a stuck reading), a button stops repeating until it is released. */
    const val MAX_HOLD_MS = 8_000L

    /** Receives what the engine decided (no allocation per tick). */
    fun interface Sink { fun fire(b: Button, dir: Int, action: Action, repeat: Boolean) }

    /**
     * Pure: the press logic for all buttons. [tick] takes one reading per button ([raw], in [Button] order; [UNREAD]
     * where not read) and the time, and fires: once on a press (0 -> non-zero, or a rocker flipped straight from one
     * half to the other), then, for an action that repeats, every [REPEAT_EVERY_MS] after [REPEAT_DELAY_MS] while held
     * (never past [MAX_HOLD_MS]). A button's first reading only primes it, whichever poll that is (already held at start,
     * it doesn't fire). A reading that failed keeps the button as it was (a flaky read is never a release and press).
     */
    class Engine {
        private val n = BUTTONS.size
        private val dirs = IntArray(n)
        private val pressedAt = LongArray(n)
        private val nextRepeat = LongArray(n)
        private val lastFireAt = LongArray(n) { Long.MIN_VALUE / 2 }
        private val lastFireDir = IntArray(n)
        /** A press of a button with a hold action, not yet decided (short on release, long at LONG_PRESS_MS). */
        private val pendingHold = BooleanArray(n)
        private val primed = BooleanArray(n)

        /** The direction each button is held now (NONE, UP, DOWN), in [Button] order. */
        fun held(i: Int): Int = dirs[i]

        fun reset() { dirs.fill(NONE); primed.fill(false); lastFireAt.fill(Long.MIN_VALUE / 2); lastFireDir.fill(NONE); pendingHold.fill(false) }

        fun tick(raw: IntArray, now: Long, config: Config, sink: Sink) {
            for (i in 0 until n) {
                val b = BUTTONS[i]
                val d = decode(b.kind, if (i < raw.size) raw[i] else UNREAD, config.isFlipped(b))
                if (d == UNREAD) continue
                val was = dirs[i]
                if (!primed[i]) { primed[i] = true; dirs[i] = d; pressedAt[i] = now; nextRepeat[i] = Long.MAX_VALUE; continue }
                val hold = config.long(b)
                if (d == NONE) {
                    // released before the hold time: the short press
                    if (pendingHold[i]) {
                        pendingHold[i] = false
                        val a = config.action(b, UP)
                        if (a != Action.NOTHING) sink.fire(b, UP, a, false)
                    }
                    dirs[i] = NONE; continue
                }
                if (d != was) {
                    dirs[i] = d; pressedAt[i] = now; nextRepeat[i] = now + REPEAT_DELAY_MS
                    if (lastFireDir[i] == d && now - lastFireAt[i] < DEBOUNCE_MS) continue
                    lastFireAt[i] = now; lastFireDir[i] = d
                    if (hold != null) { pendingHold[i] = true; continue }      // decided on release or at the hold time
                    val a = config.action(b, d)
                    if (a != Action.NOTHING) sink.fire(b, d, a, false)
                    continue
                }
                if (pendingHold[i]) {
                    if (hold == null) { pendingHold[i] = false; continue }
                    if (now - pressedAt[i] >= LONG_PRESS_MS) { pendingHold[i] = false; sink.fire(b, d, hold, false) }
                    continue
                }
                // held the same way
                if (now - pressedAt[i] > MAX_HOLD_MS) continue
                if (now >= nextRepeat[i]) {
                    val a = config.action(b, d)
                    nextRepeat[i] = now + REPEAT_EVERY_MS
                    if (a.repeats) { lastFireAt[i] = now; sink.fire(b, d, a, true) }
                }
            }
        }
    }

    /**
     * Pure: whether a media key goes to Driftwood's own player: only while its source is selected ([inAppSource]) AND
     * it is playing. A paused or focus-lost in-app source keeps its mode, so without [playing] the keys would skip
     * its tracks (or restart its stream) instead of reaching the app that plays now.
     */
    fun mediaToInApp(inAppSource: Boolean, playing: Boolean): Boolean = inAppSource && playing

    /** Pure: whether a media session in [state] plays or is about to (PlaybackState: 3 playing, 4 to 6 and 8 to 11 winding, buffering, changing songs). */
    fun sessionActive(state: Int?): Boolean = state != null && (state in 3..6 || state in 8..11)

    /**
     * Pure: how good a media session is to send the car's track buttons to. What plays comes first, also in the moment
     * between two songs (a quick second "next" must not end up at the phone); then what is paused (2). One that says it plays
     * but has no song ([titled]; AutoKit always says so) stands behind one that really does. Among those that play the app in
     * [front], then Bluetooth, but behind CoastPlay's music where that plays too ([coastPlays]): it is the same phone, and what
     * Bluetooth says of it is often an old song. While nothing plays: the app on screen, then the one that played [last] (media/Media.kt), also
     * while it says it stopped, for a moment or for good; so with a map in front "play" goes back to what "pause" stopped,
     * not to a paused phone. After that Android's own order (the caller keeps it among equals). 0: not worth sending to
     * (another one that stopped, an error, nothing).
     */
    fun sessionScore(state: Int?, pkg: String?, front: Boolean = false, titled: Boolean = true, last: Boolean = false, coastPlays: Boolean = false): Int {
        val active = sessionActive(state)
        val base = when {
            active && titled -> if (state == 3) 100 else 90
            active -> 40
            state == 2 -> if (last) LAST_PAUSED else 20
            last && (state == null || state in 0..1) -> 41
            else -> return 0
        }
        return base + (if (front) 30 else 0) + (if (active && pkg?.contains("bluetooth", true) == true) (if (coastPlays) -5 else 5) else 0)
    }

    /** [sessionScore] of the one that played last, paused and not on screen. Driftwood's own player counts as much (it has no session). */
    const val LAST_PAUSED = 42

    /**
     * Pure: whether [pkg]'s player is the one on screen: the app in [front], or CoastPlay while its window is up ([coast]). Not
     * CoastPlay while something else is what is heard or was paused there ([aside]: Media.besidesCoast): its map is in front then,
     * not its music, and "play" goes back to the other one.
     */
    fun sessionFront(pkg: String?, front: String?, coast: Boolean, aside: Boolean): Boolean {
        val its = pkg in CoastPlaySwap.PACKAGES
        return if (its && aside) false else if (coast) its else pkg == front
    }

    /** One media session, as [bestSession] looks at it. [titled]: whether it has a song. */
    class Session(val pkg: String?, val state: Int?, val front: Boolean, val last: Boolean, val titled: () -> Boolean = { true })

    /**
     * Pure: which of [list] (Android's order: the newest player first) gets a track button ([sessionScore]; among equals the
     * first), or null when none counts more than [over]. Whether one that says it plays has a song is asked only where that
     * decides: its cover is unpacked each time.
     */
    fun bestSession(list: List<Session>, over: Int = 0): Int? {
        val active = list.filter { sessionActive(it.state) }
        val ask = active.size > 1 || (active.isNotEmpty() && over > 0) || (active.any { !it.front } && list.any { it !in active && (it.front || it.last) })
        val coast = active.any { it.pkg in CoastPlaySwap.PACKAGES && (!ask || it.titled()) }
        return list.map { sessionScore(it.state, it.pkg, it.front, !ask || it !in active || it.titled(), it.last, coast) }
            .withIndex().maxByOrNull { it.value }?.takeIf { it.value > over }?.index
    }

    /**
     * Pure: the log's line for a track button ([code]): what was sent ([did]) to whom ([to]; null: Android's media key, no
     * session took it), and every player there was with its state (PlaybackState: 2 paused, 3 playing; "-": it says none).
     */
    fun mediaLine(code: Int, did: String, to: String?, players: List<Pair<String, Int?>>): String =
        "media $code: $did -> ${to ?: "Android"}" +
            if (to == null) "" else " (${players.joinToString { (pkg, state) -> "$pkg ${state ?: "-"}" }})"

    /**
     * Pure: whether a media session takes the track buttons, by the [actions] it says it takes (PlaybackState.getActions):
     * next (32), previous (16), and play / pause (512) or play (4) and pause (2).
     */
    fun takesTracks(actions: Long): Boolean {
        fun all(m: Long) = actions and m == m
        return all(32L or 16L) && (all(512L) || all(4L or 2L))
    }

    /**
     * Pure: a press-and-hold decision for one button outside the poll (tests, Settings' live view): [heldMs] how long it
     * was held when released (or so far, [released] false). SHORT on a release before [LONG_PRESS_MS], LONG once held
     * that long, PENDING while still held and shorter.
     */
    enum class Hold { PENDING, SHORT, LONG }
    fun hold(heldMs: Long, released: Boolean): Hold = when {
        heldMs >= LONG_PRESS_MS -> Hold.LONG
        released -> Hold.SHORT
        else -> Hold.PENDING
    }

    // ---- poll back-off ----

    /** The longest wait between checks while the bridge is down: a bridge that comes back is used within ~2 s. */
    const val BACKOFF_MAX_MS = 2_000L

    /**
     * Pure: how long to wait before asking again after [failures] failed ticks in a row (bridge down): 0.5 s, 1 s,
     * then [BACKOFF_MAX_MS]. (It was 1 s up to 15 s, and the bridge's "not answering" was believed for 30 s: the
     * buttons took ~30 s to work after the bridge came up.) The wait ends early once another bridge call gets an
     * answer (CarButtonsRunner, [BACKOFF_SLICE_MS]).
     */
    fun backoffMs(failures: Int): Long = if (failures <= 0) TICK_MS else minOf(BACKOFF_MAX_MS, 500L shl minOf(failures - 1, 3))

    /** While backing off, how often the poller looks whether the bridge answered someone else meanwhile. */
    const val BACKOFF_SLICE_MS = 100L

    /**
     * With no bridge at all (most public cars: no bridge in Fisker's OTA updater), after this many refused checks in a
     * row (about a minute at [BACKOFF_MAX_MS]) the poller settles to [IDLE_BACKOFF_MS] instead of re-probing every 2 s
     * for the whole drive. Another bridge call getting an answer (the strip, Check again) still ends the wait at once.
     */
    const val IDLE_AFTER_FAILURES = 30
    const val IDLE_BACKOFF_MS = 30_000L
    /** How often a long (idle) wait looks whether someone else saw the bridge answer. */
    const val IDLE_SLICE_MS = 1_000L

    /** Pure: the wait after [failures] checks in a row that found no bridge at all: [backoffMs], then [IDLE_BACKOFF_MS]. */
    fun absentBackoffMs(failures: Int): Long = if (failures > IDLE_AFTER_FAILURES) IDLE_BACKOFF_MS else backoffMs(failures)

    /** Pure: the slice a wait of [totalMs] sleeps in: [BACKOFF_SLICE_MS] for the short waits, [IDLE_SLICE_MS] for idle ones. */
    fun backoffSliceMs(totalMs: Long): Long = if (totalMs > BACKOFF_MAX_MS) IDLE_SLICE_MS else BACKOFF_SLICE_MS

    /**
     * Pure: whether a back-off wait may end early. Only when the bridge was not up as the wait began ([wasUp])
     * and another bridge call has since got an answer ([upNow]). When the bridge was already up (it replied, but
     * every button read as an error, e.g. the VHAL still starting), the full wait runs: no 100 ms re-asking loop.
     */
    fun backoffEndsEarly(wasUp: Boolean, upNow: Boolean?): Boolean = !wasUp && upNow == true

    // ---- the work a press starts (climate and volume writes, one at a time) ----

    /** At most this many presses waiting or running (a first press waits behind the one running). */
    const val MAX_IN_FLIGHT = 2
    /** A repeat that waited longer than this is stale (the owner may have let go): dropped. */
    const val STALE_MS = 300L

    /**
     * Pure: whether a press is taken on ([inFlight]: presses waiting or running now). A held button's repeat only while
     * nothing is in flight (repeats never pile up behind a slow write); a first press while fewer than
     * [MAX_IN_FLIGHT] are (so a quick second press still counts; the volume's gather in AmpVolume.Roll).
     */
    fun admit(inFlight: Int, repeat: Boolean): Boolean = if (repeat) inFlight <= 0 else inFlight < MAX_IN_FLIGHT

    /** Pure: whether a press taken at [queuedAt] is stale when its turn comes at [now] (repeats only: a press is kept). */
    fun stale(queuedAt: Long, now: Long, repeat: Boolean): Boolean = repeat && now - queuedAt > STALE_MS

    // ---- climate targets while a rocker repeats ----

    /** How long a value sent from here stands in for the car's reading (which follows a moment later). */
    const val PENDING_MS = 2_500L

    /**
     * Pure: the base for the next step: the value last sent from here while it's fresh ([pendingAgeMs] up to
     * [PENDING_MS]), else the car's reading [current] (null: not read).
     */
    fun <T> base(current: T?, pending: T?, pendingAgeMs: Long?): T? =
        if (pending != null && pendingAgeMs != null && pendingAgeMs in 0..PENDING_MS) pending else current

    /**
     * Pure: which set temperatures change for a step of [driverSide]'s rocker: the climate strip's rule (bb
     * ClimateScreen, BbDashboard.onTemp): with the temperatures linked ([synced]), both sides follow; else only that
     * side. Linked state unknown (null) counts as separate.
     */
    fun tempTargets(driverSide: Boolean, synced: Boolean?): List<ClimateControl.Temp> = when {
        synced == true -> listOf(ClimateControl.Temp.DRIVER, ClimateControl.Temp.PASSENGER)
        driverSide -> listOf(ClimateControl.Temp.DRIVER)
        else -> listOf(ClimateControl.Temp.PASSENGER)
    }

    /** Pure: the words shown after a temperature change, in the unit the strip shows ("Driver 21.5°", "Both 72°" when linked). */
    fun tempNote(targets: List<ClimateControl.Temp>, celsius: Double, fahrenheit: Boolean): String {
        val who = if (targets.size > 1) "Both" else targets.firstOrNull()?.label ?: "Temperature"
        return "$who ${ClimateControl.tempDisplay(celsius, fahrenheit)}"
    }
}
