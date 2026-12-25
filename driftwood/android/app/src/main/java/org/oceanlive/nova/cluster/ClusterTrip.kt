package org.oceanlive.nova.cluster

import org.oceanlive.nova.nav.Maneuver
import org.oceanlive.nova.nav.NavPhase
import org.oceanlive.nova.nav.NavUi
import org.oceanlive.nova.nav.Turn
import org.oceanlive.nova.nav.energy.ReserveLevel
import org.oceanlive.nova.nav.guide.NavFormat
import org.oceanlive.nova.ui.StockTurn
import kotlin.math.roundToInt

/** The way ahead as the driver display shows it: Driftwood's own trip, or the next turn of Google Maps or Waze. */
data class ClusterTrip(
    val turn: Turn,
    /** Null: not known, or too old to be true. */
    val distance: String?,
    val street: String,
    /** The speed limit in the driver's units; null: not known. */
    val limit: String? = null,
    /** The arrival's clock time in ms, with the charging still to come; null: not known. */
    val arrivalMs: Long? = null,
    val left: String? = null,
    val far: String? = null,
    /** Battery percent on arrival, at [stop] or at the destination. */
    val arrivalPct: Int? = null,
    val stop: String? = null,
    /** The battery on arrival is under the driver's reserve. */
    val low: Boolean = false,
    /** No position now: the next turn may be behind the car already, so none is shown. */
    val lost: Boolean = false,
    /** The other app this turn comes from, where it gives no street. */
    val app: String? = null,
) {
    /** The street, or whose turn it is where that isn't known. */
    val where: String get() = street.ifBlank { app?.let { "From $it" }.orEmpty() }

    companion object {
        /** The car moves and the position hasn't changed for this long: what was worked out from it is over. */
        const val OLD_MS = 6_000L

        /** A trip whose position is gone: no arrow, no distance, only that. */
        val LOST = ClusterTrip(Turn.STRAIGHT, null, "No position now", lost = true)

        /**
         * Pure. [other]: the turn another app gives (nav/NavGuidance.kt), used only while Driftwood itself doesn't guide.
         * [old]: Driftwood's last position is older than [OLD_MS] while the car moves.
         */
        fun of(ui: NavUi, other: Maneuver?, units: Units, nowMs: Long, old: Boolean = false): ClusterTrip? {
            val imperial = units == Units.MI
            val next = StockTurn.next(ui, imperial)
                ?: return other?.let { ClusterTrip(it.turn, it.distance, it.street, app = it.app.takeIf { _ -> it.street.isBlank() }) }
            if (ui.phase == NavPhase.ARRIVED) return ClusterTrip(Turn.ARRIVE, null, next.street)
            val g = ui.guidance
            if (old || g == null) return LOST
            val leftS = g.remainingS + ui.chargeMinLeft * 60
            val e = ui.energy
            return ClusterTrip(
                next.turn, next.distance, next.street,
                limit = NavFormat.speedLimit(g.speedLimit?.kmh, imperial),
                arrivalMs = nowMs + (leftS * 1000).toLong(), left = NavFormat.duration(leftS), far = NavFormat.distance(g.remainingM, imperial),
                arrivalPct = e?.arrivalPct?.roundToInt()?.coerceAtLeast(0), stop = e?.stopName, low = e != null && e.level != ReserveLevel.OK,
            )
        }
    }
}

/** The one line with what matters now, for the Calm layout and for a small rectangle. Pure. */
sealed interface Matter {
    data class Turn(val trip: ClusterTrip) : Matter
    data class Words(val text: String) : Matter
    data object Nothing : Matter

    companion object {
        /**
         * The next turn goes first, then charging, the car's own cruise control, the song, and in Park the car's kilometres.
         * [turn] and [power] false: they have a place of their own in this layout; [song]: "Title · Artist", null where it has one.
         */
        fun of(v: ClusterView, trip: ClusterTrip?, song: String?, turn: Boolean = true, power: Boolean = true): Matter {
            if (turn && trip != null) return Turn(trip)
            if (v.charging && power) return Words(v.driveKw?.let { -it }?.takeIf { it > 0 }?.let { "Charging with ${it.roundToInt()} kW" } ?: "Charging")
            v.cruise?.let { return Words(it.text(v.units)) }
            if (!song.isNullOrBlank()) return Words(song)
            if (v.mode == ClusterMode.PARK) v.odometerKm?.let { return Words("%,d %s driven".format(java.util.Locale.US, v.units.distance(it).toInt(), v.units.distance)) }
            return Nothing
        }
    }
}
