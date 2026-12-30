package org.oceanlive.nova.icc

import org.oceanlive.nova.icc.SideCamera.By
import org.oceanlive.nova.icc.SideCamera.Side
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What the car says about its brakes and its driver assistance, read while "Side cameras while driving" is on
 * (icc/DrivingCameras.kt). Read only. Nobody knows yet what most of the numbers mean, so none of them is taken for good or
 * bad by itself: it is compared with what it was right before the view was asked for. [log]: its name in the Drive log.
 * [well]: the numbers that are known and all mean it works, so that a change to one of them is nothing ([asBefore]).
 */
internal enum class Watched(val prop: String, val log: String, val rule: Rule, val about: About? = null, private val well: IntRange = IntRange.EMPTY) {
    LIMITED("FISKER_BUS2_ADAS_HIPRIODEGRADATIONSTS", "assistance limited (important)", Rule.SAME, About.ASSISTANCE),
    LIMITED_LESS("FISKER_BUS2_ADAS_LOPRIODEGRADATIONSTS", "assistance limited (other)", Rule.SAME, About.ASSISTANCE),
    FAULT("FISKER_BUS2_ADAS_SYSFLTWARNREQ", "assistance fault", Rule.SAME, About.ASSISTANCE),
    FAULT_KIND("FISKER_BUS2_ADAS_SYSFLTTYP", "assistance fault kind", Rule.SAME, About.ASSISTANCE),
    FAULT_LAMP("FISKER_BUS2_ADAS_FLTINDCR", "assistance fault lamp", Rule.SAME, About.ASSISTANCE),
    BRAKING("FISKER_BUS2_AEB_REAEB_STS", "emergency braking", Rule.SAME, About.BRAKING),
    COLLISION("FISKER_BUS2_ADAS_FACM_STS", "collision warning", Rule.SAME, About.COLLISION),
    COLLISION_LAMP("FISKER_BUS2_ADAS_FACM_TELLTALEREQ", "collision warning lamp", Rule.SAME, About.COLLISION),
    /** 0 off, 1 standby, 2 available, 3 active, 4 error: it goes between 1, 2 and 3 all the time in normal driving. */
    BLIND_SPOT("FISKER_BUS2_ADAS_BSDSTS", "blind spot", Rule.SAME, About.BLIND_SPOT, 1..3),
    BLIND_SPOT_LAMP("FISKER_BUS2_ADAS_BSM_ELKA_TELLTALEREQ", "blind spot lamp", Rule.SAME, About.BLIND_SPOT),
    CRUISE("FISKER_BUS2_ADAS_ACCDEGRDREQ", "cruise limited", Rule.SAME, About.CRUISE),
    ABS_LAMP("FISKER_BUS1_ESP_FLTINDCN_ABS", "ABS lamp", Rule.SAME, About.BRAKES),
    BRAKE_LAMP("FISKER_BUS1_ESP_FLTINDCN_EBD", "brake lamp", Rule.SAME, About.BRAKES),
    BRAKING_WARNS("FISKER_BUS2_ADAS_AEBWARNSTS", "emergency braking warns", Rule.QUIET, About.WARNS),
    BRAKING_ASKS("FISKER_BUS2_ADAS_AEB_RAEB_WARNREQ", "emergency braking warning asked for", Rule.QUIET, About.WARNS),
    TAKE_OVER("FISKER_BUS2_ADAS_DRVRTAKEOVRREQ", "take over", Rule.QUIET, About.TAKE_OVER),

    // these change in normal driving too (the turn signal alone pauses the lane keeping): only written down
    OFFERS_LEFT("FISKER_BUS2_ADASDC_SVS_LEFTFLNK3DBTTNSHW", "offers left", Rule.NOTED),
    OFFERS_RIGHT("FISKER_BUS2_ADASDC_SVS_RIGHTFLNK3DBTTNSHW", "offers right", Rule.NOTED),
    OFFERS_REAR("FISKER_BUS2_ADASDC_SVS_RRCAMBTTNSHW", "offers rear", Rule.NOTED),
    CAMERAS("FISKER_BUS2_ADASDC_SVS_AVAILABLESTS", "cameras available", Rule.NOTED),
    LANE("FISKER_BUS2_ADAS_LKASTS", "lane keeping", Rule.NOTED),
    LANE_EMERGENCY("FISKER_BUS2_ADAS_ELKASTS", "emergency lane keeping", Rule.NOTED),
    LANE_LAMP("FISKER_BUS2_ADAS_ELKA_TELLTALEREQ", "lane keeping lamp", Rule.NOTED),
    TEXT("FISKER_BUS2_ADAS_IDS_WARNTXTREQ", "warning text", Rule.NOTED),
    HOLDS_SPEED("FISKER_BUS2_ADAS_LGTCTRL_STS", "holds the speed", Rule.NOTED),
    STEERS("FISKER_BUS2_ADAS_LATCTRL_STS", "steers", Rule.NOTED);

    enum class Rule {
        /** Has to stay what it was before the view: any change counts as worse, as long as nobody knows its numbers. */
        SAME,
        /** Has to be 0, before the view and with it: a warning is on otherwise. */
        QUIET,
        /** Never closes anything. */
        NOTED,
    }

    /** What happened, for the driver. */
    enum class About(val words: String) {
        ASSISTANCE("the driver assistance changed what it reports"), BRAKING("the emergency braking changed what it reports"),
        COLLISION("the collision warning changed what it reports"), BLIND_SPOT("the blind-spot warning changed what it reports"),
        CRUISE("the cruise control changed what it reports"), BRAKES("a warning light of the brakes changed"),
        WARNS("the car gave an emergency braking warning"), TAKE_OVER("the car asked you to take over"),
    }

    /** Pure: whether [now] is as good as [was]: the same number, or one of those that mean it works. */
    fun asBefore(was: Int, now: Int): Boolean = now == was || now in well

    companion object {
        /** What can close a view: one batch, read with every look. */
        val GUARD: List<Watched> = entries.filter { it.rule != Rule.NOTED }
        /** What is only written down: read before, and now and then. */
        val NOTED: List<Watched> = entries.filter { it.rule == Rule.NOTED }
        /** Faults and warning lights: at speed they have to be what they were in Park, when the switch was turned on. */
        val FAULTS: List<Watched> = listOf(FAULT, FAULT_KIND, FAULT_LAMP, ABS_LAMP, BRAKE_LAMP)

        /** Pure: whether [now] says enough to guard a view at speed: the emergency braking, its warning, and something about faults. */
        fun enough(now: Map<Watched, Int>): Boolean = BRAKING in now && BRAKING_WARNS in now && listOf(LIMITED, FAULT, FAULT_LAMP).any { it in now }
        /** Pure: the first warning that is on, or null. */
        fun warning(now: Map<Watched, Int>): Watched? = GUARD.firstOrNull { it.rule == Rule.QUIET && (now[it] ?: 0) != 0 }
        /** Pure: all of [now] in one line, and what the car didn't say. */
        fun line(now: Map<Watched, Int>): String = entries.filter { it in now }.joinToString(", ") { "${it.log} ${now[it]}" }.ifEmpty { "nothing" } +
            entries.filter { it !in now }.let { if (it.isEmpty()) "" else "; not read: " + it.joinToString(", ") { w -> w.log } }
    }
}

/**
 * One view that is up while "Side cameras while driving" is on, from its request to its close: what it costs is watched, and
 * how it went is one line in the Drive log ([note]). Without Android and without the car, so each of its reasons is tested
 * (DrivingCamerasTest).
 *
 * Up to 16 km/h it only takes notes: a view there is what it always was. Above it ([atSpeed]) it says when the view has to go
 * ([look]): a warning is on, a reading isn't what it was [before] or in Park ([parked]) or is missing, the car closed the view
 * itself, or it was up long enough. After a warning or a change nothing opens above 16 km/h any more until the driver turned
 * the switch on again in Park ([End.shuts]). What is still [different] when it closes, at any speed, is looked at once more
 * after that ([DrivingCameras]).
 */
internal class DriveGuard(val side: Side, var by: By, val before: Map<Watched, Int>, private val openedAt: Long, private val openedKmh: Double?,
                          private val parked: Map<Watched, Int> = emptyMap()) {
    /**
     * Why a view ended at speed. [line]: for Settings, behind "closed, ". [page]: what the page says; null: it goes at once,
     * without a word. [log]: with the numbers. [shuts]: nothing opens at speed any more until the switch is turned on in Park again.
     */
    data class End(val line: String, val page: String?, val log: String = line, val shuts: Boolean = false)

    private val last = HashMap(before)
    private val changes = ArrayList<String>()
    /** Every reading that was something else than before in between: read once more after the close. */
    val changed = LinkedHashSet<Watched>()
    /** The latest readings; what wasn't read yet is what it was before. */
    val latest: Map<Watched, Int> get() = HashMap(last)
    /** What isn't as before now, of those that have to be, with what it was. */
    val different: Map<Watched, Int> get() = before.filter { (w, was) -> w.rule == Watched.Rule.SAME && last[w].let { it == null || !w.asBefore(was, it) } }
    /** Since when it is up at speed: from above 16 km/h until below 14. */
    private var fastSince: Long? = openedAt.takeIf { openedKmh != null && abs(openedKmh) >= GatedWrites.LIVE_OPEN_KMH }
    private var sent = false
    private var unread = 0
    /** The speed when it was last read, and the highest. */
    var kmh: Double? = openedKmh; private set
    private var top = abs(openedKmh ?: 0.0)
    val atSpeed: Boolean get() = fastSince != null

    /** One look: the speed ([kmh], null: not read), the readings, and which view the car sends. Null: it may stay. */
    fun look(at: Long, kmh: Double?, now: Map<Watched, Int>, view: Int?): End? {
        if (kmh != null) { this.kmh = kmh; top = maxOf(top, abs(kmh)) }
        for ((w, v) in now) {
            val was = last.put(w, v)
            if (was != null && was != v) { changed += w; if (changes.size < MAX_CHANGES) changes += "${w.log} $was to $v (${secs(at - openedAt)}, ${speed(this.kmh)})" }
        }
        if (view == side.value) sent = true
        val gotFast = fastSince == null
        if (kmh != null) { if (abs(kmh) > SideCamera.CLOSE_KMH) fastSince = fastSince ?: at else if (abs(kmh) < GatedWrites.LIVE_OPEN_KMH) fastSince = null }
        val since = fastSince ?: run { unread = 0; return null }

        // the driver has to look at the road now: nothing to read, the page just goes
        Watched.warning(now)?.let { return shut(it, "${it.log} ${now[it]}").copy(page = null) }
        if (!Watched.enough(before)) return End(UNREAD, "$CLOSED $UNREAD.", "not all readings from before the view are there")
        val other = Watched.GUARD.firstOrNull { w -> w.rule == Watched.Rule.SAME && before[w].let { b -> b != null && now[w].let { it != null && !w.asBefore(b, it) } } }
        if (other != null) {
            val numbers = "${other.log} ${before[other]} to ${now[other]}"
            // opened at parking speed: something may switch over just because the car drives off now. The look after the close says more
            return if (gotFast) End(DROVE_OFF, if (by == By.SIGNAL) null else "$CLOSED $DROVE_OFF. Below 14 km/h (9 mph) you can open it again.", "$DROVE_OFF: $numbers")
                else shut(other, numbers)
        }
        parked.entries.firstOrNull { (w, was) -> now[w].let { it != null && it != was } }?.let { (w, was) ->
            return End(sinceParked(w), if (by == By.SIGNAL) null else "$CLOSED ${sinceParked(w)}.", "${sinceParked(w)}: ${w.log} $was to ${now[w]}")
        }
        unread = if (Watched.GUARD.any { it in before && it !in now }) unread + 1 else 0
        if (unread >= SideCamera.CLOSE_LOOKS) return End(UNREAD, "$CLOSED $UNREAD.", "not read any more: " + Watched.GUARD.filter { it in before && it !in now }.joinToString(", ") { it.log })
        if (sent && view == 0) return byTheCar(this.kmh)
        if (!sent && view == 0 && by == By.PAGE && at - openedAt >= NOT_SENT_MS) return notSent(this.kmh)
        val most = if (by == By.SIGNAL) SIGNAL_MS else HAND_MS
        if (at - since < most - LOOK_AHEAD_MS) return null
        return End("${most / 1000} seconds are the most while driving", if (by == By.SIGNAL) null else "Closed: while you drive, a camera stays open for ${most / 1000} seconds.\nTap one to open it again.")
    }

    private fun shut(w: Watched, numbers: String) = End(w.about!!.words, "$CLOSED ${w.about.words}. $STAYS_SHUT", "${w.about.words}: $numbers", shuts = true)

    /** The line for the Drive log, when it is closed because of [why]. */
    fun note(at: Long, why: String): String = "${side.name.lowercase()}, ${if (by == By.SIGNAL) "signal" else "by hand"}: opened at ${speed(openedKmh)}, closed at ${speed(kmh)}" +
        (if (top.roundToInt() > maxOf(abs(openedKmh ?: 0.0), abs(kmh ?: 0.0)).roundToInt()) ", up to ${speed(top)}" else "") + " after ${secs(at - openedAt)}, $why; " +
        (if (changes.isEmpty()) "none of ${before.size} readings changed" else "changed: " + changes.joinToString("; ") + if (changes.size == MAX_CHANGES) "; and more" else "")

    companion object {
        /** The longest at speed: with the signal, and by hand. */
        const val SIGNAL_MS = 15_000L
        const val HAND_MS = 30_000L
        /** It closes this much earlier than that: the next look would be too late. */
        const val LOOK_AHEAD_MS = 500L
        /** Asked for by hand, and the car hasn't sent it by then. */
        const val NOT_SENT_MS = 4_000L
        private const val MAX_CHANGES = 12
        private const val CLOSED = "The camera closed:"
        private const val SWITCH = DrivingCameras.TITLE
        const val UNREAD = "Driftwood can't read the car's driver assistance"
        const val DROVE_OFF = "the car's readings changed as it drove off"
        const val STAYS_SHUT = "Above 16 km/h (10 mph) the cameras stay shut until you turn them on again in Park."

        /** It was up before the switch was on, so nothing is known from before it. */
        val UNGUARDED = End("it was open before $SWITCH was on", "$CLOSED it was open before $SWITCH was on.\nTap a camera to open it again.")
        /** Why nothing opens at speed for now: [w] isn't what it was in Park, or what it was before the last view. */
        fun sinceParked(w: Watched) = "since you turned on $SWITCH, ${w.about!!.words}"
        fun sinceLast(w: Watched) = "since the last picture, ${w.about!!.words}"
        /** [w] changed with the [side] view up, and is what it was again right after the close: the view looks like the reason. */
        fun wentBack(w: Watched, side: Side) = "${w.about!!.words} while the ${side.name.lowercase()} camera was open, and went back once it closed".let { End(it, "$CLOSED $it. $STAYS_SHUT", shuts = true) }

        /** The car ended the view by itself: how fast it was is what the owner wants to know. */
        fun byTheCar(kmh: Double?) = End("the car closed it at ${speed(kmh)}", "The car closed its camera at ${speed(kmh)}.")
        fun notSent(kmh: Double?) = End("the car didn't send it at ${speed(kmh)}", "The car didn't send this camera at ${speed(kmh)}.")

        /** Pure: "52 km/h (32 mph)". */
        fun speed(kmh: Double?): String = if (kmh == null || kmh.isNaN()) "an unknown speed" else "${abs(kmh).roundToInt()} km/h (${(abs(kmh) * 0.621371).roundToInt()} mph)"
        private fun secs(ms: Long): String = "${ms / 1000}.${ms % 1000 / 100} s"
    }
}

/** What the readings were on this drive above 16 km/h with no view up, so that a change with one can be judged; one line in the Drive log for it. */
internal class QuietDrive {
    private val seen = LinkedHashMap<Watched, LinkedHashSet<Int>>()
    private var looks = 0
    private var from = 0.0
    private var to = 0.0

    fun add(kmh: Double, now: Map<Watched, Int>) {
        val v = abs(kmh)
        if (looks++ == 0) { from = v; to = v } else { from = minOf(from, v); to = maxOf(to, v) }
        for ((w, n) in now) seen.getOrPut(w) { LinkedHashSet() }.let { if (it.size < 12) it += n }
    }

    /** The line, and it starts over; null: nothing was read. */
    fun line(): String? {
        if (looks == 0) return null
        val (moved, same) = seen.toList().partition { it.second.size > 1 }
        val out = "without a camera, ${DriveGuard.speed(from)} to ${DriveGuard.speed(to)}, $looks looks: " +
            moved.joinToString("; ") { (w, all) -> "${w.log} was ${all.joinToString(" and ")}" }.ifEmpty { "nothing changed" } +
            (if (same.isEmpty()) "" else "; always " + same.joinToString(", ") { (w, all) -> "${w.log} ${all.first()}" })
        seen.clear(); looks = 0
        return out
    }
}
