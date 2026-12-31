package org.oceanlive.nova.media

import android.content.Context
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import org.oceanlive.nova.icc.DriveLog
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.FiskerLauncher
import org.oceanlive.nova.icc.LocalAdb
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * The car's sound on the car: Android's equalizer and the car's own sound library, and where the amplifier has them two car
 * signals for the outer tones ([SoundRules]). It sends while a finger drags at most four times a second, once at its end, and once
 * after the start; after each change it looks what the amplifier says to it. Each driver keeps their own (profile/Profiles.kt). Its
 * own thread.
 */
object CarSound {
    private const val TAG = "CarSound"
    private const val PREFS = "nova"
    internal const val KEY = "carSound"
    /** There while the driver now has no sound of their own yet: what is kept is the one of the driver before (profile/Profiles.kt). */
    internal const val KEY_BEFORE = "carSoundOfTheDriverBefore"
    /** How big the car's sound system is, as the car says it ([SoundRules.biggest]), and whether its amplifier was seen with the outer tones. */
    private const val KEY_SIZE = "soundSystemSize"
    private const val KEY_OUTER = "soundOuterTones"
    /** Whether its amplifier has ever said how surround is. */
    private const val KEY_SURROUND = "soundSurround"
    /** The outer tones that went out from here ever. */
    private const val KEY_TOUCHED = "soundOuterTouched"
    /** The car's sound library (its permission file names it; the manifest asks for it, not required). */
    private const val LIBRARY = "com.harman.audioeffect"
    /** The one session its effects take. */
    private const val SESSION = 1

    const val SURROUND_STATUS = "FISKER_BUS1_AMP_SURRNDCTRLSTS"
    /** What the amplifier says about it: for the log, as their scale isn't known. The last two are the outer tones: there or not ([SoundRules.five]). */
    private val STATUS = listOf("FISKER_BUS1_AMP_LOFRQAUDIOSETSTS", "FISKER_BUS1_AMP_MIDFRQAUDIOSETSTS", "FISKER_BUS1_AMP_HIFRQAUDIOSETSTS", "FISKER_BUS1_AMP_BALSETSTS", "FISKER_BUS1_AMP_FADERSETSTS", SURROUND_STATUS,
        "FISKER_BUS1_AMP_SUBBASSFRQAUDIOSETSTS", "FISKER_BUS1_AMP_HITREBFRQAUDIOSETSTS")

    /**
     * [here]: the car has the library (null: not looked yet); [five]: its amplifier has the outer tones too; [failed]: it didn't take the last
     * change; [els]: it says it has the biggest sound system, ELS STUDIO 3D; [surround]: as the amplifier reads (null: not read); [flat]: heard flat for a moment, to compare; [around]: false, once
     * the amplifier answered and said nothing about surround: this car hasn't got it; [kept]: what the car didn't do of the last change.
     */
    data class State(val settings: SoundRules.Settings = SoundRules.Settings(), val here: Boolean? = null, val failed: Boolean = false, val surround: Boolean? = null, val five: Boolean = false, val flat: Boolean = false,
        val around: Boolean = true, val kept: String? = null, val els: Boolean = false)

    private val state = MutableStateFlow(State())
    val flow: StateFlow<State> get() = state
    private val worker by lazy { Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "car-sound").apply { isDaemon = true } } }

    /** What takes the numbers (the tests have a pretend one). */
    internal interface Effects { fun level(band: Int, level: Int); fun balance(value: Int); fun fade(value: Int); val takes: SoundRules.Takes get() = SoundRules.Takes() }
    @Volatile internal var make: () -> Effects = { Library() }
    @Volatile internal var launcher: (Context) -> FiskerLauncher.State? = { FiskerLauncher.state(it) }
    @Volatile private var effects: Effects? = null
    /** What went to the library last in this run of Driftwood, and what to the outer tones: one that isn't there isn't known. */
    @Volatile private var sent: SoundRules.Settings? = null
    private val outer: MutableMap<SoundRules.Tone, Int> = java.util.concurrent.ConcurrentHashMap()
    @Volatile private var loaded = false
    /** Counts the changes: of a few quick taps only the last one is sent and read back. */
    private val token = AtomicInteger()
    /** Counts what begins or ends hearing it flat, on its own: holding the key takes nothing away from a change that still waits. */
    private val held = AtomicInteger()
    /** Counts the drivers. Under [keeping] with what is kept: a change of the driver before never lands in the next one's sound. */
    private var drivers = 0
    private val keeping = Any()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /**
     * What is kept; null: nobody ever chose anything. An outer tone that isn't set in it is 0 once Driftwood changed that one in this
     * car, for another driver or in a change that failed: what the car had there before is gone.
     */
    private fun saved(c: Context): SoundRules.Settings? = SoundRules.decode(runCatching { prefs(c).getString(KEY, null) }.getOrNull())?.let { it.copy(tones = it.tones.filled(touched(c))) }
    private fun touched(c: Context): List<SoundRules.Tone> = runCatching { prefs(c).getStringSet(KEY_TOUCHED, null) }.getOrNull().orEmpty().let { names -> SoundRules.OUTER.filter { it.name in names } }
    private fun note(m: String) { runCatching { Log.i(TAG, m) }; runCatching { DriveLog.add("Sound: $m") } }

    /** Whether the page is offered: a car whose Android has the library. Looked up once, off the main thread. */
    fun look(c: Context) {
        if (loaded) return
        loaded = true
        val run = runs.get()
        worker.execute {
            val here = runCatching { there() }.getOrDefault(false)
            val said = runCatching { prefs(c).getString(KEY_SIZE, null) }.getOrNull()
            size = SoundRules.biggest(said)
            state.update { it.copy(here = here, five = runCatching { prefs(c).getBoolean(KEY_OUTER, false) }.getOrDefault(false), settings = saved(c) ?: it.settings, els = size == true) }
            if (!here) return@execute
            outerSeen(c.applicationContext, null, null)                 // the size alone says it
            if (size != null) note("sound system $said") else Thread({ askSize(c.applicationContext, run) }, "car-sound-size").apply { isDaemon = true }.start()
            says(c.applicationContext, START_LOOKS, run)
        }
    }
    /** Whether this car has the sound library and an equalizer (tests answer themselves). */
    @Volatile internal var there: () -> Boolean = {
        Class.forName("$LIBRARY.Balance"); Class.forName("$LIBRARY.Fade")
        AudioEffect.queryEffects().orEmpty().any { it.type == AudioEffect.EFFECT_TYPE_EQUALIZER }
    }

    /** What the car said about the size of its sound system ([SoundRules.biggest]). */
    @Volatile private var size: Boolean? = null
    /** Asks the car how big its sound system is (tests answer themselves). */
    @Volatile internal var sizeOf: () -> String = { LocalAdb.exec("getprop ro.vehicle.config.Audio_System", 3_000, waitMs = 1_500, retry = false) }

    private const val SIZE_ASKS = 20
    @Volatile internal var sizeAgainMs = 15_000L

    /**
     * Asks the car through its ADB how big its sound system is, and keeps a clear answer: an app may not read it itself. No answer,
     * or another one: it asks again for a while, as the car's ADB is often not there yet when the screen starts. Not on [worker].
     */
    private fun askSize(c: Context, run: Int) {
        var said: String? = null; var big: Boolean? = null
        for (i in 0 until SIZE_ASKS) {
            if (i > 0) try { Thread.sleep(sizeAgainMs) } catch (_: InterruptedException) { return }
            if (run != runs.get()) return
            said = runCatching { sizeOf() }.getOrNull()?.trim()?.take(20)
            big = SoundRules.biggest(said)
            if (run != runs.get()) return
            if (i == 0 || big != null) note("sound system ${said?.ifEmpty { null } ?: "not known"}")
            if (big != null) break
        }
        if (big == null) return
        runCatching { prefs(c).edit().putString(KEY_SIZE, said).apply() }
        worker.execute { size = big; state.update { it.copy(els = big) }; outerSeen(c, null, null); if (!VhalBridge.demo() && VhalBridge.available()) read(c) }
    }

    /**
     * What the amplifier reads after a start, once in the Drive log: with the size above it tells which cars have the outer tones.
     * The bridge comes up later than Driftwood, and the amplifier may take a moment longer to say anything.
     */
    private fun says(c: Context, looks: Int, run: Int) {
        if (run != runs.get()) return
        val raw = if (!VhalBridge.demo() && VhalBridge.available()) read(c) else null
        val all = raw != null && raw.size == STATUS.size && raw.takeLast(2).none { it == null }
        if (all || looks <= 0) { note(if (raw == null) "the amplifier wasn't read: no vehicle-data bridge" else "the amplifier reads ${words(raw)}"); return }
        worker.schedule({ says(c, if (raw == null) looks - 1 else minOf(looks, AMPLIFIER_LOOKS) - 1, run) }, startLookMs, TimeUnit.MILLISECONDS)
    }
    private const val AMPLIFIER_LOOKS = 10                                  // half a minute
    /** Which run of Driftwood this is (the tests start it again and again). */
    private val runs = AtomicInteger()
    private fun words(raw: List<Int?>) = raw.joinToString(" ") { it?.toString() ?: "-" }

    /**
     * The amplifier reads [low] and [high] for the outer tones: once both are there the page has them, and what the driver set
     * for them goes out. Kept: a car doesn't lose its amplifier, and right after a start it may not have said anything yet.
     */
    private fun outerSeen(c: Context, low: Int?, high: Int?) {
        if (state.value.five || !SoundRules.five(low, high, size)) return
        note("deep bass and high treble are there: the amplifier reads $low and $high" + if (size == true) ", and the car has the biggest sound system" else "")
        runCatching { prefs(c).edit().putBoolean(KEY_OUTER, true).apply() }
        state.update { it.copy(five = true) }
        outerLater(c, START_LOOKS)
    }

    private fun why(launcher: FiskerLauncher.State?): String? = SoundRules.why(launcher, VhalBridge.demo())
    private fun whyNot(c: Context): String? = why(runCatching { launcher(c) }.getOrNull())

    // ---- while a finger drags ----

    /** The latest place of the finger that didn't go out yet. */
    private val waiting = AtomicReference<SoundRules.Settings?>()
    /** When the last one went out ([clock]). */
    @Volatile private var movedAt: Long? = null
    /** Whether it may go out, asked once for each finger. No, or it wasn't taken: no more tries, [set] says why at its end. */
    @Volatile private var goes: Boolean? = null
    @Volatile internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    /**
     * The driver's finger makes [change] of what is there now (two fingers move two sliders): on the page at once, and to the car at
     * most once in [SoundRules.EVERY_MS], always the latest. Nothing is kept: [set] follows when the finger lifts.
     */
    fun move(context: Context, change: (SoundRules.Settings) -> SoundRules.Settings) {
        val c = context.applicationContext
        token.incrementAndGet(); held.incrementAndGet()
        val now = state.updateAndGet { it.copy(settings = change(it.settings), flat = false, kept = null) }.settings
        if (waiting.getAndSet(now) != null) return
        worker.schedule({
            val s = waiting.getAndSet(null)
            if (s != null && (goes ?: (whyNot(c) == null))) { movedAt = clock(); outer(c, s.tones, s.tones); goes = library(s) } else if (s != null) goes = false
        }, SoundRules.wait(movedAt, clock()), TimeUnit.MILLISECONDS)
    }

    // ---- a change ----

    /**
     * The driver set something: [change] makes it of what is there now. [done]: null, or why it isn't so (its own thread). Tones and
     * place in any gear, surround in Park only.
     */
    fun set(context: Context, change: (SoundRules.Settings) -> SoundRules.Settings, done: (String?) -> Unit = {}) {
        val c = context.applicationContext
        val mine = token.incrementAndGet()
        held.incrementAndGet()
        waiting.set(null)
        val (who, now) = synchronized(keeping) {
            drivers to state.updateAndGet { s -> change(s.settings).let { n -> s.copy(settings = n, flat = false, kept = null, surround = if (n.surround != s.settings.surround) n.surround else s.surround) } }.settings
        }
        worker.execute {
            goes = null
            if (mine != token.get()) return@execute
            val before = saved(c) ?: SoundRules.Settings()
            val next = SoundRules.keep(before, now.copy(tones = now.tones.filled(touched(c))), state.value.five)
            // what is kept is read anew: an outer tone that wasn't set may just have gone out
            fun kept() = saved(c) ?: SoundRules.Settings(before.tones.filled(touched(c)))
            fun no(why: String, failed: Boolean = false) { kept().let { b -> state.update { it.copy(settings = if (mine == token.get()) b else it.settings, surround = null, failed = failed) } }; refresh(c); done(why) }
            whyNot(c)?.let { no(it); return@execute }
            val around = now.surround.takeIf { it != before.surround }
            around?.let { on ->
                val r = VhalBridge.writeSurround(on)
                note("surround ${if (on) "on" else "off"} -> ${r.text()}")
                if (r is VhalBridge.Result.Err) { no(if ("Park" in r.message) "Surround changes in Park only" else NOT_TAKEN); return@execute }
            }
            // the outer tones first: when they stop it, the library was never asked
            val why = outer(c, next.tones, before.tones) ?: if (library(next)) null else FAILED
            if (why != null) {
                // what did go out goes back as it was, so that the page is right
                kept().let { outer(c, it.tones, it.tones); library(it) }
                readBack(c, mine, "not taken"); no(why, failed = why == FAILED); return@execute
            }
            // another driver sits there by now, whose sound is kept already and goes out next: this one was the last one's
            if (!synchronized(keeping) { (who == drivers).also { if (it) runCatching { prefs(c).edit().putString(KEY, SoundRules.encode(next)).remove(KEY_BEFORE).apply() } } }) { done(null); return@execute }
            state.update { it.copy(failed = false, settings = if (mine == token.get()) next else it.settings) }
            readBack(c, mine, "sent ${SoundRules.encode(next)}", next, around)
            if (SoundRules.outer(outer, next.tones).isNotEmpty()) outerLater(c, START_LOOKS)
            done(null)
        }
    }
    const val FAILED = "The car's sound didn't answer"
    const val NOT_TAKEN = "The car didn't take it"
    const val NEEDS_BRIDGE = "Deep bass and high treble need the vehicle-data bridge"

    /** The side the wheel was on when [sent] went out: turned round, all of it goes out anew. */
    @Volatile private var side = false
    /** What differs from what went to the library last; false: it refused. */
    private fun library(now: SoundRules.Settings): Boolean = runCatching {
        val e = effects ?: make().also { effects = it }
        if (side != DriveSide.rhd) { side = DriveSide.rhd; sent = null }
        for (s in SoundRules.plan(sent, now, DriveSide.rhd, e.takes)) when (s) {
            is SoundRules.Level -> e.level(s.band, s.level)
            is SoundRules.Balance -> e.balance(s.value)
            is SoundRules.Fade -> e.fade(s.value)
        }
        sent = now
    }.onFailure { note("failed: ${it.javaClass.simpleName}"); effects = null; sent = null }.isSuccess

    /**
     * The outer tones that are set and aren't as in [now] yet, where the car has them. Null, or why one the driver changed since
     * [before] isn't so; one that didn't change goes out again later ([outerLater]): the middle three work without the vehicle-data
     * bridge too.
     */
    private fun outer(c: Context, now: SoundRules.Tones, before: SoundRules.Tones): String? {
        if (!state.value.five) return null
        for (t in SoundRules.outer(outer, now)) {
            val r = tone(c, t, now.level(t) ?: continue)
            if (r is VhalBridge.Result.Ok) continue
            outer.remove(t)
            if (now.level(t) != before.level(t)) return if ((r as VhalBridge.Result.Err).message == VhalBridge.NOT_AVAILABLE) NEEDS_BRIDGE else NOT_TAKEN
        }
        return null
    }

    /** Sends the outer tone [t], and remembers it, and that this one was ever changed here. */
    private fun tone(c: Context, t: SoundRules.Tone, level: Int): VhalBridge.Result = VhalBridge.writeTone(t.signal!!, level).also { r ->
        if (!r.isOk) return@also
        outer[t] = level
        touched(c).let { if (t !in it) runCatching { prefs(c).edit().putStringSet(KEY_TOUCHED, (it + t).map { x -> x.name }.toMutableSet()).apply() } }
    }

    @Volatile private var looksLater = false
    /** The outer tones that are set and nothing is known of yet, once the bridge answers: it only comes up after the first frame. On [worker]. */
    private fun outerLater(c: Context, looks: Int, again: Boolean = false) {
        if (looksLater && !again) return
        val s = saved(c)
        looksLater = false
        if (looks <= 0 || s == null || !state.value.five || whyNot(c) != null) return
        if (!state.value.flat && VhalBridge.available()) for (t in SoundRules.outer(outer, s.tones)) if (t !in outer) tone(c, t, s.tones.level(t) ?: continue)
        if (SoundRules.outer(outer, s.tones).all { it in outer }) return
        looksLater = true
        worker.schedule({ outerLater(c, looks - 1, again = true) }, startLookMs, TimeUnit.MILLISECONDS)
    }

    // ---- heard flat, to compare ----

    /** The longest it stays flat, whatever becomes of the finger. */
    const val FLAT_MS = 20_000L
    @Volatile internal var flatMs = FLAT_MS

    /**
     * "Hold to hear it flat": the tones at 0 while [on], where it plays stays, and so does an outer tone nobody set yet. Nothing is
     * kept, so whatever happens the driver's own comes back: as the finger lifts, by itself after [FLAT_MS], with the next change,
     * and at Driftwood's next start. A change that still waits goes out and is kept first.
     */
    fun flat(context: Context, on: Boolean, done: (String?) -> Unit = {}) {
        val c = context.applicationContext
        if (state.value.flat == on) return
        val mine = held.incrementAndGet()
        state.update { it.copy(flat = on) }
        worker.execute {
            if (mine != held.get()) return@execute
            if (!on) { back(c, mine, BACK_TRIES); return@execute }
            val s = saved(c)
            val why = if (s == null) null else whyNot(c) ?: s.copy(tones = s.tones.flat()).let { f -> outer(c, f.tones, s.tones) ?: if (library(f)) null else FAILED }
            if (s == null || why != null) { state.update { it.copy(flat = false) }; back(c, mine, BACK_TRIES); done(why); return@execute }
            worker.schedule({ if (mine == held.get()) flat(c, false) }, flatMs, TimeUnit.MILLISECONDS)
        }
    }
    private const val BACK_TRIES = 5

    /** The driver's own sound again; tried a few times, unless something newer came. On [worker]. */
    private fun back(c: Context, mine: Int, tries: Int) {
        val s = saved(c) ?: return
        if (mine != held.get() || whyNot(c) != null) return
        if (tries <= 0) { outerLater(c, START_LOOKS); return }
        val stopped = outer(c, s.tones, s.tones.flat())
        val ok = library(s)
        state.update { it.copy(failed = !ok) }
        if (stopped != null || !ok) worker.schedule({ back(c, mine, tries - 1) }, startLookMs, TimeUnit.MILLISECONDS)
    }

    // ---- what the amplifier says ----

    /** What was kept when the amplifier was last looked at with nothing on its way, and what it read then. */
    @Volatile private var stood: Pair<SoundRules.Settings, SoundRules.Heard>? = null
    @Volatile internal var lookBackMs = 1_000L
    /** Surround and the outer tones may take a moment longer: so many looks before the page says that nothing changed. */
    private const val BACK_LOOKS = 3

    /**
     * The amplifier's own words a moment later, for the Drive log, and surround for the page. [now]: the change that went out, and
     * [around]: surround, if that was set; when the amplifier shows nothing of it, the page says so ([State.kept]).
     */
    private fun readBack(c: Context, mine: Int, what: String, now: SoundRules.Settings? = null, around: Boolean? = null, looks: Int = BACK_LOOKS) {
        val own = held.get()
        worker.schedule({
            if (mine != token.get() || own != held.get()) return@schedule
            val raw = read(c); val reads = heard(raw)
            if (looks == BACK_LOOKS) note("$what; the amplifier reads ${words(raw)}")
            if (now == null || !VhalBridge.available()) return@schedule
            val kept = around?.let { SoundRules.surroundKept(it, state.value.surround) } ?: SoundRules.UNMOVED.takeIf { stood.let { s -> s != null && SoundRules.unmoved(s.first, now, s.second, reads) } }
            if (kept != null && looks > 1) { readBack(c, mine, what, now, around, looks - 1); return@schedule }
            if (kept != null) note("$kept; the amplifier reads ${words(raw)}")
            state.update { it.copy(kept = kept) }
            stood = now to reads
        }, lookBackMs, TimeUnit.MILLISECONDS)
    }
    /** [STATUS] by what each of them is. */
    private fun heard(raw: List<Int?>): SoundRules.Heard {
        fun at(i: Int) = raw.getOrNull(i)
        return SoundRules.Heard(listOf(SoundRules.Tone.BASS to at(0), SoundRules.Tone.MID to at(1), SoundRules.Tone.TREBLE to at(2), SoundRules.Tone.SUB to at(6), SoundRules.Tone.HIGH to at(7))
            .mapNotNull { (t, v) -> v?.let { t to it } }.toMap(), at(3), at(4))
    }

    private fun read(c: Context): List<Int?> {
        val raw = runCatching { VhalBridge.readBatch(STATUS.map { VhalProps.byName.getValue(it) }) }.getOrDefault(emptyList()).map { (it as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.toInt() }
        val around = raw.getOrNull(STATUS.indexOf(SURROUND_STATUS))?.takeIf { on -> raw.size == STATUS.size && on in 0..1 }?.let { on -> on == 1 }
        // a car that said it once has it, also when one look misses it
        val had = runCatching { prefs(c).getBoolean(KEY_SURROUND, false) }.getOrDefault(false)
        if (around != null && !had) runCatching { prefs(c).edit().putBoolean(KEY_SURROUND, true).apply() }
        state.update { it.copy(surround = around, around = around != null || had || (it.around && raw.all { v -> v == null })) }
        if (raw.size == STATUS.size) outerSeen(c, raw[STATUS.size - 2], raw[STATUS.size - 1])
        return raw
    }

    /** The page is open: what the amplifier reads now. */
    fun refresh(context: Context) {
        val c = context.applicationContext; val mine = token.get()
        worker.execute { runCatching {
            if (VhalBridge.demo() || !VhalBridge.available()) return@runCatching
            val reads = heard(read(c))
            if (mine == token.get() && !state.value.flat) stood = (saved(c) ?: SoundRules.Settings()) to reads
        } }
    }

    // ---- the start, and another driver ----

    /** Whether the car started, and not only Driftwood (an update, a crash). */
    @Volatile internal var carStarted: (Context) -> Boolean = { org.oceanlive.nova.icc.CarStart.isStart(it) }

    /** Whether the car is known to drive. */
    @Volatile internal var drives: () -> Boolean = { org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.value.vehicle) }
    @Volatile internal var startLookMs = 3_000L
    private const val START_LOOKS = 100                                     // five minutes

    /**
     * Driftwood started: tones and place go out once, as they end with the Driftwood that set them. Surround is the car's own
     * setting: only at a car start (icc/CarStart.kt), and only when the amplifier reads something else ([surroundLater]).
     */
    fun atServiceStart(context: Context) {
        val c = context.applicationContext
        look(c)
        worker.execute { saved(c)?.let { again(c, it, token.get(), "at the start", surround = carStarted(c)) } }
    }

    /**
     * Another driver sits there: [put] puts in place what they keep (profile/Profiles.kt), and then their sound goes out, once.
     * Surround as after a car start: in Park, and only when the amplifier reads something else. One who has no sound of their own yet
     * goes on hearing what plays there. Any thread; [put] runs in it, before this returns.
     */
    fun driver(context: Context, put: () -> Unit) {
        val c = context.applicationContext
        val mine = token.incrementAndGet()
        held.incrementAndGet()
        waiting.set(null)
        synchronized(keeping) { drivers++; put(); state.update { it.copy(settings = saved(c) ?: it.settings, flat = false, kept = null) } }
        worker.execute {
            val s = saved(c) ?: return@execute
            again(c, s, mine, "for this driver", surround = !runCatching { prefs(c).getBoolean(KEY_BEFORE, false) }.getOrDefault(false))
        }
    }

    /** What is kept, without a tap. On [worker]. */
    private fun again(c: Context, s: SoundRules.Settings, mine: Int, said: String, surround: Boolean) {
        if (whyNot(c) != null || state.value.here != true) return
        val ok = library(s)
        state.update { it.copy(failed = !ok) }
        // one that is known and differs now, another driver's; the others as soon as the bridge answers
        if (outer.isNotEmpty()) outer(c, s.tones, s.tones)
        outerLater(c, START_LOOKS)
        readBack(c, mine, if (ok) "sent $said: ${SoundRules.encode(s)}" else "not taken $said")
        s.surround?.takeIf { surround }?.let { surroundLater(c, it, mine, START_LOOKS) }
    }

    /**
     * Surround after a car start or for another driver, once. The bridge only comes up after the first frame, and the gear is read a
     * little later, so this looks every few seconds until both are there. Over when the sound was changed ([mine]), when the car
     * drives, or after [looks] looks.
     */
    private fun surroundLater(c: Context, on: Boolean, mine: Int, looks: Int) {
        if (looks <= 0 || mine != token.get() || drives() || whyNot(c) != null) return
        if (VhalBridge.available() && VhalBridge.gear() == org.oceanlive.nova.link.Gear.P) {
            read(c)
            val now = state.value.surround
            if (now == on) return
            if (now != null) {
                val r = VhalBridge.writeSurround(on)
                // the gear changed or its reading went just now: nothing went out
                if (r is VhalBridge.Result.Ok || "Park" !in r.text()) { note("surround ${if (on) "on" else "off"} by itself -> ${r.text()}"); refresh(c); return }
            }
        }
        worker.schedule({ surroundLater(c, on, mine, looks - 1) }, startLookMs, TimeUnit.MILLISECONDS)
    }

    /** The car's library, by name: Driftwood has nothing of it, and other screens don't have it at all. */
    private class Library : Effects {
        private val equalizer = Equalizer(0, SESSION)
        private val balance = make("Balance")
        private val fade = make("Fade")
        /** Its own word on what it takes, asked once; it only ever makes the range smaller. */
        override val takes = SoundRules.Takes(range { equalizer.bandLevelRange.map { it.toInt() } }, range { ends(balance) }, range { ends(fade) })
        init { note("equalizer of ${runCatching { equalizer.numberOfBands.toInt() }.getOrNull() ?: "?"} bands, takes ${takes.tones}, sides ${takes.sides}, front and back ${takes.ends}") }
        private fun range(ask: () -> List<Int>): IntRange? = runCatching { ask().let { it[0]..it[1] } }.getOrNull()
        private fun ends(of: Any): List<Int> = (of.javaClass.getMethod("getTargetLevelRange").invoke(of) as IntArray).toList()
        private fun make(name: String): Any = Class.forName("$LIBRARY.$name").getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).newInstance(1, SESSION)
        private fun set(on: Any, value: Int) {
            val m = on.javaClass.methods.first { it.name == "setTargetValue" && it.parameterTypes.size == 1 }
            if (m.parameterTypes[0] == Short::class.javaPrimitiveType) m.invoke(on, value.toShort()) else m.invoke(on, value)
        }
        override fun level(band: Int, level: Int) = equalizer.setBandLevel(band.toShort(), level.toShort())
        override fun balance(value: Int) = set(balance, value)
        override fun fade(value: Int) = set(fade, value)
    }

    /** Pictures and tests. */
    internal fun setForPreview(s: State) { state.value = s; loaded = s.here != null }
    internal fun forgetForTest() { runs.incrementAndGet(); token.incrementAndGet(); held.incrementAndGet(); waiting.set(null); goes = null; size = null; movedAt = null; effects = null; sent = null; outer.clear(); looksLater = false; loaded = false; stood = null; lookBackMs = 1_000L; state.value = State()
        make = { Library() }; launcher = { FiskerLauncher.state(it) }; carStarted = { org.oceanlive.nova.icc.CarStart.isStart(it) }; drives = { false }; startLookMs = 3_000L; flatMs = FLAT_MS
        there = { false }; sizeOf = { "" }; clock = { System.nanoTime() / 1_000_000 } }
    /** Waits until what was asked for so far has been done. */
    internal fun settleForTest() { worker.submit { }.get(5, TimeUnit.SECONDS) }
}
