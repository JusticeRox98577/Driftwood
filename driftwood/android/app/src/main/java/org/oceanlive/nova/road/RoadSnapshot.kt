package org.oceanlive.nova.road

import org.oceanlive.nova.icc.VhalProps

/**
 * What the Road view reads, and when (pure, unit-tested: RoadSnapshotTest). Replaces the old one-property-at-a-time
 * scheduler.
 *
 * Fisker's own app gets each object's fields together, as change events every 40 ms (decomp: fh20 ADASServiceImpl
 * job40Ms, toDataString), so the display always has a coherent snapshot of every slot. The old poller read one
 * property per connection at about 12 a second. One slot's distance, lateral, signs and id were then read seconds apart.
 * The ADAS reassigns slots faster than that, so fields of different objects were mixed: scattered laterals, wrong
 * speeds, duplicated ids, and "no cars" most of the time.
 *
 * Now every [SNAPSHOT_MS] each slot's core fields ([CORE]: id, class, both distances, both signs, length, width) are
 * read (one GET line each, VhalBridge.readAdasViewBatch). A slot's fields sit in one batch, so they come from one moment.
 *
 * Most of the eight slots are empty most of the time, and every connection has to wait for the one before it. So
 * ([plan]) a slot is read whole only while something is in it; of an empty one a single field is read, one that isn't 0
 * once something is there ([probe]), and the slot follows whole in the same snapshot. The slower signals that are drawn
 * ([DRAWN_SCENE], [drawnExtras]) ride along about once a second. With up to three objects a snapshot is one connection.
 *
 * Everything there is ([batches]: all of [CORE] and [EXTRAS]) is read only for the raw values, the detection details
 * and a recording. Connections a second then: [CONNECTIONS_PER_SEC].
 */
object RoadSnapshot {
    /** How often a snapshot of every slot is read (ms). */
    const val SNAPSHOT_MS = 250L
    /** One batch of [EXTRAS] follows every this many snapshots. */
    const val EXTRAS_EVERY = 2
    /** GET lines per connection (VhalBridge.ADAS_MAX_BATCH). */
    const val BATCH = org.oceanlive.nova.icc.VhalBridge.ADAS_MAX_BATCH

    /** One slot's fields read in every snapshot, in this order. */
    fun core(s: RoadProps.SlotProps): List<VhalProps.Prop> =
        listOf(s.id, s.classification, s.longDist, s.latDist, s.longSign, s.latSign, s.length, s.width)

    /** One slot's slower fields (read about once a second). */
    fun extras(s: RoadProps.SlotProps): List<VhalProps.Prop> = listOf(s.conf, s.brakeLight, s.heading, s.height, s.classConf)

    val CORE: List<VhalProps.Prop> = RoadProps.SLOTS.flatMap { core(it) }
    val EXTRAS: List<VhalProps.Prop> = RoadProps.SLOTS.flatMap { extras(it) } + RoadProps.Scene.ALL

    /** The core fields' connections: whole slots per batch, so no slot is split over two connections. */
    val CORE_BATCHES: List<List<VhalProps.Prop>> = run {
        val per = BATCH / core(RoadProps.slot(1)).size
        RoadProps.SLOTS.chunked(per).map { group -> group.flatMap { core(it) } }
    }
    val EXTRAS_BATCHES: List<List<VhalProps.Prop>> = EXTRAS.chunked(BATCH)

    /** Connections a second when everything is read. */
    val CONNECTIONS_PER_SEC: Double = (CORE_BATCHES.size + 1.0 / EXTRAS_EVERY) * 1000.0 / SNAPSHOT_MS

    /** How often each extras batch comes round (ms). */
    val EXTRAS_PERIOD_MS: Long = SNAPSHOT_MS * EXTRAS_EVERY * EXTRAS_BATCHES.size

    /** Each property's read period (ms): the sensor health strip's limits ([RoadData.periods]). */
    val PERIODS: Map<String, Long> = CORE.associate { it.name to SNAPSHOT_MS } + EXTRAS.associate { it.name to EXTRAS_PERIOD_MS }

    /** The batches to read at snapshot number [tick] (0, 1, 2 ...): the core ones, and every [EXTRAS_EVERY] one extras. */
    fun batches(tick: Long): List<List<VhalProps.Prop>> {
        if (tick % EXTRAS_EVERY != 0L) return CORE_BATCHES
        val i = ((tick / EXTRAS_EVERY) % EXTRAS_BATCHES.size).toInt()
        return CORE_BATCHES + listOf(EXTRAS_BATCHES[i])
    }

    // ---- what a drive needs ----

    /** The scene signals the picture is made of (the others are only in the raw values). */
    val DRAWN_SCENE: List<VhalProps.Prop> = with(RoadProps.Scene) {
        listOf(LEFT_LANE_TYPE, RIGHT_LANE_TYPE, LEFT_LANE_WIDTH, RIGHT_LANE_WIDTH, REAL_LANE_WIDTH, LANE_CURVATURE, ACC_GAP,
            ACC_PRIMARY_TARGET, ACC_STATE, CONSTRUCTION_TYPE, CONSTRUCTION_DIST)
    }
    /** An object's slower fields that change what is drawn (or, the confidence, whether its slot is taken for empty). */
    fun drawnExtras(s: RoadProps.SlotProps): List<VhalProps.Prop> = listOf(s.conf, s.brakeLight, s.height)
    private val DRAWN_EXTRAS: List<List<VhalProps.Prop>> = RoadProps.SLOTS.map { drawnExtras(it) }
    private val CORE_OF: List<List<VhalProps.Prop>> = RoadProps.SLOTS.map { core(it) }
    /** One slow round every this many snapshots (a second): the scene in one of them, the objects' fields two later. */
    const val SLOW_EVERY = 4
    /** A slot that read empty this many times in a row, whole, is only looked into from then on. */
    const val EMPTY_READS = 2

    /** The field an empty slot is watched by: its distance and its length in turn, as either can read 0 for a moment. */
    fun probe(s: RoadProps.SlotProps, tick: Long): VhalProps.Prop = if (tick % 2 == 0L) s.longDist else s.length

    /**
     * What to read at snapshot number [tick], one list per connection: the slots that are [taken] (index = slot - 1)
     * whole, one field of each of the others, and the slow round when it is due. No slot is split over two connections.
     */
    fun plan(tick: Long, taken: BooleanArray): List<List<VhalProps.Prop>> {
        val out = ArrayList<ArrayList<VhalProps.Prop>>(4)
        fun add(group: List<VhalProps.Prop>) {
            val room = out.firstOrNull { it.size + group.size <= BATCH } ?: ArrayList<VhalProps.Prop>(BATCH).also { out += it }
            room += group
        }
        for (i in taken.indices) if (taken[i]) add(CORE_OF[i])
        for (i in taken.indices) if (!taken[i]) add(listOf(probe(RoadProps.SLOTS[i], tick)))
        when ((tick % SLOW_EVERY).toInt()) {
            0 -> add(DRAWN_SCENE)
            2 -> for (i in taken.indices) if (taken[i]) add(DRAWN_EXTRAS[i])
        }
        return out
    }

    /** The core fields of [slots] (numbers from 1) that turned out to hold something, one list per connection. */
    fun whole(slots: List<Int>): List<List<VhalProps.Prop>> =
        slots.chunked(BATCH / CORE_OF[0].size).map { g -> g.flatMap { CORE_OF[it - 1] } }
}
