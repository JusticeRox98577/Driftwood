package org.oceanlive.nova.road

import org.oceanlive.nova.icc.VhalProps

/**
 * Which property the Road view reads next (pure, unit-tested: RoadSchedulerTest).
 *
 * The bridge takes one command per TCP connection and the whole app shares about 20 requests a second
 * (VhalBridge.MIN_GAP_MS), so the Road view gets a budget of [budgetPerSec] reads a second (at most [MAX_BUDGET]),
 * spaced evenly: the rest stays free for the other screens' live data, the probe and writes.
 *
 * Each property has a period and a priority ([plan]). The next read is the due item (read at least one period ago)
 * with the highest score: how many periods it is overdue times its priority's weight; an item [STARVE_RATIO] periods
 * late goes first whatever its priority. [plan] fits the periods to the budget ([fit]), slowing the least useful
 * reads first, so every item is read close to its (fitted) period however many objects there are, and the poller sizes
 * its freshness windows from those periods ([positionPeriods]).
 */
class RoadScheduler(budgetPerSec: Int = DEFAULT_BUDGET) {
    /**
     * One property to poll every [periodMs] at [priority]. [kind], [slot] and [tier] say what it is, so [fit] knows
     * what to slow down first when the plan asks for more than the budget.
     */
    data class Item(
        val prop: VhalProps.Prop, val periodMs: Long, val priority: Int,
        val kind: Kind = Kind.SCENE, val slot: Int = 0, val tier: Tier? = null,
    )

    /** What an item is for: [CORE] the object count (and the cruise's target while objects are tracked); [POS] an object's position (and a sign about to flip). */
    enum class Kind { CORE, SCENE, POS, SIGN, ATTR, SLOW, DEBUG, DISCOVERY }

    /** Polling tier of an active slot: [FAST] the nearest object, [NEAR] the next few, [FAR] the rest. */
    enum class Tier { FAST, NEAR, FAR }

    val budgetPerSec: Int = budgetPerSec.coerceIn(1, MAX_BUDGET)
    /** The least time between two reads. */
    val minGapMs: Long = (1000L + this.budgetPerSec - 1) / this.budgetPerSec

    private val lastReadAt = HashMap<String, Long>()
    private var nextAllowedAt = Long.MIN_VALUE
    private var items: List<Item> = emptyList()

    /** Replaces the items (when the active slots or the debug panel change); what was read when is kept. */
    fun setItems(list: List<Item>) { items = list }
    fun items(): List<Item> = items

    /** The next property to read now, or null (the budget is spent for now, or nothing is due). */
    fun next(nowMs: Long): VhalProps.Prop? {
        if (nowMs < nextAllowedAt) return null
        var best: Item? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (it in items) {
            val last = lastReadAt[it.prop.name]
            val ratio = if (last == null) NEVER_READ else (nowMs - last).toDouble() / it.periodMs
            if (ratio < 1.0) continue
            val score = if (ratio >= STARVE_RATIO) STARVING + ratio else ratio * weight(it.priority)
            if (score > bestScore) { bestScore = score; best = it }
        }
        val b = best ?: return null
        lastReadAt[b.prop.name] = nowMs
        nextAllowedAt = nowMs + minGapMs
        return b.prop
    }

    /** How long until something could be read (for the loop's sleep). */
    fun waitMs(nowMs: Long): Long {
        if (nowMs < nextAllowedAt) return nextAllowedAt - nowMs
        var soonest = Long.MAX_VALUE
        for (it in items) {
            val last = lastReadAt[it.prop.name] ?: return 0
            soonest = minOf(soonest, last + it.periodMs - nowMs)
        }
        return if (soonest == Long.MAX_VALUE) IDLE_MS else soonest.coerceAtLeast(0)
    }

    /** Reads [props] as soon as the budget allows (a sign that may have flipped, attributes of a new object). */
    fun forget(props: Collection<VhalProps.Prop>) { for (p in props) lastReadAt.remove(p.name) }

    /** Forget when everything was read (a fresh start reads everything once). */
    fun reset() { lastReadAt.clear(); nextAllowedAt = Long.MIN_VALUE }

    companion object {
        const val DEFAULT_BUDGET = 12
        const val MAX_BUDGET = 15
        const val STARVE_RATIO = 3.5
        /** The plan is fitted to this share of the budget (headroom for jitter and forced re-reads). */
        const val FILL = 0.85
        private const val STARVING = 1_000_000.0
        private const val NEVER_READ = 1_000.0
        const val IDLE_MS = 250L

        /** How many objects get the fast position rate, and how many the near one. */
        const val MAX_FAST_SLOTS = 1
        const val MAX_NEAR_SLOTS = 3

        // periods (ms)
        const val OBJNR_MS = 1_000L
        const val ACC_TARGET_MS = 1_000L
        const val ACC_STATE_MS = 2_000L
        const val CURVATURE_MS = 2_000L
        const val LANE_WIDTH_MS = 4_000L
        const val LANE_SLOW_MS = 6_000L
        const val EXTRAS_MS = 6_000L
        const val POS_FAST_MS = 500L
        const val POS_NEAR_MS = 1_000L
        const val POS_FAR_MS = 2_000L
        const val SIGN_MS = 3_000L
        const val CONF_BRAKE_MS = 2_000L
        const val SLOT_SLOW_MS = 6_000L
        const val DEBUG_MS = 6_000L
        const val DISCOVERY_MS = 6_000L

        fun weight(priority: Int): Double = when { priority >= 3 -> 4.0; priority == 2 -> 3.0; priority == 1 -> 2.0; else -> 1.0 }

        /**
         * The items for [active] slots (slot number to its tier) and, with [debug] (the raw-values panel open), the
         * signals only that panel shows. Inactive slots get a slow LONGDIST probe each, so new objects are found.
         */
        fun plan(active: Map<Int, Tier>, debug: Boolean, hotSigns: Set<VhalProps.Prop> = emptySet(),
                 budgetPerSec: Int = DEFAULT_BUDGET): List<Item> {
            val sc = RoadProps.Scene
            val out = ArrayList<Item>()
            // the object count only earns its fast rate if it is trusted (seen on the car 2026-12-18: it stays 0 while
            // slots hold objects, RoadDecode.A_OBJNR_FILLS_FIRST_SLOTS); otherwise it is read slowly, for the recordings
            out += if (RoadDecode.A_OBJNR_FILLS_FIRST_SLOTS) Item(sc.OBJNR, OBJNR_MS, 3, Kind.CORE) else Item(sc.OBJNR, EXTRAS_MS, 0)
            out += Item(sc.LANE_CURVATURE, CURVATURE_MS, 1)
            out += Item(sc.LEFT_LANE_WIDTH, LANE_WIDTH_MS, 1)
            out += Item(sc.RIGHT_LANE_WIDTH, LANE_WIDTH_MS, 1)
            for (p in listOf(sc.LEFT_LANE_TYPE, sc.RIGHT_LANE_TYPE, sc.REAL_LANE_WIDTH, sc.LANE_MARKING_TYPE, sc.LANE_MARKING_DISTANCE))
                out += Item(p, LANE_SLOW_MS, 0)
            for (p in listOf(sc.ACC_GAP, sc.CONSTRUCTION_TYPE, sc.CONSTRUCTION_DIST)) out += Item(p, EXTRAS_MS, 0)
            // the cruise's view, slowly: its primary target (the lead car) about once a second while objects are
            // tracked (otherwise rarely), its state every 2 s (the status line's hint; slowed first under load), the
            // next target rarely. They take the untrusted object count's place in the budget.
            // (with objects it is CORE like the object count: never slowed, the lead car depends on it)
            out += if (active.isNotEmpty()) Item(sc.ACC_PRIMARY_TARGET, ACC_TARGET_MS, 3, Kind.CORE) else Item(sc.ACC_PRIMARY_TARGET, EXTRAS_MS, 0)
            out += Item(sc.ACC_STATE, ACC_STATE_MS, 0)
            out += Item(sc.ACC_SECOND_TARGET, EXTRAS_MS, 0)
            if (debug) for (p in listOf(sc.EGO_LANE_TYPE, sc.EGO_LANE_STATUS, sc.EGO_LANE_COLOR, sc.EGO_DECEL_LANE, sc.EGO_CARPOOL_LANE))
                out += Item(p, DEBUG_MS, 0, Kind.DEBUG)
            for (s in RoadProps.SLOTS) {
                val tier = active[s.n]
                if (tier == null) { out += Item(s.longDist, DISCOVERY_MS, 0, Kind.DISCOVERY, s.n); continue }
                val pos = when (tier) { Tier.FAST -> POS_FAST_MS; Tier.NEAR -> POS_NEAR_MS; Tier.FAR -> POS_FAR_MS }
                out += Item(s.longDist, pos, 2, Kind.POS, s.n, tier)
                out += Item(s.latDist, pos, 2, Kind.POS, s.n, tier)
                // a sign about to flip (the magnitude is small) is read with the position, otherwise slowly
                if (RoadDecode.SIGNS_NEEDED) for (sign in listOf(s.longSign, s.latSign))
                    out += if (sign in hotSigns) Item(sign, pos, 2, Kind.POS, s.n, tier) else Item(sign, SIGN_MS, 1, Kind.SIGN, s.n, tier)
                out += Item(s.conf, CONF_BRAKE_MS, 1, Kind.ATTR, s.n, tier)
                out += Item(s.brakeLight, CONF_BRAKE_MS, 1, Kind.ATTR, s.n, tier)
                for (p in listOf(s.width, s.length, s.classification, s.id)) out += Item(p, SLOT_SLOW_MS, 0, Kind.SLOW, s.n, tier)
                if (debug) for (p in listOf(s.height, s.heading, s.classConf)) out += Item(p, DEBUG_MS, 0, Kind.DEBUG, s.n, tier)
            }
            return fit(out, budgetPerSec * FILL)
        }

        /** Reads a second the [items] ask for. */
        fun demand(items: List<Item>): Double = items.sumOf { 1000.0 / it.periodMs }

        /**
         * Pure: [items] slowed down until they ask for at most [targetPerSec] reads a second, so the scheduler can keep
         * every period (instead of everything slipping unevenly, and busy-road objects dropping out). Slowed first, each
         * up to a cap: the slow attributes, debug signals, discovery and slow lane signals; then confidence, brake
         * lights, signs not about to flip and lane widths (more for the far tier); then the far tier's positions, then
         * the near tier's, then the nearest's; and finally everything but the object count, evenly.
         */
        fun fit(items: List<Item>, targetPerSec: Double): List<Item> {
            var cur = items
            fun stretch(cap: Double, pick: (Item) -> Boolean) {
                val d = demand(cur)
                if (d <= targetPerSec) return
                val group = cur.filter(pick)
                if (group.isEmpty()) return
                val dg = demand(group)
                val room = targetPerSec - (d - dg)
                val f = if (room <= 0.0) cap else minOf(cap, dg / room)
                if (f <= 1.0) return
                cur = cur.map { if (pick(it)) it.copy(periodMs = Math.ceil(it.periodMs * f).toLong()) else it }
            }
            stretch(4.0) { it.kind in setOf(Kind.SLOW, Kind.DEBUG, Kind.DISCOVERY) || (it.kind == Kind.SCENE && it.priority == 0) }
            stretch(4.0) { it.kind == Kind.ATTR || it.kind == Kind.SIGN || (it.kind == Kind.SCENE && it.priority > 0) }
            stretch(3.0) { (it.kind == Kind.ATTR || it.kind == Kind.SIGN || it.kind == Kind.SLOW) && it.tier == Tier.FAR }
            stretch(2.0) { it.kind == Kind.POS && it.tier == Tier.FAR }
            stretch(2.0) { it.kind == Kind.POS && it.tier == Tier.NEAR }
            stretch(2.0) { it.kind == Kind.POS && it.tier == Tier.FAST }
            stretch(Double.MAX_VALUE) { it.kind != Kind.CORE }
            return cur
        }

        /** Pure: each active slot's position period in a (fitted) plan. */
        fun positionPeriods(items: List<Item>): Map<Int, Long> =
            items.filter { it.kind == Kind.POS && it.prop == RoadProps.slot(it.slot).longDist }.associate { it.slot to it.periodMs }

        /**
         * Pure: the tiers of the [active] slots by distance ([absLong]: |metres| of the last valid position, unknown:
         * last): the nearest [MAX_FAST_SLOTS] FAST, the next [MAX_NEAR_SLOTS] NEAR, the rest FAR.
         */
        fun tiers(active: Set<Int>, absLong: Map<Int, Float>): Map<Int, Tier> {
            val sorted = active.sortedWith(compareBy({ absLong[it] ?: Float.MAX_VALUE }, { it }))
            return sorted.withIndex().associate { (i, s) ->
                s to when {
                    i < MAX_FAST_SLOTS -> Tier.FAST
                    i < MAX_FAST_SLOTS + MAX_NEAR_SLOTS -> Tier.NEAR
                    else -> Tier.FAR
                }
            }
        }
    }
}
