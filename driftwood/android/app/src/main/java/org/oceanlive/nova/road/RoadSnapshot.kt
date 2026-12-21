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
 * Now every [SNAPSHOT_MS] all eight slots' core fields ([CORE]: id, class, both distances, both signs, length, width)
 * are read on [CORE_BATCHES] connections (one GET line each, VhalBridge.readAdasViewBatch). Each slot's fields sit in
 * one batch, so they come from one moment. Every other tick one batch of the slower signals follows ([EXTRAS]: the
 * slots' confidence, brake lights, heading, height and class confidence, and the scene's lanes and cruise signals),
 * in turn, so each of those is read about once a second.
 * Connections a second: [CONNECTIONS_PER_SEC], within the Road view's old share of the bridge (about 12 of the app's
 * ~20).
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

    /** Connections a second this plan makes. */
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
}
