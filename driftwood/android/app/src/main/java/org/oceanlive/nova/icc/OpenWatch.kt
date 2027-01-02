package org.oceanlive.nova.icc

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.icc.BackgroundCar.Doing
import org.oceanlive.nova.icc.OpenParts.Part
import org.oceanlive.nova.link.Gear

/**
 * Reads what is open (icc/OpenParts.kt) along with the one reader in the background (BackgroundCar.also), and says once per
 * stop what was left open as the driver gets out (icc/OpenCard.kt). Read only.
 *
 * Read are the thirteen parts and the doggy windows' two statuses, in one request: every 2 s for the first minute of a stop, then every 5 s for ten minutes or
 * until the driver's door was opened and closed again; every 2 s while the Car page is in front. Else not at all: the other
 * pages have the slower readings of LiveCarData. Without the bridge, in Demo and asleep the reader itself is quiet.
 */
object OpenWatch {
    const val SOON_MS = 2_000L
    const val LATER_MS = 5_000L
    const val FIRST_MS = 60_000L
    const val UNTIL_MS = 10 * 60_000L
    /** A reading older than this isn't "now" any more. */
    const val FRESH_MS = 15_000L

    /**
     * When the card comes and goes: once per stop, with the driver's door opening while something is left open; away once all
     * of it is closed, a little after the door is closed again, or after a while. Pure but for its own memory (OpenWatchTest).
     */
    internal class Rules {
        private var told = false
        private var open: Boolean? = null
        private var opened = false
        private var closedAt: Long? = null
        private var since: Long? = null
        val showing: Boolean get() = since != null
        /** The driver's door was opened and closed again, and no card stands: nothing more to wait for at this stop. */
        val over: Boolean get() = opened && open == false && !showing

        /** What the card names now; empty: no card. [door]: the driver's (null: not read). [may]: not while windows are open on purpose. */
        fun step(t: Long, door: Boolean?, left: List<Part>, may: Boolean): List<Part> {
            if (door == true) {
                if (open != true && !told && may && left.isNotEmpty()) { told = true; since = t }
                opened = true; closedAt = null
            } else if (door == false && opened && closedAt == null) closedAt = t
            if (door != null) open = door
            val s = since ?: return emptyList()
            if (!may || left.isEmpty() || t - s >= SHOWN_MS || closedAt?.let { t - it >= AFTER_MS } == true) { since = null; return emptyList() }
            return left
        }

        fun dismiss() { since = null }
        /** The card couldn't stand on the screen: nobody has read it, so it comes with one of the next readings. */
        fun notSeen() { if (showing) { since = null; told = false; open = null } }

        companion object {
            const val SHOWN_MS = 60_000L
            const val AFTER_MS = 8_000L
        }
    }

    /** The reading and the stops, with the clock and the car behind plain functions (OpenWatchTest). */
    internal class Engine(
        seen: OpenParts.Seen,
        private val now: () -> Long,
        private val parked: () -> Boolean,
        /** The switch "Tell me what's open". */
        private val tells: () -> Boolean,
        /** Windows stand open on purpose: camping or dog mode runs. */
        private val meant: () -> Boolean,
        private val keep: (OpenParts.Seen) -> Unit,
        private val card: (List<Part>) -> Unit,
    ) {
        private val lock = Any()
        private val reads = HashMap<Part, BackgroundCar.Read>()
        private val _raws = MutableStateFlow<Map<Part, String>>(emptyMap())
        /** What was read just now, as the car says it. */
        val raws: StateFlow<Map<Part, String>> = _raws.asStateFlow()
        private val _seen = MutableStateFlow(seen)
        val seen: StateFlow<OpenParts.Seen> = _seen.asStateFlow()
        @Volatile var pages = 0
        /** When the driver's door was last read open, where its reading counts already. */
        @Volatile private var doorAt: Long? = null
        /** Whether somebody got in or out since [t], as far as it was read. */
        fun doorSince(t: Long): Boolean = doorAt?.let { it >= t } == true

        private var drove = false
        private var stopAt: Long? = null
        private var rules = Rules()
        private var shown: List<Part> = emptyList()

        /** How often to read now (BackgroundCar.also); null: not. A stop begins when the car is in Park after it was driven. */
        fun every(doing: Doing): Long? = synchronized(lock) {
            trim()
            if (doing == Doing.DRIVING) { drove = true; stopAt = null; show(emptyList()) }
            else if (stopAt == null && drove && parked()) { stopAt = now(); rules = Rules() }
            val page = if (pages > 0) (if (doing == Doing.DRIVING) LATER_MS else SOON_MS) else null
            val age = stopAt?.takeIf { tells() && !rules.over }?.let { now() - it }
            val stop = when { age == null -> null; rules.showing || age < FIRST_MS -> SOON_MS; age < UNTIL_MS -> LATER_MS; else -> null }
            listOfNotNull(page, stop).minOrNull()
        }

        fun got(answers: Map<String, String>) {
            if (answers.isEmpty()) return            // nothing was answered: that says nothing about any part
            synchronized(lock) {
                val t = now()
                val said = { p: Part -> OpenParts.raw(p) { answers[it] } }
                for (p in Part.entries) said(p)?.let { reads[p] = BackgroundCar.Read(it, t) }
                trim()
                learn(said)
                if (Part.DRIVER_DOOR in OpenParts.now(_seen.value, said).open) doorAt = t
                if (stopAt != null && tells()) {
                    val left = OpenParts.left(OpenParts.now(_seen.value, said))
                    show(rules.step(t, OpenParts.isOpen(Part.DRIVER_DOOR, answers[Part.DRIVER_DOOR.prop]), left, may = !meant()))
                }
            }
        }

        /** Keeps in mind which parts were seen closed and open. */
        fun learn(raw: (Part) -> String?) = synchronized(lock) {
            val was = _seen.value
            val next = was.with(raw)
            if (next !== was) { _seen.value = next; keep(next) }
        }

        /** What earlier runs have seen ([keep]). */
        fun recall(s: OpenParts.Seen) = synchronized(lock) { _seen.value = _seen.value.let { OpenParts.Seen(it.closed + s.closed, it.open + s.open, s.scales + it.scales) } }

        /** Drops what is too old; also called by the pages, for the reader may have stopped. */
        fun trim() = synchronized(lock) {
            val t = now()
            reads.entries.removeAll { t - it.value.at !in 0..FRESH_MS }
            _raws.value = reads.mapValues { it.value.raw }
        }

        /** The driver tapped OK, or switched the card off. */
        fun dismiss() = synchronized(lock) { rules.dismiss(); show(emptyList()) }

        /** The card couldn't be shown ([Rules.notSeen]). */
        fun notSeen() = synchronized(lock) { rules.notSeen(); show(emptyList()) }

        private fun show(parts: List<Part>) { if (parts != shown) { shown = parts; card(parts) } }
    }

    private const val PREFS = "open_parts"
    private const val K_SEEN = "seen"
    private const val K_TELL = "tell"
    @Volatile private var app: Context? = null
    private var handle: AutoCloseable? = null
    private fun prefs() = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _tell = MutableStateFlow(true)
    /** "Tell me what's open" (Settings): on until the driver switches it off. */
    val tell: StateFlow<Boolean> = _tell.asStateFlow()

    internal val engine = Engine(OpenParts.Seen(), { android.os.SystemClock.elapsedRealtime() },
        parked = { org.oceanlive.nova.CarFeed.lastHeadUnitVehicle().first?.gear == Gear.P },
        tells = { _tell.value }, meant = { CampingMode.active || DogMode.busy },
        keep = { s -> prefs()?.edit()?.putString(K_SEEN, s.text())?.apply() },
        card = { parts -> app?.let { OpenCard.show(it, parts) } })

    /** The scale this car's small windows have; null: not seen yet. */
    fun seenScale(): OpenParts.Scale? = engine.seen.value.scales.values.firstOrNull()

    /** With the service, in the builds that have it. Nothing is read until a stop or the Car page asks. */
    @Synchronized fun start(context: Context) {
        if (handle != null) return
        app = context.applicationContext
        load(context)
        handle = BackgroundCar.also(OpenParts.NAMES, { d, _ -> engine.every(d) }) { engine.got(it) }
    }

    /** The switch, and what this car has been seen to say. */
    fun load(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _tell.value = p.getBoolean(K_TELL, true)
        engine.recall(OpenParts.Seen.of(p.getString(K_SEEN, null)))
    }

    fun setTell(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(K_TELL, on).apply()
        _tell.value = on
        if (!on) engine.dismiss()
    }

    /** The Car page is in front: read more often. Close the handle to let go. */
    fun subscribe(): AutoCloseable {
        synchronized(this) { engine.pages++ }
        val closed = java.util.concurrent.atomic.AtomicBoolean(false)
        return AutoCloseable { if (closed.compareAndSet(false, true)) synchronized(this) { engine.pages-- } }
    }
}
