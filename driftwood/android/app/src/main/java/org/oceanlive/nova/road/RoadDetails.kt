package org.oceanlive.nova.road

import java.util.Locale

/**
 * The words of the owner's "Detection details" overlay (pure, unit-tested: RoadDetailsTest): for each of the eight
 * object slots, the raw values of the latest snapshot and why the object is drawn or not, from the poller
 * ([RoadDecode.Decoded]) through the smoother ([RoadSmoother.TrackDebug]). Display only, from what the Road view
 * already reads; it reads nothing itself.
 */
object RoadDetails {
    /** One slot's line: [values] as read, [verdict] in words, [shown]: drawn on the road now. */
    data class Row(val slot: Int, val values: String, val verdict: String, val shown: Boolean)

    const val NOT_READ = "not read yet"
    const val SHOWN = "shown"

    /** The overlay's lines for every slot, 1..8. */
    fun rows(raw: Map<String, RawSample>, decoded: Map<Int, RoadDecode.Decoded>, tracks: List<RoadSmoother.TrackDebug>,
             nowMs: Long): List<Row> = RoadProps.SLOTS.map { s ->
        val t = tracks.firstOrNull { it.slot == s.n }
        val (verdict, shown) = verdict(decoded[s.n], t)
        Row(s.n, values(s, raw, nowMs), verdict, shown)
    }

    /** The slot's raw core values: "id 8 cls 0 long 26.0/0 lat 3.4/1 len 4.4 w 1.0 conf 1 · 120 ms" ("?" not read, "!" error). */
    fun values(s: RoadProps.SlotProps, raw: Map<String, RawSample>, nowMs: Long): String {
        fun v(p: org.oceanlive.nova.icc.VhalProps.Prop): String {
            val x = raw[p.name] ?: return "?"
            return x.raw?.let { compact(it) } ?: "!"
        }
        val age = raw[s.longDist.name]?.let { RoadDetailsFmt.age((nowMs - it.atMs).coerceAtLeast(0L)) } ?: "-"
        return "id ${v(s.id)} cls ${v(s.classification)} long ${v(s.longDist)}/${v(s.longSign)} lat ${v(s.latDist)}/${v(s.latSign)}" +
            " len ${v(s.length)} w ${v(s.width)} conf ${v(s.conf)} \u00b7 $age"
    }

    /** Why the slot is (not) drawn, and whether it is. */
    fun verdict(d: RoadDecode.Decoded?, t: RoadSmoother.TrackDebug?): Pair<String, Boolean> {
        d ?: return NOT_READ to false
        val o = d.obj
        if (o == null) {
            val r = d.reason ?: return NOT_READ to false
            return when {
                r == RoadDecode.POSITION_BETWEEN_UPDATES ->
                    (if (t != null && t.confirmed && !t.clutter) "held: position reads 0 between updates" else "dropped: $r") to
                        (t != null && t.confirmed && !t.clutter)
                r.startsWith(RoadDecode.EMPTY_PREFIX) -> r to false
                r.startsWith("no ") -> "not read yet ($r)" to false
                else -> "dropped: $r" to false
            }
        }
        val where = "${f(o.longM)} m ${if (o.longM >= 0f) "ahead" else "behind"}, ${f(kotlin.math.abs(o.latM))} m " +
            if (o.latM >= 0f) "left" else "right"
        val note = d.note?.let { " ($it)" } ?: ""
        return when {
            t == null -> "decoded $where, track starting$note" to false
            !t.confirmed -> "new $where: confirming$note" to false
            t.clutter -> "hidden: standing beside the road ($where)$note" to false
            else -> "$SHOWN: ${t.cls.name.lowercase()} $where, lane ${t.lane ?: "-"}$note" to true
        }
    }

    /** The overlay's first line: the scene's status, how many drawn of how many decoded, and the read rate. */
    fun summary(scene: RoadScene, rows: List<Row>, decodedCount: Int): String =
        "${scene.status.name.lowercase()} \u00b7 shown ${rows.count { it.shown }} of $decodedCount decoded \u00b7 " +
            "snapshot every ${RoadSnapshot.SNAPSHOT_MS} ms \u00b7 ${"%.1f".format(Locale.ROOT, scene.readsPerSec)} conn/s"

    /** A raw value made short: "26.000000" -> "26.0", "1" stays. */
    fun compact(v: String): String {
        val x = v.trim()
        val d = x.toDoubleOrNull() ?: return x.take(8)
        if (!x.contains('.') && !x.contains('e', ignoreCase = true)) return x
        return "%.1f".format(Locale.ROOT, d)
    }

    private fun f(v: Float) = "%.1f".format(Locale.ROOT, v)
}

/** Small formatting shared with the overlay (no Android). */
internal object RoadDetailsFmt {
    fun age(ms: Long): String = if (ms < 1000) "$ms ms" else "%.1f s".format(Locale.ROOT, ms / 1000.0)
}
