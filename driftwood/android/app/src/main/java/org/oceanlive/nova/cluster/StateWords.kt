package org.oceanlive.nova.cluster

import org.oceanlive.nova.icc.Cruise
import org.oceanlive.nova.link.Gear
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The quiet words between gear and battery on the flat display: driving, the car's cruise control or the power now; else the
 * car's state. The place is 208 wide (cluster/ClusterLayouts.kt), so all of them are short: the tests measure every one that can
 * come. Pure.
 */
object StateWords {
    fun of(v: ClusterView, demo: Boolean, charging: Boolean): String {
        val driving = v.ready && v.gear != null && v.mode != ClusterMode.PARK && v.mode != ClusterMode.CHARGING
        val says = when {
            charging -> "Charging"
            driving -> v.cruise?.takeIf { !demo }?.let { cruise(it, v.units) } ?: v.driveKw?.let(::power).orEmpty()
            demo -> if (v.ready && v.gear == Gear.P) "parked" else ""
            v.gear == null && v.stateText == WAITING -> "Waiting"
            else -> v.stateText
        }
        return listOf(if (demo) "Demo" else "", says).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    /** The unit is under the speed already; "ready" needs its room. */
    private fun cruise(c: CruiseView, u: Units): String = when (c.status) {
        Cruise.Status.ACTIVE -> c.setSpeed?.let { "Cruise $it ${u.speed}" } ?: c.status.label
        Cruise.Status.STANDBY -> c.setSpeed?.let { "Cruise ready $it" } ?: c.status.label
        else -> c.status.label
    }

    private fun power(kw: Double) = (if (kw < -.5) "−" else "") + "${abs(kw).roundToInt()} kW"

    const val WAITING = "Waiting for the car"
}
