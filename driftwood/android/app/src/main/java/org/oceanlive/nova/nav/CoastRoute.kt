package org.oceanlive.nova.nav

/** A single CoastPlay v1 notification. Missing fields must never carry over from a prior route. */
internal data class CoastRoute(
    val destination: String?,
    val currentRoad: String?,
    val remainingMeters: Long?,
    val remainingSeconds: Long?,
    val stop: Boolean,
    val recalculating: Boolean,
    val postedAtMs: Long? = null,
) {
    fun etaMs(): Long? {
        val at = postedAtMs?.takeIf { it > 0 } ?: return null
        val seconds = remainingSeconds?.takeIf { it in 0..(Long.MAX_VALUE - at) / 1000 } ?: return null
        return if (recalculating) null else at + seconds * 1000
    }

    /** Linear estimate using Energy's learned range or the vehicle's validated range. */
    fun arrivalPercent(soc: Double?, rangeKm: Double?): Double? {
        if (recalculating || soc == null || soc !in 0.0..100.0 || rangeKm == null ||
            !rangeKm.isFinite() || rangeKm <= 0 || remainingMeters == null) return null
        return soc * (1 - remainingMeters / 1000.0 / rangeKm)
    }

    companion object {
        const val PACKAGE = "com.coastplay"
        private const val PREFIX = "com.coastplay.route."

        fun read(category: String?, extra: (String) -> Any?): CoastRoute? {
            if (category != "navigation" || extra(PREFIX + "version") != 1) return null
            val state = extra(PREFIX + "state")
            if (state != "active" && state != "recalculating") return null
            fun text(key: String) = (extra(PREFIX + key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
            fun amount(key: String) = (extra(PREFIX + key) as? Long)?.takeIf { it >= 0 }
            return CoastRoute(
                text("destination"), text("current_road"), amount("remaining_m"), amount("remaining_s"),
                text("arrival_kind") == "stop", state == "recalculating",
            )
        }
    }
}
