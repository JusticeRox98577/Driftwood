package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.route.RoutePrefs

/** Pure: the choices offered in Settings, Route planner (RoutePrefs clamps whatever is stored). */
object RouteSettingsText {
    val RESERVE = listOf(5, 10, 15, 20, 25, 30)
    val STOP_MIN = listOf(5, 10, 15, 20)
    val MIN_KW = listOf(50, 100, 150)
    /** How cautious, as RoutePrefs.cautiousZ: plan for the mean, a bit more, or a lot more consumption. */
    val CAUTION = listOf("Average" to 0f, "Careful" to 0.5f, "Very careful" to 1f)
    const val ABOUT = "Driftwood learns this car's consumption from your own drives (speed, temperature, wind, hills) and " +
        "predicts the charge you'll arrive with. The route, elevation and weather come from OpenStreetMap services and " +
        "Open-Meteo; the plan is made on the car."
}

/**
 * Settings, Route planner: arrival reserve, the charge to reach each stop with, the slowest charger to plan with,
 * how cautious, and the units (shared with the rest of Nova). Prefs are read off the main thread.
 */
@Composable
fun RoutePlannerSettings() {
    val context = LocalContext.current
    val settings by ClusterConfig.settings.collectAsState()
    // a picture test draws the choices as they are before the saved ones are read
    val preview = androidx.compose.ui.platform.LocalInspectionMode.current
    var loaded by remember { mutableStateOf(preview) }
    var reserve by remember { mutableStateOf(15) }
    var stopMin by remember { mutableStateOf(10) }
    var minKw by remember { mutableStateOf(50) }
    var z by remember { mutableStateOf(0.5f) }
    // again when another driver's profile was put in place (profile/Profiles.kt)
    val applied = org.oceanlive.nova.profile.Profiles.state.collectAsState().value.applied
    LaunchedEffect(applied) {
        withContext(Dispatchers.IO) {
            val p = RoutePrefs(context)
            reserve = p.reservePct; stopMin = p.stopMinPct; minKw = p.minChargerKw; z = p.cautiousZ
        }
        loaded = true
    }
    fun save(block: (RoutePrefs) -> Unit) = Thread { block(RoutePrefs(context)) }.start()

    Column(Modifier.fillMaxWidth()) {
        SettingNote(RouteSettingsText.ABOUT, line = "Plans with what your car really uses")
        if (!loaded) return@Column
        OnFirst(StockFirst.RESERVE) { Choice("Arrive with at least", RouteSettingsText.RESERVE.map { "$it%" to it }, reserve) { reserve = it; save { p -> p.reservePct = it } } }
        OnFirst(StockFirst.STOPS) { Choice("Reach each charging stop with", RouteSettingsText.STOP_MIN.map { "$it%" to it }, stopMin) { stopMin = it; save { p -> p.stopMinPct = it } } }
        OnFirst(StockFirst.MIN_KW) { Choice("Chargers to plan with", RouteSettingsText.MIN_KW.map { "$it kW+" to it }, minKw) { minKw = it; save { p -> p.minChargerKw = it } } }
        Choice("Plan for consumption", RouteSettingsText.CAUTION, RouteSettingsText.CAUTION.minByOrNull { kotlin.math.abs(it.second - z) }!!.second) {
            z = it; save { p -> p.cautiousZ = it }
        }
        OnFirst(StockFirst.UNITS) { Choice("Units", listOf("Miles" to Units.MI, "Kilometres" to Units.KM), settings.units) { ClusterConfig.setUnits(context, it) } }
    }
}

@Composable
private fun <T> Choice(title: String, options: List<Pair<String, T>>, selected: T, onPick: (T) -> Unit) =
    SettingPick(title, options.map { it.first }, options.indexOfFirst { it.second == selected }, Modifier.padding(top = 14.dp), 18.sp, modifier = Modifier.padding(top = 6.dp)) { onPick(options[it].second) }
