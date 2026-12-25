package org.oceanlive.nova.icc

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.SideCamera.By
import org.oceanlive.nova.icc.SideCamera.Side
import kotlin.math.abs

/**
 * Settings, "Side cameras while driving": with it the Cameras page's Left and Right and the side camera with the turn signal
 * work at any forward speed, not only at parking speed ([GatedWrites.tooFast] is the one place that lifts the limit). Only in
 * the owner's own build, off until it is turned on in Park: nobody has seen what the car does then. The computer that makes
 * the picture also runs the driver assistance, and whether that suffers isn't known.
 *
 * So what the car says about its brakes and its driver assistance ([Watched]) is read right before a view is asked for
 * ([prepare]) and again with every look while it is up ([sample], [look]). If something changes at speed, the view closes and
 * the switch goes off by itself ([shut]), until the driver turns it on again in Park. That sees only what the car reports: a
 * car that says nothing is no proof that all is well.
 *
 * What a view may have changed itself never counts as "before" for the next one ([Was]): a reading that is still different when
 * a view closes, at whatever speed, is looked at again. If it went back right after the close, the view looks like the reason,
 * and the switch goes off. If not, nothing is asked for at speed until it reads as before. The faults and warning lights are
 * also held against what they were in Park when the switch was turned on.
 *
 * Nothing is sent from here: every request and every close stays [SideCamera]'s, which asks here before the one and does the
 * other. With the switch off nothing is read either, and everything is as it is on every other car.
 */
object DrivingCameras {
    const val TITLE = "Side cameras while driving"
    val offeredHere: Boolean get() = OwnerPreview.untriedCommands

    private const val PREFS = "nova"
    private const val KEY = "drivingCameras"
    private const val KEY_SHUT = "drivingCamerasShut"
    private const val KEY_WAS = "drivingCamerasWas"

    /** Between two looks while a view is up: with the time the reading takes, every reading that can close it comes at least twice a second. */
    const val LOOK_MS = 250L
    /** What was read this lately still counts as "right before". */
    const val FRESH_MS = 2_000L
    /** While a signal is on, the readings are kept younger than this. */
    const val SOON_MS = 1_000L
    /** Without a view: read this often at speed, to know what is usual. */
    const val QUIET_MS = 5_000L
    /** Right after a close the car may still be sending the view: what is read then isn't "without a camera". */
    const val SETTLE_MS = 1_500L
    /** So long after a close the readings that had changed are looked at once more. */
    const val AFTER_MS = 3_000L
    /** A reading that goes back within this time after the close, or by the first look after it, went back because of it. */
    const val BACK_MS = 5_000L
    /** With a view up, those that are only written down are read this often. */
    const val NOTED_MS = 2_000L

    const val IN_PARK = "This can only be turned on in Park, with the car standing."
    const val NO_CAR = "Driftwood can't read the car now. Try again in a moment."
    const val STILL_OPEN = "A camera is open, or was a moment ago. Close it, wait a moment and try again."
    const val WARNS_ALWAYS = "The car reports a warning, even in Park. As long as it does, the cameras stay shut above 14 km/h (9 mph)."
    const val NOT_SAID = "The car doesn't say how its emergency braking is, so the cameras stay shut above 14 km/h (9 mph)."

    private val lock = Any()
    private val onFlow = MutableStateFlow(false)
    private val shutFlow = MutableStateFlow<String?>(null)
    private val answerFlow = MutableStateFlow<String?>(null)
    private val waitsFlow = MutableStateFlow<String?>(null)
    /** The switch. */
    val on: StateFlow<Boolean> get() = onFlow
    /** Why Driftwood turned it off by itself, until the driver turns it on again; null: it didn't. */
    val shut: StateFlow<String?> get() = shutFlow
    /** What came of the last tap on the switch, where there is something to say. */
    val answer: StateFlow<String?> get() = answerFlow
    /** Why the cameras stay shut at speed for now, with the switch on; null: they don't. */
    val waits: StateFlow<String?> get() = waitsFlow
    /** Keeps the switch, [shut] and what the readings have to be ([encode]) on the car. */
    @Volatile private var save: ((Boolean, String?, String) -> Unit)? = null

    /** What the faults and warning lights were in Park when the switch was turned on. */
    private var parked: Map<Watched, Int> = emptyMap()
    /** A reading that was still different when the [side] view closed at [at]: it was [value] before. [looked]: it was read again since. */
    private class Was(val value: Int, val at: Long, val side: Side, var looked: Boolean = false)
    /** Until each of them reads as before, nothing is asked for at speed. */
    private val held = LinkedHashMap<Watched, Was>()

    /** The readings from before a view, and the moment; null: those of the last view, for one that opens right behind it. */
    private class Base(val at: Long?, val kmh: Double?, val now: Map<Watched, Int>)
    private var base: Base? = null
    private var guard: DriveGuard? = null
    private var notedAt = 0L
    /** The view closed at speed or not, and these readings had changed: what are they a moment later? */
    private class Owes(val at: Long, val before: Map<Watched, Int>)
    @Volatile private var owes: Owes? = null
    private var closedAt: Long? = null
    private val still = QuietDrive()

    /** Why the view that was asked for last had to end at speed; null: it didn't. */
    @Volatile internal var ended: DriveGuard.End? = null
        private set

    /** The switch, off the main thread or on it; reads the setting once. */
    fun load(c: Context) {
        synchronized(lock) {
            if (save != null || !offeredHere) return
            val p = (c.applicationContext ?: c).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            save = { on, why, was -> p.edit().putBoolean(KEY, on).putString(KEY_WAS, was).apply { if (why == null) remove(KEY_SHUT) else putString(KEY_SHUT, why) }.apply() }
            onFlow.value = runCatching { p.getBoolean(KEY, false) }.getOrDefault(false)
            shutFlow.value = runCatching { p.getString(KEY_SHUT, null) }.getOrNull()
            restore(runCatching { p.getString(KEY_WAS, null) }.getOrNull())
        }
    }

    /** The driver's tap on the switch. Off at once and always; on only after the car said that it stands in Park. */
    fun set(c: Context, on: Boolean) {
        load(c)
        if (on) Thread({ runCatching { turnOn() } }, "driving-cameras").apply { isDaemon = true; start() } else turnOff()
    }

    internal fun turnOff() { put(false, null); answerFlow.value = null }

    /**
     * Asks the car, and turns it on in Park. What the faults and warning lights read now is what they have to be from here on,
     * so no view may be up, or have been a moment ago. Off the main thread.
     */
    internal fun turnOn() {
        val (r, now) = readAll()
        val lately = synchronized(lock) { closedAt.let { it != null && GatedWrites.now() - it < AFTER_MS } }
        val why = when {
            r.gearSig == null && r.speedKmh == null -> NO_CAR
            r.demo || GatedWrites.parkReason(r) != null || GatedWrites.stationaryReason(r) != null -> IN_PARK
            SideCamera.open || lately -> STILL_OPEN
            else -> null
        }
        if (why == null) {
            synchronized(lock) { parked = now.filterKeys { it in Watched.FAULTS }; held.clear(); base = null; put(true, null) }
            say("on, in Park: ${Watched.line(now)}")
        }
        answerFlow.value = why ?: NOT_SAID.takeIf { !Watched.enough(now) } ?: WARNS_ALWAYS.takeIf { Watched.warning(now) != null }
    }

    private fun put(on: Boolean, why: String?) { synchronized(lock) { onFlow.value = on; shutFlow.value = why; if (!on) waitsFlow.value = null; keep() } }
    private fun keep() { save?.invoke(onFlow.value, shutFlow.value, encode(parked, held.mapValues { it.value.value })) }

    /** Off by itself, because of [why]. */
    private fun turnedOff(why: String, kmh: Double? = null) {
        put(false, "$TITLE turned itself off${if (kmh != null) " at ${DriveGuard.speed(kmh)}" else ""}: $why. Turn it on again in Park.")
        answerFlow.value = null
    }

    /** Driftwood was stopped with a view up at speed: the view may be why, so it isn't asked for at speed again just like that. */
    internal fun stopped() { if (onFlow.value) { turnedOff("Driftwood stopped while a camera was open"); say("off: Driftwood stopped with a view open at speed") } }

    /** Pure: what the readings have to be, for the car: [parked], then those that a view left different ("FAULT=1,ABS_LAMP=0;BRAKING=2"). */
    internal fun encode(parked: Map<Watched, Int>, held: Map<Watched, Int>): String = listOf(parked, held).joinToString(";") { m -> m.entries.joinToString(",") { "${it.key.name}=${it.value}" } }
    /** Pure: [encode]'s way back; what can't be read is left out. */
    internal fun decode(s: String?): List<Map<Watched, Int>> = s.orEmpty().split(";").map { part ->
        part.split(",").mapNotNull { e -> Watched.entries.firstOrNull { it.name == e.substringBefore("=") }?.let { w -> e.substringAfter("=", "").toIntOrNull()?.let { w to it } } }.toMap()
    }.let { it + List(2) { emptyMap() } }.take(2)
    private fun restore(s: String?) {
        val (p, h) = decode(s)
        parked = p; held.clear()
        for ((w, v) in h) held[w] = Was(v, GatedWrites.now() - BACK_MS - 1, Side.LEFT, looked = true)
        waitsFlow.value = waitText(waitsFor(emptyMap())).takeIf { onFlow.value }
    }

    /** Whether it counts now: [GatedWrites] puts it into every reading. */
    internal val allowed: Boolean get() = onFlow.value && GatedWrites.ownerBuild()

    /** One batch each: the gear and the speed with what is only written down, then what can close a view. In reverse nothing after the gear. */
    private fun readAll(): Pair<GatedWrites.Readings, Map<Watched, Int>> {
        val (r, noted) = GatedWrites.readWith(Watched.NOTED.map { it.prop })
        if (GatedWrites.inReverse(r)) return r to emptyMap()
        return r to (read(Watched.GUARD) + Watched.NOTED.zip(noted).mapNotNull { (w, v) -> v?.let { w to it } })
    }
    private fun read(what: List<Watched>): Map<Watched, Int> {
        val props = what.mapNotNull { VhalProps.byName[it.prop] }
        if (props.size != what.size) return emptyMap()
        return what.zip(VhalBridge.readBatch(props)).mapNotNull { (w, r) -> (r as? VhalBridge.Result.Ok)?.value?.trim()?.toDoubleOrNull()?.takeIf { !it.isNaN() }?.let { w to it.toInt() } }.toMap()
    }
    private fun speedOf(r: GatedWrites.Readings): Double? = r.speedKmh?.takeIf { r.speedValid == GatedWrites.VALID && !it.isNaN() }

    private fun say(line: String) = GatedWrites.sink("driving cameras: $line")

    // ---- what a view left different ----

    /** The lock is held: the view of [g] is over, and these aren't as before it. */
    private fun hold(g: DriveGuard, at: Long) {
        for ((w, was) in g.different) held[w] = Was(was, at, g.side)
        if (g.different.isNotEmpty()) { waitsFlow.value = waitText(waitsFor(g.latest)).takeIf { onFlow.value }; keep() }
    }

    /** The lock is held: new readings, whether a view is up or not. The first of [held] that went back because its view closed, or null. */
    private fun settle(now: Map<Watched, Int>, at: Long): DriveGuard.End? {
        if (now.isEmpty()) return null
        var back: DriveGuard.End? = null
        val it = held.entries.iterator()
        val some = held.size
        while (it.hasNext()) {
            val (w, was) = it.next()
            val v = now[w] ?: continue
            if (v == was.value) { it.remove(); if (!was.looked || at - was.at <= BACK_MS) back = back ?: DriveGuard.wentBack(w, was.side) }
            was.looked = true
        }
        waitsFlow.value = waitText(waitsFor(now)).takeIf { onFlow.value }
        if (held.size != some) keep()
        return back
    }

    /** Why nothing may be asked for at speed now, with nothing warning: a reading isn't what it has to be again. */
    private fun waitsFor(now: Map<Watched, Int>): String? = held.keys.firstOrNull()?.let { DriveGuard.sinceLast(it) }
        ?: parked.entries.firstOrNull { (w, was) -> now[w].let { it != null && it != was } }?.let { DriveGuard.sinceParked(it.key) }
    private fun waitText(why: String?): String? = why?.let { "Above 14 km/h (9 mph) the cameras stay shut for now: $it. They open again when it reads as before, or when you turn this off and on again in Park." }

    /** A view that would be asked for at speed has to wait a moment: what the last one left different hasn't been looked at yet. */
    internal val unsettled: Boolean get() = fast && synchronized(lock) { owes != null && held.isNotEmpty() }

    // ---- without a view ----

    /**
     * Reads what will count as "before", unless that was done less than [young] ago. Never while a view is up: what was read
     * before the first one goes on counting, and also for one that opens right after it. Off the main thread, and in nobody's lock.
     */
    internal fun prepare(young: Long = FRESH_MS) {
        if ((!allowed && owes == null) || SideCamera.open) return
        val t = GatedWrites.now()
        if (synchronized(lock) { guard != null || base?.at.let { it != null && t - it < young } || closedAt.let { it != null && t - it < SETTLE_MS } }) return
        val (r, now) = readAll()
        val read = GatedWrites.now(); val v = speedOf(r)
        synchronized(lock) {
            if (guard != null) return
            // (in reverse it isn't looked at now: the first look after it says whether it went back)
            val o = owes?.takeIf { read - it.at >= AFTER_MS }?.also { owes = null }
            if (GatedWrites.inReverse(r)) return
            base = Base(read, v, now)
            if (allowed && v != null && abs(v) > SideCamera.CLOSE_KMH && now.isNotEmpty()) still.add(v, now)
            if (o != null) say("after closing: " + o.before.entries.joinToString(", ") { (w, was) -> "${w.log} ${now[w]?.let { n -> if (n == was) "$n again" else "$n, it was $was" } ?: "not read"}" })
            settle(now, read)?.let { if (onFlow.value) { turnedOff(it.line, v); say("off: ${it.line}") } }
        }
    }

    /** The turn signal's thread, while it has no view: [r] is its look, [signals]: a signal is on. */
    internal fun quiet(r: GatedWrites.Readings, signals: Boolean) {
        if (!allowed || GatedWrites.inReverse(r)) return
        val v = speedOf(r)
        if (r.gearSig == HeadUnit.GEARSIG_P) synchronized(lock) { still.line() }?.let(::say)
        else if (signals) return prepare(SOON_MS)
        // at any speed, and more often, as long as something has to read as before again: a stop at a light is enough for that
        if (waitsFlow.value != null) prepare(FRESH_MS)
        else if (v != null && abs(v) > SideCamera.CLOSE_KMH && r.gearSig in GatedWrites.FORWARD) prepare(QUIET_MS)
    }

    // ---- a view, for SideCamera ----

    /**
     * Why [side] may not be asked for now, or null. At parking speed never a word: everything there is as ever. At speed the
     * readings have to be there and as they have to be ([waitsFor]), no warning may be on, the car has to offer this view, and by
     * hand the last request has to be a moment ago ([soon]: it isn't); the turn signal has a pause of its own. With a view up its
     * latest readings count, not those from before it.
     */
    internal fun ready(side: Side, who: By, soon: Boolean): String? {
        if (!allowed) return null
        val (was, now) = synchronized(lock) { guard?.let { it.kmh to it.latest } ?: base.let { b -> b?.kmh?.takeIf { b.at != null } to b?.now.orEmpty() } }
        val kmh = was ?: speedOf(GatedWrites.read())
        if (kmh != null && abs(kmh) < GatedWrites.LIVE_OPEN_KMH) return null
        val at = DriveGuard.speed(kmh)
        val warns = Watched.warning(now)
        val why = when {
            who == By.PAGE && (soon || unsettled) -> "that was too soon after the last one, tap it again"
            !Watched.enough(now) || synchronized(lock) { parked.keys.any { it !in now } } -> DriveGuard.UNREAD
            warns != null -> warns.about!!.words
            else -> synchronized(lock) { waitsFor(now) } ?: if ((now[Watched.offers(side)] ?: 0) == 0) "the car doesn't offer this camera at $at" else return null
        }
        say("${side.name.lowercase()} not asked for at $at, $why${if (warns != null) ": ${warns.log} ${now[warns]}" else ""}")
        return why
    }

    /** The request for [side] went out. */
    internal fun opened(side: Side, who: By) {
        ended = null
        if (!allowed) { synchronized(lock) { guard = null }; return }
        val t = GatedWrites.now()
        synchronized(lock) {
            val old = guard
            old?.let { say(it.note(t, "the other camera was tapped")); hold(it, t) }
            val before = old?.before ?: base?.now.orEmpty()
            if (old == null) say("before ${side.name.lowercase()}: ${Watched.line(before)}")
            // what the last view left different isn't "before" for this one
            guard = DriveGuard(side, who, before + held.mapValues { it.value.value }, t, if (old != null) old.kmh else base?.kmh, parked)
            base = null; owes = null; notedAt = t
        }
    }

    /** The driver tapped the camera that the turn signal opened. */
    internal fun takenOver() { synchronized(lock) { guard?.by = By.PAGE } }

    /** Past parking speed, by the view that is up or else by what was read before one: a view stands at speed, or would. */
    internal val fast: Boolean get() = allowed && synchronized(lock) { guard?.atSpeed ?: base?.kmh.let { it != null && abs(it) >= GatedWrites.LIVE_OPEN_KMH } }

    /** A view is up and has to be looked at more often. */
    internal val guards: Boolean get() = allowed && synchronized(lock) { guard != null }

    /** The readings for one [look]; null: none are needed. In nobody's lock: nothing that closes a view waits for them. */
    internal fun sample(): Map<Watched, Int>? {
        if (!guards) return null
        val t = GatedWrites.now()
        val all = synchronized(lock) { (t - notedAt >= NOTED_MS).also { if (it) notedAt = t } }
        return read(Watched.GUARD) + if (all) read(Watched.NOTED) else emptyMap()
    }

    /** One look at the view that is up ([sent]: which one the car sends; [now]: its [sample], if there is one): why it has to close, or null. */
    internal fun look(r: GatedWrites.Readings, sent: Int?, now: Map<Watched, Int>?): String? {
        if (!r.fast) return null
        val v = speedOf(r); val t = GatedWrites.now()
        val end = synchronized(lock) {
            val g = guard
            val own = if (g != null) now?.let { g.look(t, v, it, sent) } else DriveGuard.UNGUARDED.takeIf { v != null && abs(v) > SideCamera.CLOSE_KMH }
            // what the last view had left different went back with this one hardly up
            val back = now?.let { settle(it, t) }
            if (back != null) { turnedOff(back.line, g?.kmh); say("off: ${back.line}") }
            (own ?: back?.takeIf { g?.atSpeed == true })?.also { if (it.shuts && it !== back) turnedOff("${it.line} while the ${g?.side?.name?.lowercase()} camera was open", g?.kmh) }
        } ?: return null
        ended = end
        return end.log
    }

    /** The car took the 0. Whether the view was a guarded one. */
    internal fun closed(why: String): Boolean {
        val t = GatedWrites.now()
        synchronized(lock) {
            closedAt = t; base = null
            val g = guard ?: return false
            guard = null
            base = Base(null, g.kmh, g.before)
            say(g.note(t, why)); hold(g, t)
            if (g.changed.isNotEmpty()) owes = Owes(t, g.changed.associateWith { g.before.getValue(it) })
        }
        return true
    }

    /** Whether [after] still has something to do. */
    internal val pending: Boolean get() = owes != null
    /** What had changed, once more a moment after the close. */
    internal fun after() { if (owes.let { it != null && GatedWrites.now() - it.at >= AFTER_MS }) prepare(0) }

    internal fun resetForTest(on: Boolean = false) {
        synchronized(lock) { save = null; base = null; guard = null; owes = null; closedAt = null; still.line(); ended = null; parked = emptyMap(); held.clear() }
        onFlow.value = on; shutFlow.value = null; answerFlow.value = null; waitsFlow.value = null
    }
}
