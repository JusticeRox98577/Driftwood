package org.oceanlive.nova.car

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.Hub
import org.oceanlive.nova.icc.BackgroundCar
import org.oceanlive.nova.icc.BackgroundCar.Doing

/**
 * Reads the car's health (car/CarHealth.kt) along with the one reader in the background: one round a little after each start,
 * and one when its page opens or asks again. Twenty readings, so two requests, and nothing in between. What a start's round
 * found stands on Home as one quiet line at the next stop in Park that day, once a week at most; so does a service job that is
 * due, which needs no round ([Told]).
 */
object HealthWatch {
    /** After a start the car's parts need a moment before what they say counts. */
    const val SETTLE_MS = 20_000L
    /** Nobody asked for this long: the car slept, so the next question is a start. */
    const val SLEPT_MS = 10 * 60_000L
    const val AGAIN_MS = 10_000L
    const val TRIES = 3
    /** What a round found is told on the same day only: the next start has its own. */
    const val SAME_DAY_MS = 12 * 3_600_000L

    /** What a round found, and when (the clock on the wall). */
    data class Round(val result: CarHealth.Result, val at: Long)

    /** What became of the page's question: asked for now, or the car didn't answer; null: neither. */
    enum class Asked { LOOKING, NO_ANSWER }

    /**
     * One thing Home tells in Park, once a week at most: it stands until the car is driven or there is nothing to say any more.
     * [keep] gets the time it was shown.
     */
    internal class Told(private val wall: () -> Long, private val keep: (Long) -> Unit) {
        private var last: Long? = null
        private var stands = false
        @Synchronized fun recall(at: Long?) { last = at }

        /** [words] while they may be told; null: nothing to tell now. */
        @Synchronized fun of(words: String?, parked: Boolean): String? {
            stands = parked && words != null && (stands || CarHealth.mayTell(last, wall()))
            return words.takeIf { stands }
        }

        /** Home shows it now, or it was seen on the page: the next time in a week at the earliest. */
        @Synchronized fun shown() { if (CarHealth.mayTell(last, wall())) { last = wall(); keep(wall()) } }
    }

    /** The rounds, with the clock and the car behind plain functions (HealthWatchTest). */
    internal class Engine(
        private val now: () -> Long,
        private val wall: () -> Long,
        private val keep: (CarHealth.Seen) -> Unit,
        told: (Long) -> Unit,
    ) {
        private var seen = CarHealth.Seen()
        private val tells = Told(wall, told)
        /** What the round at this start found, until it was told or a day is over. */
        private var found: Round? = null
        private var calledAt: Long? = null
        private var startedAt = 0L
        private var round = false
        private var asked = false
        private var tries = 0
        private var notBefore = 0L
        private var doing = Doing.PARKED

        private val _last = MutableStateFlow<Round?>(null)
        /** The last round; null: none yet, or nothing answered. */
        val last: StateFlow<Round?> = _last.asStateFlow()
        private val _note = MutableStateFlow<String?>(null)
        /** Home's quiet line for this start. */
        val note: StateFlow<String?> = _note.asStateFlow()
        private val _question = MutableStateFlow<Asked?>(null)
        /** What became of the page's last question. */
        val question: StateFlow<Asked?> = _question.asStateFlow()

        @Synchronized fun recall(s: CarHealth.Seen, last: Long?) { seen = CarHealth.Seen(seen.quiet + s.quiet); tells.recall(last) }

        /** 0: read now, null: nothing to read (BackgroundCar.also). */
        @Synchronized fun every(d: Doing): Long? {
            val t = now()
            doing = d
            val last = calledAt
            if (last == null || t - last > SLEPT_MS) {
                startedAt = t; round = true; tries = 0; notBefore = 0L
                if (last != null) asked = false              // whoever asked did so before the car slept
            }
            calledAt = t
            tell()
            return if (t >= notBefore && (asked || round && t - startedAt >= SETTLE_MS)) 0L else null
        }

        @Synchronized fun got(answers: Map<String, String>) {
            if (answers.isEmpty()) {
                notBefore = now() + AGAIN_MS
                if (++tries < TRIES) return
            } else {
                val raw = { c: CarHealth.Check -> answers[c.prop] }
                seen.with(raw).let { if (it !== seen) { seen = it; keep(it) } }
                val r = Round(CarHealth.result(seen, raw), wall())
                _last.value = r
                // the page's own round says it there
                if (!asked) found = r else { found = null; if (CarHealth.note(r.result) != null) tells.shown() }
            }
            if (asked) _question.value = if (answers.isEmpty()) Asked.NO_ANSWER else null
            round = false; asked = false; tries = 0
            tell()
        }

        /** What the start's round found, in Park, also when the driver had left before it was through. */
        private fun tell() { _note.value = tells.of(found?.takeIf { wall() - it.at in 0..SAME_DAY_MS }?.let { CarHealth.note(it.result) }, parked = doing != Doing.DRIVING) }

        /** The page is open, or asks again: a round now. */
        @Synchronized fun ask() { asked = true; tries = 0; notBefore = 0L; found = null; _note.value = null; _question.value = Asked.LOOKING }

        /** Nobody came to answer for so long that nobody will: the bridge is gone. */
        @Synchronized fun giveUp() { if (asked) { asked = false; tries = 0; _question.value = Asked.NO_ANSWER } }

        /** Home shows the line now: the next one in a week at the earliest. */
        @Synchronized fun shown() { if (_note.value != null) tells.shown() }
    }

    private const val PREFS = "car_health"
    private const val K_SEEN = "quiet"
    private const val K_TOLD = "told"
    private const val K_JOB = "toldJob"
    @Volatile private var app: Context? = null
    private var handle: AutoCloseable? = null
    private fun prefs() = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The odometer as the car itself gives it; null: not read. */
    fun odometerKm(): Double? = Hub.signals.value[CarKeys.ODOMETER_KM]?.takeIf { it > 0 }

    internal val engine = Engine({ android.os.SystemClock.elapsedRealtime() }, System::currentTimeMillis,
        keep = { s -> prefs()?.edit()?.putString(K_SEEN, s.text())?.apply() }, told = { t -> prefs()?.edit()?.putLong(K_TOLD, t)?.apply() })

    /** A service job that is due: it needs the date or the odometer alone, so it is told without the bridge too. */
    private val jobs = Told(System::currentTimeMillis) { t -> prefs()?.edit()?.putLong(K_JOB, t)?.apply() }

    /** Home's line for it, "Rotate the tires: due now"; null: nothing due, not in Park, or told this week. */
    fun job(plans: Map<ServiceBook.Job, ServiceBook.Plan>, km: Double?, parked: Boolean): String? =
        if (app == null) null else jobs.of(ServiceBook.due(plans, km, System.currentTimeMillis())?.let(CarHealth::note), parked)
    fun jobShown() = jobs.shown()

    /** With the service, in the builds that have it. */
    @Synchronized fun start(context: Context) {
        if (handle != null) return
        val c = context.applicationContext
        app = c
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        engine.recall(CarHealth.Seen.of(p.getString(K_SEEN, null)), p.getLong(K_TOLD, -1L).takeIf { it >= 0 })
        jobs.recall(p.getLong(K_JOB, -1L).takeIf { it >= 0 })
        Thread({ ServiceBook.load(c.filesDir) }, "service-book-load").apply { isDaemon = true }.start()
        handle = BackgroundCar.also(CarHealth.NAMES, { d, _ -> if (d == Doing.DRIVING) jobs.of(null, parked = false); engine.every(d) }) { engine.got(it) }
    }
}
