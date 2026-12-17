package org.oceanlive.nova.route

import android.content.Context

/**
 * The contract between the copilot's plan_route tool (copilot/CopilotCarAndroid.kt) and the route planner.
 * The planner's `object RoutePlanner` implements it; the copilot finds that object at run time, so either side
 * builds without the other. Kept minimal on purpose: the planner owns everything else in this package.
 */
interface RoutePlannerApi {
    /** Plans from the car's position to [destination] (free text, geocoded by the planner). Runs off the main thread. */
    suspend fun plan(context: Context, destination: String): RoutePlan

    /** The same, assuming the trip starts at [startSocPct] (null: the charge now), for "if I leave tomorrow at 80%". */
    suspend fun plan(context: Context, destination: String, startSocPct: Double?): RoutePlan = plan(context, destination)

    /**
     * The same, arriving with at least [reservePct] (null: the reserve setting; never below it), and answering within
     * [budgetMs] (null: no limit) with whatever charger data arrived by then (the plan's note says when it is partial).
     * Runs quietly: the Route screen's own plan and recents are left alone.
     */
    suspend fun plan(context: Context, destination: String, startSocPct: Double?, reservePct: Double?, budgetMs: Long?): RoutePlan =
        plan(context, destination, startSocPct)

    /** The same to a place the copilot already resolved and the driver confirmed (no second search). */
    suspend fun planPlace(context: Context, dest: Place, startSocPct: Double?, reservePct: Double?, budgetMs: Long?): RoutePlan =
        plan(context, String.format(java.util.Locale.US, "%.6f, %.6f", dest.lat, dest.lon), startSocPct, reservePct, budgetMs)
}

/** A plan, as the copilot reads it. Positions stay on the car (the copilot never sends them to the server). */
data class RoutePlan(
    /** The destination as the planner resolved it ("Chicago, Illinois"). */
    val destination: String,
    val distanceKm: Double,
    /** Driving time without charging stops. */
    val driveMinutes: Int,
    /** Predicted battery % on arrival (after the planned stops). */
    val arrivalSocPct: Double,
    /** False when the destination can't be reached even with stops (a gap with no charger). */
    val feasible: Boolean = true,
    val stops: List<RoutePlanStop> = emptyList(),
    /** "high" | "medium" | "low": how well the consumption model knows this car. */
    val confidence: String? = null,
    /** One line for the driver (weather, wind, the reason a plan is not feasible). */
    val note: String? = null,
)

data class RoutePlanStop(
    val name: String,
    val lat: Double,
    val lon: Double,
    val kmFromStart: Double,
    val arriveSocPct: Double,
    val departSocPct: Double,
    val chargeMinutes: Int,
    val maxKw: Double? = null,
)
