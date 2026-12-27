package org.oceanlive.nova.icc

import org.oceanlive.nova.media.LastPlayer
import java.util.TimeZone

/**
 * The car's hardware keys (icc/CarKeys.kt) as the car writes them to its log, whichever app is in front:
 *
 *   01-05 10:20:11.672 D/CAR.INPUT( 1000: 2818): HK event received! keycode:287 action:0 repeat:0 flags:0
 *
 * (action 0 down, 1 up.) The key event itself goes to the focused window only, so with another app in front this is the
 * only way to hear of a press. All pure, tested with a real excerpt (CarKeyLogTest): reading a line, which lines count,
 * and which presses Driftwood acts on from here. CarKeyLogReader runs the reading, CarKeyOnce keeps a press that comes
 * both ways to one act.
 *
 * What counts: a line of exactly that form, written by the car's own software (any app may write to the log: the writer's
 * uid must be one of the car's own, as for the gear: HeadUnit.gearLineTrusted; a log without uids is not used at all),
 * at most [FRESH_MS] old, and not read before.
 */
object CarKeyLog {
    const val TAG = "CAR.INPUT"

    /**
     * The codes below this mean something to Android (media next, volume up): the app in front, or Android itself, gets
     * the event and acts on it, and from the log nothing can take it away. So only the car's own codes act from here.
     */
    const val FIRST_CAR_CODE = 284

    /** A line older than this when it is read never acts. */
    const val FRESH_MS = 1_500L
    /** The clocks of the line and of the look at it are the same one: only rounding, or a clock just set, puts it ahead. */
    private const val AHEAD_MS = 1_000L

    /** One key line: [uid] who wrote it (null: this log doesn't say). */
    data class Line(val code: Int, val down: Boolean, val repeat: Int, val uid: Int?)

    private const val WORDS = "HK event received!"
    private val EVENT = Regex("""^HK event received! keycode:(\d{1,5}) action:([01]) repeat:(\d{1,5})(?: flags:\S+)?\s*$""")

    /** Pure: a "logcat -v time -v uid" line as a key line, or null. */
    fun parse(line: String): Line? {
        if (WORDS !in line || !LogText.whole(line)) return null
        val h = HeadUnit.head(line)?.takeIf { it.tag == TAG } ?: return null
        val (code, action, repeat) = EVENT.matchEntire(h.text)?.destructured ?: return null
        return Line(code.toInt(), action == "0", repeat.toInt(), h.uid)
    }

    private val TIME = Regex("""^(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d\d\d) """)

    /**
     * Pure: how long ago [line] was written, or null without a time in it. Compared as the clock on the wall shows it, so
     * the hour that comes twice in autumn doesn't make a line an hour old.
     */
    fun ageMs(line: String, nowMs: Long, tz: TimeZone): Long? {
        val (mo, d, h, mi, s, ms) = TIME.find(line)?.destructured ?: return null
        val shown = nowMs + tz.getOffset(nowMs)
        val cal = java.util.GregorianCalendar(TimeZone.getTimeZone("UTC")).apply { timeInMillis = shown }
        val year = cal.get(java.util.Calendar.YEAR)
        fun inYear(y: Int): Long { cal.clear(); cal.set(y, mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), s.toInt()); return cal.timeInMillis + ms.toInt() }
        // the line has no year: the one that puts it nearest (a press as the year turns)
        return listOf(year, year - 1, year + 1).map { shown - inYear(it) }.minBy { kotlin.math.abs(it) }
    }

    /** One event from the log that may act: its age when it was read. */
    data class Event(val code: Int, val down: Boolean, val repeat: Int, val ageMs: Long)

    /**
     * What the log gives, piece by piece, as the events that count (see the class comment). [trusted]: whether a uid is one
     * of the car's own; [now]: the clock on the wall. One per reader: a line read before a restart is not taken again.
     */
    class Intake(private val trusted: (Int) -> Boolean, private val now: () -> Long, private val tz: () -> TimeZone = { TimeZone.getDefault() }) {
        private val cut = LogText.Cutter()
        private val before = LinkedHashSet<String>()

        /** A key line by the car's own software was read: this car writes them, and says so. */
        @Volatile var seen = false
            private set
        /** A key line without its writer was read: nothing of this log may act. */
        @Volatile var unsigned = false
            private set

        /** A new stream: half a line of the last one is nothing. */
        fun fresh() = cut.fresh()

        fun text(t: String): List<Event> {
            val out = ArrayList<Event>(2)
            cut.add(t) { l -> line(l)?.let { out += it } }
            return out
        }

        fun line(l: String): Event? {
            val k = parse(l) ?: return null
            if (k.uid == null) { unsigned = true; return null }
            if (!trusted(k.uid)) return null
            seen = true
            val age = ageMs(l, now(), tz()) ?: return null
            if (age !in -AHEAD_MS..FRESH_MS || !before.add(l)) return null
            if (before.size > KEPT) before.iterator().let { it.next(); it.remove() }
            return Event(k.code, k.down, k.repeat, age.coerceAtLeast(0))
        }

        private companion object { const val KEPT = 64 }
    }

    // ---- which presses act from here ----

    /** What Driftwood does with the car's keys it reads in the log now. */
    enum class Scope {
        /** Nothing: the log isn't read, or another app has the keys. */
        NONE,
        /** Everything but the tracks: CoastPlay is on screen or what plays ([scope]), so next, previous and play / pause are its own. */
        NOT_TRACKS,
        ALL,
    }

    private val TRACKS = setOf(CarButtons.Action.NEXT_TRACK, CarButtons.Action.PREVIOUS_TRACK, CarButtons.Action.PLAY_PAUSE)

    /**
     * Pure: [Scope] now. Nothing while the log isn't read ([reading]), or while Fisker's launcher is shown or not looked for
     * yet ([launcher]): its input service gets these keys and acts on them. [coast]: CoastPlay has the screen
     * and its tracks to itself ([coastsTracks]). Over AutoKit nothing with "Keys over AutoKit" off ([overAutoKit]): AutoKit has its keys to itself.
     * [coastPlays]: CoastPlay's music plays behind the app in front, and its media session doesn't say it takes the track
     * buttons ([coastKeepsTracks]): Driftwood couldn't hand them on, so they stay CoastPlay's, as before the log was read.
     */
    fun scope(reading: Boolean, launcher: FiskerLauncher.State?, front: String?, coast: Boolean, overAutoKit: Boolean, coastPlays: Boolean = false): Scope = when {
        !reading || launcher == null || launcher == FiskerLauncher.State.INSTALLED -> Scope.NONE
        coast -> Scope.NOT_TRACKS
        !overAutoKit && ProjectionFront.isProjection(front) -> Scope.NONE
        coastPlays -> Scope.NOT_TRACKS
        else -> Scope.ALL
    }

    /** Pure: whether the player the track buttons are about now ([last]: Media.last) is CoastPlay with a session that doesn't take them. */
    fun coastKeepsTracks(last: LastPlayer.Player?): Boolean = last != null && last.pkg in CoastPlaySwap.PACKAGES && last.session && !last.takesTracks

    /**
     * Pure: whether the tracks are CoastPlay's own to do while it has the screen ([coast]): not while something else is heard
     * ([besides]), and not while CoastPlay is the player they are about ([last]) and its session takes them. Then Driftwood
     * sends them there, as it does with any other app in front: on some cars CoastPlay does nothing with the keys itself.
     */
    fun coastsTracks(coast: Boolean, besides: Boolean, last: LastPlayer.Player?): Boolean = coast && !besides &&
        !(last != null && last.pkg in CoastPlaySwap.PACKAGES && last.session && last.takesTracks)

    /**
     * Pure: whether CoastPlay has the screen: its app is in [front], or its drive window is up ([window]). Without the
     * floating buttons' service nobody says what is in front (null): then it may be, if it is on the car ([installed]).
     */
    fun coastOnScreen(front: String?, window: Boolean, installed: Boolean): Boolean =
        window || if (front != null) front in CoastPlaySwap.PACKAGES else installed

    /**
     * Pure: whether a press of [code], which does [action] (null: nobody mapped it; Path passes it on), is Driftwood's
     * from the log. SettingsProvider's /claimed lists the same presses, so CoastPlay and Driftwood never both act.
     */
    fun takes(scope: Scope, code: Int, action: CarButtons.Action?): Boolean = code >= FIRST_CAR_CODE && when (scope) {
        Scope.NONE -> false
        Scope.NOT_TRACKS -> action !in TRACKS
        Scope.ALL -> true
    }

    /**
     * Pure: whether a press left to CoastPlay by [takes] is Driftwood's after all: CoastPlay came on screen only [sinceMs] ago,
     * and what it last read from /claimed ([listed]) still says Driftwood acts on it. It leaves the press alone until it has
     * read again, so nobody would act.
     */
    fun stillListed(listed: Boolean, sinceMs: Long): Boolean = listed && sinceMs in 0..REREAD_MS
    /**
     * Pure: with CoastPlay on screen and the tracks Driftwood's, whether a track press is CoastPlay's all the same: it hasn't read yet
     * ([listed]) that Driftwood acts on it, so it does itself.
     */
    fun notYetListed(scope: Scope, action: CarButtons.Action?, listed: Boolean): Boolean = scope == Scope.ALL && action in TRACKS && !listed
    /** The notice to CoastPlay (SettingsProvider.NOTIFY_AFTER_MS), and its reading again. */
    const val REREAD_MS = 1_000L

    // ---- reading it ----

    /** "-T 1": from now on (the last line of any kind may come again). "-v uid": who wrote it. Only the car's key tag. */
    val LOGCAT = listOf("logcat", "-v", "time", "-v", "uid", "-T", "1", "$TAG:D", "*:S")

    /**
     * The same as a shell command over the car's ADB. It ends when its input does (the stream closed, or Driftwood gone):
     * logcat alone would go on, unseen, until its next line. And when logcat ends, so does the stream.
     */
    val SHELL = "exec 3<&0; " + LOGCAT.joinToString(" ") { if ('*' in it) "'$it'" else it } +
        " 3<&- & P=$!; { read X <&3; kill \$P; } & R=$!; exec 3<&-; wait \$P; kill \$R"

    /** The group that may read the whole log (Android's AID_LOG). It comes with READ_LOGS, but only to a process started after that. */
    private const val LOG_GROUP = "1007"

    /** Pure: whether a process may read the whole log, by its /proc/self/status. */
    fun mayRead(procStatus: String): Boolean = procStatus.lineSequence().firstOrNull { it.startsWith("Groups:") }
        ?.removePrefix("Groups:")?.trim()?.split(' ', '\t')?.contains(LOG_GROUP) == true

    /** A reading that ran this long was a good one: the next pause is the first again. */
    const val GOOD_RUN_MS = 60_000L

    /**
     * Pure: whether Driftwood's own logcat is read, given that it may be: not after [bad] readings in a row that ended at once
     * ([SHORT_RUN_MS]; a car whose software won't start it). Then the car's ADB is tried, until that isn't there either.
     */
    fun ownFirst(bad: Int): Boolean = bad < 3
    const val SHORT_RUN_MS = 3_000L

    /** Pure: the pause before the log is read again after [fails] readings in a row that didn't last: 1 s, doubling to 60 s. */
    fun retryMs(fails: Int): Long = (1_000L shl (fails - 1).coerceIn(0, 6)).coerceAtMost(60_000L)

    /**
     * How the reading stands, with Settings' one line for it ("Keys over other apps"). [works]: the presses over other
     * apps are Driftwood's now.
     */
    enum class State(val line: String, val works: Boolean = false) {
        LOOKING("Looking whether this car lets Driftwood read them"),
        OFF("Off: the keys work only while Driftwood is in front"),
        BUTTONS_OFF("Needs \"Use the car's buttons\" on"),
        FISKER("Not while Fisker's launcher is there: it handles these keys itself"),
        ASLEEP("Waiting for the car to be on"),
        /** It reads, and no key line has come yet on this car. */
        LISTENING("On. Press a wheel button now to check it"),
        WORKS("Works over every app", true),
        NO_WRITER("Not on this car: its log doesn't say who wrote a key press"),
        NO_ACCESS("Missing: Driftwood may not read the car's log yet"),
        RESTART("Missing: Driftwood has to restart once before it may read the car's log"),
        AGAIN("The car's log stopped. Driftwood is trying again"),
    }

    /**
     * Pure: Settings' one line. [bridge]: whether the vehicle-data bridge answers, which the volume goes through
     * (CarKeys.volumeNeedsBridge). [tracks]: whether next, previous and play are Driftwood's over other apps: not while
     * nobody says what is in front and it may be CoastPlay ([coastOnScreen]).
     */
    fun line(on: Boolean, state: State, bridge: Boolean, tracks: Boolean = true): String = when {
        !on -> State.OFF.line
        !state.works -> state.line
        !bridge && !tracks -> "Not yet: the volume needs the vehicle-data bridge, next and play the floating buttons"
        !bridge -> "Works, but not for the volume: that needs the vehicle-data bridge"
        !tracks -> "Works for the volume. Next, previous and play need Driftwood's floating buttons switched on"
        else -> state.line
    }

    /** Pure: why the log isn't read now, or null: it should be. */
    fun waits(on: Boolean, buttonsOn: Boolean, launcher: FiskerLauncher.State?, carOn: Boolean): State? = when {
        !buttonsOn -> State.BUTTONS_OFF
        !on -> State.OFF
        launcher == null -> State.LOOKING
        launcher == FiskerLauncher.State.INSTALLED -> State.FISKER
        !carOn -> State.ASLEEP
        else -> null
    }

    /** Pure: what is missing when neither way to the log is there. [granted]: READ_LOGS is given, but not to this process yet. */
    fun missing(granted: Boolean): State = if (granted) State.RESTART else State.NO_ACCESS
}
