package org.oceanlive.nova.icc

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.link.Gear
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ln

/**
 * Settings, Display, "Screen sleep time": how long the centre screen stays ready after the driver left the car, in
 * seconds. The car keeps the number itself ([GET] reads it, [SET] sets it, VhalBridge.writeSleep). It is read first and
 * shown whatever it is; nothing is sent until the driver changes it, then once, and read back.
 *
 * Fisker's launcher reads the same number and knows three times only; any other may stop it with an error. So while that
 * launcher can run, only its own are offered ([offered]), and it is brought back only after the car has one of them again
 * ([beforeLauncher]; FiskerLauncher.run). Which three they are goes by the launcher's own version ([ownTimes]). It can also
 * come back without Driftwood: after a Fisker update Driftwood sets the time right itself ([launcherSeen]), after a factory
 * reset it isn't there any more, so the setting asks for one of Fisker's times before (ui/ScreenSleepSettings.kt).
 */
object ScreenSleep {
    /**
     * Whether it was tried in the owner's car (docs/vhal-confirmed.md, "Screen sleep time"). false: the owner's car only,
     * and only with its switch "New car controls (untested)" on (OwnerPreview.newControls); every other build leaves the
     * setting out, and VhalBridge refuses to send it.
     */
    const val CONFIRMED = false

    /** Whether the setting is drawn in this build. */
    val offeredHere: Boolean get() = CONFIRMED || OwnerPreview.untriedCommands
    /** Whether it may go out now. */
    val mayChange: Boolean get() = CONFIRMED || OwnerPreview.newControls

    const val GET = VhalBridge.WriteRules.SLEEP_STATUS
    const val SET = VhalBridge.WriteRules.SLEEP_SET

    /** The steps, 10 s to 24 h: all that is ever sent (the bridge's own list). */
    val STEPS: List<Int> get() = VhalBridge.WriteRules.SLEEP_VALUES
    /** What Fisker's launcher knows: up to its version 1.1.49, and from 1.1.51 on. [DAY] is in both. */
    val OLDER = setOf(10, 1800, 86400)
    val NEWER = setOf(30, 7200, 86400)
    const val DAY = 86400

    // ---- pure ----

    /** Pure: "30 s", "5 min", "2 h", "1 h 30 min". */
    fun label(seconds: Int): String = when {
        seconds < 60 -> "$seconds s"
        else -> listOf(seconds / 3600 to "h", seconds % 3600 / 60 to "min", seconds % 60 to "s").filter { it.first > 0 }.joinToString(" ") { "${it.first} ${it.second}" }
    }

    /** Pure: a car's reading as seconds; null: none. */
    fun seconds(raw: String?): Int? = raw?.trim()?.toDoubleOrNull()?.takeIf { it in 0.0..1e9 }?.toInt()

    private val VERSION = Regex("""\b1\.1\.(\d{1,3})\b""")
    /**
     * Pure: the three times of the launcher that calls itself [version] ("APK-1.1.49-RC81"); null: not known. Then what the
     * car had before Driftwood ever set it ([before]) tells, where only one list has it.
     */
    fun ownTimes(version: String?, before: Int?): Set<Int>? {
        val patch = version?.let { VERSION.find(it) }?.groupValues?.get(1)?.toIntOrNull()
        return when {
            patch != null && patch <= 49 -> OLDER
            patch != null && patch >= 51 -> NEWER
            before != null && before != DAY && before in OLDER -> OLDER
            before != null && before != DAY && before in NEWER -> NEWER
            else -> null
        }
    }

    /** Pure: whether Fisker's launcher may read the number: anything but hidden or gone. Not looked yet, or not known: it may. */
    fun launcherReads(launcher: FiskerLauncher.State?): Boolean = launcher != FiskerLauncher.State.REMOVED && launcher != FiskerLauncher.State.UNINSTALLED

    /**
     * Pure: what the setting offers, the car's present value [now] always among them. With the launcher there ([reads]) its
     * [own] times alone; where they aren't known, only the one that every version has.
     */
    fun offered(now: Int, reads: Boolean, own: Set<Int>?): List<Int> = ((if (reads) own ?: setOf(DAY) else STEPS.toSet()) + now).sorted()

    /** Pure: the next one of [list] after [at], up or down; null: there is none. */
    fun next(list: List<Int>, at: Int, up: Boolean): Int? = if (up) list.firstOrNull { it > at } else list.lastOrNull { it < at }

    /** What has to happen before Fisker's launcher comes back. */
    sealed class Back {
        /** The car has a time the launcher knows. */
        object Go : Back()
        /** First this one. */
        data class Put(val seconds: Int) : Back()
        /** The car's number can't be read, and Driftwood has changed it before. */
        object Stop : Back()
    }

    /**
     * Pure: [now] the car's number (null: not read), [own] the launcher's times (null: not known), [before] what the car had
     * before Driftwood set it, [touched]: Driftwood has sent one, or may have (in this install). [here]: this build has the
     * setting. Where the launcher's times are known it comes back at one of those alone, whoever set the number.
     */
    fun back(now: Int?, own: Set<Int>?, before: Int?, touched: Boolean, here: Boolean = true): Back = when {
        // nothing of Driftwood's doing, and it couldn't set another: as it was before there was this setting
        !touched && !here -> Back.Go
        now == null -> if (touched) Back.Stop else Back.Go
        now == DAY || (own != null && now in own) -> Back.Go
        // not known which launcher, and Driftwood never set it: one of Fisker's six, or a number Driftwood can't have sent
        !touched && own == null && (now !in STEPS || now in OLDER || now in NEWER) -> Back.Go
        before != null && (own == null || before in own) -> Back.Put(before)
        own != null -> Back.Put(own.minByOrNull { abs(ln(it.toDouble()) - ln(now.coerceAtLeast(1).toDouble())) } ?: DAY)
        else -> Back.Put(DAY)
    }

    /**
     * Pure: whether [now], just read, is to be kept as what the car had before Driftwood: a time of Fisker's launcher, but
     * none that Driftwood may have sent ([ours]), and none of the other list, by the launcher's version ([own]) or, where
     * that isn't known, by what is kept already ([had]). [DAY], which is in both, never takes the place of another one.
     */
    fun worthKeeping(now: Int, had: Int?, ours: Set<Int>, own: Set<Int>?): Boolean = when {
        now == had || now in ours -> false
        own != null -> now in own && (now != DAY || had == null || had !in own)
        now == DAY -> had == null
        else -> (now in OLDER || now in NEWER) && (had == null || had == DAY || (had in OLDER) == (now in OLDER))
    }

    /** How a change went. */
    sealed class Outcome {
        data class Done(val seconds: Int) : Outcome()
        /** Sent, and the car still reads [seconds]. */
        data class Kept(val seconds: Int) : Outcome()
        /** Sent, but the car's number couldn't be read afterwards. */
        object NotRead : Outcome()
        /** Nothing was changed: why. */
        data class No(val why: String) : Outcome()
    }

    /** Pure: the line under the setting after a change. */
    fun words(o: Outcome): String = when (o) {
        is Outcome.Done -> "The car has it now: ${label(o.seconds)}"
        is Outcome.Kept -> "The car kept ${label(o.seconds)}. It didn't take the new time"
        Outcome.NotRead -> "Sent, but the car doesn't say what it has now"
        is Outcome.No -> o.why
    }

    // ---- the car ----

    const val READ_BACK_MS = 4_000L
    private const val READ_STEP_MS = 400L
    /** After the last tap on minus or plus, so that a run of taps is sent once. */
    const val SETTLE_MS = 1_200L

    /** One change at a time, and none while Fisker's launcher is on its way back. */
    private val lock = Any()
    @Volatile internal var sleep: (Long) -> Unit = { Thread.sleep(it) }
    @Volatile internal var launcherState: (Context) -> FiskerLauncher.State = { FiskerLauncher.state(it) }
    @Volatile internal var launcherVersion: (Context) -> String? = { versionOf(it) }
    /** Whether this build has the setting ([offeredHere]). */
    @Volatile internal var here: () -> Boolean = { offeredHere }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("nova", Context.MODE_PRIVATE)
    private const val KEY_BEFORE = "screenSleepBefore"
    private const val KEY_OURS = "screenSleepOurs"
    private fun before(c: Context): Int? = prefs(c).getInt(KEY_BEFORE, -1).takeIf { it >= 0 }
    /**
     * Every time Driftwood has sent or may have sent: all of them, not the last one alone. With no answer from the bridge
     * the car can still have the one before, and that isn't the car's own either.
     */
    private fun ours(c: Context): Set<Int> = prefs(c).getString(KEY_OURS, null).orEmpty().split(',').mapNotNull { it.toIntOrNull() }.toSet()
    private fun setOurs(c: Context, all: Set<Int>) { prefs(c).edit().putString(KEY_OURS, all.joinToString(",")).commit() }

    /** What the launcher calls itself, also while it is hidden; null: it isn't there, or doesn't say. */
    private fun versionOf(c: Context): String? = runCatching {
        val pm = c.packageManager
        @Suppress("DEPRECATION")
        val res = pm.getResourcesForApplication(pm.getApplicationInfo(FiskerLauncher.PACKAGE, PackageManager.MATCH_UNINSTALLED_PACKAGES))
        res.getIdentifier("fsr_settings_vehicle_and_software_current_actual_version", "string", FiskerLauncher.PACKAGE).takeIf { it != 0 }?.let { res.getString(it) }
    }.getOrNull()

    /** The car's number, or null. Blocks. */
    internal fun read(): Int? = seconds((VhalBridge.read(GET) as? VhalBridge.Result.Ok)?.value)

    /** What the car has that isn't Driftwood's doing is what goes back before Fisker's launcher does ([worthKeeping]). */
    private fun remember(c: Context, now: Int) {
        if (worthKeeping(now, before(c), ours(c), ownTimes(launcherVersion(c), null))) prefs(c).edit().putInt(KEY_BEFORE, now).commit()
    }

    private fun own(c: Context): Set<Int>? = ownTimes(launcherVersion(c), before(c))

    /** Sends [value] once and waits for the car to say so. Blocks, off the main thread. */
    internal fun set(c: Context, value: Int): Outcome = synchronized(lock) {
        val now = read() ?: return Outcome.No("The car's own time couldn't be read, so nothing was changed")
        remember(c, now)
        if (now == value) return Outcome.Done(value)
        // as it is now: the launcher may have come back since the page was opened
        if (value !in offered(now, launcherReads(launcherState(c)), own(c))) return Outcome.No("Fisker's launcher doesn't know ${label(value)}, so nothing was changed")
        put(c, value)
    }

    private fun put(c: Context, value: Int): Outcome {
        val had = ours(c)
        // kept before it goes out: whatever happens then, Driftwood knows that the number may be its own
        setOurs(c, had + value)
        val r = VhalBridge.writeSleep(value)
        if (r is VhalBridge.Result.Err && !VhalBridge.unanswered(r.message)) {
            setOurs(c, had)                                           // it never went out, or the bridge said no
            return Outcome.No(refusal(r.message))
        }
        var last: Int? = null
        var left = READ_BACK_MS
        while (left > 0) {
            sleep(READ_STEP_MS); left -= READ_STEP_MS
            last = read() ?: last
            if (last == value) return Outcome.Done(value)
        }
        return last?.let { Outcome.Kept(it) } ?: Outcome.NotRead
    }

    /** Pure: the bridge's refusal in a driver's words. */
    internal fun refusal(message: String): String = when {
        "Park" in message -> "Only in Park"
        "Demo" in message -> "Not while the demo car is on"
        "not tried" in message -> "To change it, ${OwnerPreview.newControlsOff}"
        VhalBridge.FLASHING in message -> "Not now: ${VhalBridge.FLASHING}"
        VhalBridge.NOT_AVAILABLE in message -> "Nothing was changed. $NO_BRIDGE"
        else -> NOT_TAKEN
    }
    private const val NOT_TAKEN = "The car didn't take it"
    const val NO_BRIDGE = "Needs the vehicle-data bridge, which isn't answering"

    /**
     * Before Fisker's launcher comes back ([then] brings it): the car gets a time again that the launcher knows, and has
     * to say so. Null: done, else why the launcher stays hidden. Blocks, off the main thread; no change can come between.
     */
    fun <T> beforeLauncher(c: Context, refused: (String) -> T, then: () -> T): T = synchronized(lock) {
        waiting?.cancel(false)
        state.value = state.value.copy(wanted = null)
        val now = read()
        if (now != null) remember(c, now)
        val stays = "Fisker's launcher stays hidden: it may stop with an error at a screen sleep time it doesn't know"
        when (val b = back(now, own(c), before(c), ours(c).isNotEmpty(), here())) {
            Back.Go -> then()
            Back.Stop -> refused("$stays, and the car's own couldn't be read. Try again")
            is Back.Put -> if (!here()) refused("$stays. The car has ${now?.let { label(it) }}, and this Driftwood can't change that. Set ${label(b.seconds)} with the Driftwood that has Screen sleep time, then try again")
                else when (val o = put(c, b.seconds)) {
                    is Outcome.Done -> { putFor(b.seconds); then() }
                    else -> refused("$stays, and ${label(b.seconds)} couldn't be set. ${words(o)}")
                }
        }
    }
    private fun putFor(seconds: Int) { state.value = state.value.copy(now = seconds, wanted = null, note = "Set to ${label(seconds)} for Fisker's launcher") }

    // ---- the launcher came back without Driftwood ----

    /** How long until it is tried again, while the car isn't in Park or doesn't answer. */
    const val MEND_EVERY_MS = 20_000L
    private var mending: ScheduledFuture<*>? = null                    // the worker's alone

    /**
     * Fisker's launcher as it was just looked for (ClimateOverlay.refreshLauncher: when Driftwood starts, and after each
     * change of it). A Fisker update, or a hand at a computer, can bring it back while the car has a time of Driftwood's that
     * it doesn't know. Then the car gets one that it does, once, as soon as it is in Park and answers ([mend]).
     */
    fun launcherSeen(context: Context, launcher: FiskerLauncher.State) {
        val c = context.applicationContext ?: context
        if (!here() || ours(c).isEmpty()) return
        worker.execute { mending?.cancel(false); mending = null; if (there(launcher)) mendIn(c, 0) }
    }
    private fun there(launcher: FiskerLauncher.State) = launcherReads(launcher) && launcher != FiskerLauncher.State.UNKNOWN
    private fun mendIn(c: Context, ms: Long) {
        mending = worker.schedule({ if (!runCatching { mend(c) }.getOrDefault(true)) mendIn(c, MEND_EVERY_MS) }, ms, TimeUnit.MILLISECONDS)
    }

    /** See [launcherSeen]. Whether that is settled; false: not now, try again. Blocks, off the main thread. */
    internal fun mend(c: Context): Boolean = synchronized(lock) {
        if (!CONFIRMED && !VhalBridge.ownerBuild()) return true       // nothing may go out: the setting says what to do
        if (VhalBridge.gear() != Gear.P) return false
        val now = read() ?: return false
        if (now !in ours(c) || !there(launcherState(c))) return true
        val to = (back(now, own(c), before(c), touched = true) as? Back.Put)?.seconds ?: return true
        val o = put(c, to)
        runCatching { android.util.Log.i("ScreenSleep", "Fisker's launcher is back at a screen sleep time it doesn't know: $now -> $to: ${words(o)}") }
        if (o is Outcome.Done) putFor(to)
        !(o is Outcome.No && o.why != NOT_TAKEN)
    }

    // ---- the setting ----

    /**
     * What the setting shows. [now]: the car's number, null while it isn't read ([asked]: it was tried). [wanted]: tapped
     * and on its way. [reads], [own]: see [offered]. [note]: how the last change went.
     */
    data class Shown(val now: Int? = null, val asked: Boolean = false, val wanted: Int? = null, val reads: Boolean = true, val own: Set<Int>? = null, val note: String? = null) {
        val at: Int? get() = wanted ?: now
        /** The step up or down from what is shown; null: none. */
        fun step(up: Boolean): Int? = now?.let { n -> next(offered(n, reads, own), at ?: n, up) }
        /** The car has a number that Fisker's launcher, which is there, may not know. */
        val foreign: Boolean get() = reads && now != null && now != DAY && own != null && now !in own
        /** What is shown isn't one of the launcher's times, or not known to be one. */
        val notFiskers: Boolean get() = at.let { it != null && it != DAY && (own == null || it !in own) }
    }

    private val state = MutableStateFlow(Shown())
    val shown: StateFlow<Shown> get() = state
    private val worker by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "screen-sleep").apply { isDaemon = true } } }
    @Volatile private var waiting: ScheduledFuture<*>? = null

    /** Reads the car and looks for Fisker's launcher; sends nothing. */
    fun refresh(context: Context) {
        val c = context.applicationContext
        worker.execute { runCatching {
            val now = synchronized(lock) { read()?.also { remember(c, it) } }
            val reads = launcherReads(launcherState(c)); val own = own(c)
            state.value = state.value.let { it.copy(now = now ?: it.now, asked = true, reads = reads, own = own) }
        } }
    }

    /** A tap on minus or plus: shown at once, sent once the taps stop ([SETTLE_MS]). Goes on when the page is left. */
    fun step(context: Context, up: Boolean) {
        val c = context.applicationContext
        val to = state.value.step(up) ?: return
        waiting?.cancel(false)
        state.value = state.value.copy(wanted = to, note = null)
        waiting = worker.schedule({
            val o = runCatching { set(c, to) }.getOrElse { Outcome.No("The car didn't take it") }
            val now = when (o) { is Outcome.Done -> o.seconds; is Outcome.Kept -> o.seconds; else -> runCatching { read() }.getOrNull() }
            state.value = state.value.let { s ->
                // tapped again meanwhile: that one is still to come
                if (s.wanted != to) s.copy(now = now ?: s.now) else s.copy(now = now ?: s.now, wanted = null, note = words(o))
            }
        }, SETTLE_MS, TimeUnit.MILLISECONDS)
    }

    /** Tests and the picture tests. */
    internal fun setForPreview(s: Shown) { state.value = s }
    internal fun resetForTest() {
        waiting?.cancel(false); state.value = Shown()
        sleep = { Thread.sleep(it) }; launcherState = { FiskerLauncher.state(it) }; launcherVersion = { versionOf(it) }; here = { offeredHere }
    }
}
