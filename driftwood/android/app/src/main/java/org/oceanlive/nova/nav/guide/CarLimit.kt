package org.oceanlive.nova.nav.guide

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.oceanlive.nova.icc.BackgroundCar
import kotlin.math.roundToInt

/**
 * The speed limit as the car itself knows it, from its camera and its own map: for the badge on Navigate, also without a
 * route. A picture only: no sound, no warning, and nothing is ever sent to the car. The rules are pure (CarLimitTest).
 *
 * What the numbers mean is known from other cars of this kind, not yet seen through the head unit: a state, a unit or a
 * number that isn't in the list shows nothing.
 */
object CarLimit {
    /** Whether it was compared with the signs on the road (docs/vhal-confirmed.md); until then the badge says so (OwnerPreview.tellsGuess). */
    const val CONFIRMED = false

    const val LIMIT = "FISKER_BUS2_ADAS_TSRSPEEDLIMIT"
    const val UNIT = "FISKER_BUS2_ADAS_SPEEDLIMITUNIT"
    const val STATE = "FISKER_BUS2_ADAS_TSRSTS"
    val NAMES = listOf(LIMIT, UNIT, STATE)

    const val EVERY_MS = 2_000L
    /** Older than this it may be the last road's. */
    const val FRESH_MS = 5_000L
    private val RANGE = 5..160
    /** The car knows a limit: from camera and map, the camera, or the map. (1 is off, 5 an error.) */
    private val KNOWN = 2..4

    data class Limit(val value: Int, val mph: Boolean)

    /** Pure: the car's answer as a limit, or null: nothing to show. */
    fun of(limit: String?, unit: String?, state: String?): Limit? {
        fun code(s: String?) = s?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it == Math.floor(it) && kotlin.math.abs(it) < 1e6 }?.toInt()
        if (code(state) !in KNOWN) return null
        val v = code(limit)?.takeIf { it in RANGE } ?: return null
        return when (code(unit)) { 0 -> Limit(v, false); 1 -> Limit(v, true); else -> null }
    }

    /** Pure: the badge's number in the driver's unit: as the sign has it, else to the nearest five. */
    fun text(l: Limit, imperial: Boolean): String = if (l.mph == imperial) "${l.value}"
        else "${((if (imperial) l.value / KM_PER_MI else l.value * KM_PER_MI) / 5).roundToInt() * 5}"
    private const val KM_PER_MI = 1.609344

    /** Pure: what the badge shows: the car's own limit while it is fresh, else the route's ([map]), else nothing. */
    fun shown(car: Limit?, map: String?, imperial: Boolean): String? = car?.let { text(it, imperial) } ?: map

    // ---- read along while the map is in front ----

    private val _now = MutableStateFlow<Limit?>(null)
    /** The car's limit now; null: none, or too old ([trim]). */
    val now: StateFlow<Limit?> = _now.asStateFlow()
    @Volatile private var readAt = 0L

    /** Takes away a limit that is too old; [t]: the same clock as [got]'s. */
    fun trim(t: Long) { if (t - readAt !in 0..FRESH_MS) _now.value = null }
    internal fun got(answers: Map<String, String>, t: Long) {
        // nothing answered: what was read stays until it is too old
        if (answers.isEmpty()) { trim(t); return }
        readAt = t
        _now.value = of(answers[LIMIT], answers[UNIT], answers[STATE])
    }

    /** Reads it every 2 s while the car is driven, until the handle is closed. */
    fun subscribe(): AutoCloseable {
        val clock = { android.os.SystemClock.elapsedRealtime() }
        val h = BackgroundCar.also(NAMES, { doing, _ -> trim(clock()); if (doing == BackgroundCar.Doing.DRIVING) EVERY_MS else null }) { got(it, clock()) }
        return AutoCloseable { h.close(); _now.value = null }
    }
}
