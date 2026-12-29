package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.nav.GoKind
import org.oceanlive.nova.nav.GoWays
import org.oceanlive.nova.nav.LiveMap
import org.oceanlive.nova.nav.NavPlace
import org.oceanlive.nova.nav.NavPlaces
import org.oceanlive.nova.nav.NavSession
import org.oceanlive.nova.nav.guide.NavFormat

/**
 * Home and Work: a tap on one and the way there starts, with its arrival time and battery. One that isn't saved yet is
 * saved here, in Park, as the place where the car stands. They are the trip planner's favourites of that name, so saying
 * "take me home" finds the same ones (voice/VoiceActions.kt).
 */
internal data class HomeWork(val home: NavPlaces.Found? = null, val work: NavPlaces.Found? = null, val parked: Boolean = false) {
    /** One pill: [found] null: a tap saves this place as [name]. */
    data class Pill(val name: String, val found: NavPlaces.Found?) {
        val text: String get() = if (found != null) name else Lang.t("Save as ${Lang.t(name)}")
    }

    private val both = listOf(Pill(NavPlaces.HOME, home), Pill(NavPlaces.WORK, work))

    /** Pure: the pills: the saved ones, and in Park one for each that isn't. */
    val pills: List<Pill> get() = both.filter { it.found != null || parked }

    /** Pure: those a tap would save. */
    val unsaved: List<Pill> get() = if (parked) both.filter { it.found == null } else emptyList()

    /** Pure: the line over the pills. [signedOut]: Driftwood's own directions need the sign-in first, and no maps app is there. */
    fun line(imperial: Boolean, signedOut: Boolean = false): String {
        val away = both.mapNotNull { p -> p.found?.km?.let { "${Lang.t(p.name)} ${NavFormat.distance(it * 1000, imperial)} ${Lang.t("away")}" } }
        return when {
            signedOut -> Lang.t(if (unsaved.isEmpty()) "Going there needs the Ocean Live sign-in" else "Save this place. Going needs the sign-in")
            away.isNotEmpty() -> away.joinToString(", ")
            home != null || work != null -> Lang.t("One tap, and the way there starts")
            parked -> Lang.t("Save this place, then go with one tap")
            else -> Lang.t("Park there once and save them here")
        }
    }

    companion object {
        /** Pure: found by their names among the [saved] places, with the car at [here]. */
        fun of(saved: List<NavPlace>, here: LatLon?, parked: Boolean) =
            HomeWork(NavPlaces.named(saved, NavPlaces.HOME, here), NavPlaces.named(saved, NavPlaces.WORK, here), parked)
    }
}

/** The picture tests' saved places. */
internal var homeWorkForPreview: HomeWork? = null

/** Home and Work as they are saved now, read off the main thread; again after one was [saved] and for another driver. */
@Composable
private fun rememberHomeWork(saved: Int): HomeWork? {
    if (LocalInspectionMode.current) return homeWorkForPreview
    val context = LocalContext.current
    val driver = org.oceanlive.nova.profile.Profiles.state.collectAsState().value.applied
    val parked = Driving.parked(Hub.state.collectAsState().value.vehicle)
    val here by LiveMap.location.collectAsState()
    val places by produceState<List<NavPlace>?>(null, saved, driver) {
        value = withContext(Dispatchers.IO) { runCatching { NavPlaces.favourites(context) }.getOrDefault(emptyList()) }
    }
    return places?.let { p -> HomeWork.of(p, here?.let { LatLon(it.latitude, it.longitude) }, parked) }
}

/** What a tap on a pill does: the way there, or this place is saved under its name ([saved]: then the pills are read again). */
@Composable
private fun rememberPick(ways: GoWays, saved: () -> Unit): (HomeWork.Pill) -> Unit {
    val context = LocalContext.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val goTo = rememberGoTo(byItself = true)
    return { p ->
        val f = p.found
        if (f != null) ways.buttons().firstOrNull()?.let { goTo(it.kind, f.place.name, f.place.lat, f.place.lon) }
        else scope.launch {
            val done = withContext(Dispatchers.IO) { NavPlaces.saveHere(context, p.name, Driving.parked(Hub.state.value.vehicle)) }
            if (done is NavPlaces.Saved.Done) saved()
            toast(done.words)
        }
    }
}

/**
 * The first row of Home's "More" on the Stock look: the pills beside the words where there is room, so that the page still
 * fits its card. Left out where nothing here leads to a place.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StockHomeWork() {
    var rev by remember { mutableIntStateOf(0) }
    val state = rememberHomeWork(rev) ?: return
    val ways = rememberGoWays()
    if (ways.buttons().isEmpty()) return
    val pick = rememberPick(ways) { rev++ }
    val pills: (@Composable () -> Unit)? = if (state.pills.isEmpty()) null else ({
        FlowRow(horizontalArrangement = Arrangement.spacedBy(15.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (p in state.pills) StockButton(p.text, filled = p.found != null) { pick(p) }
        }
    })
    val line = state.line(NavSession.imperial(), signedOut = ways.buttons().first().kind == GoKind.SIGN_IN)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 800.dp) StockOption("Home and Work", line, control = pills)
        else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(30.dp)) {
            StockOption("Home and Work", line, Modifier.weight(1f))
            Box(Modifier.weight(1f)) { pills?.invoke() }
        }
    }
}

/** The other looks, on Navigate in Park: what isn't saved yet of the two, with [button] for each. The saved ones stand among the favourites there. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SaveHomeWork(onSaved: () -> Unit, button: @Composable (String, () -> Unit) -> Unit) {
    var rev by remember { mutableIntStateOf(0) }
    val state = rememberHomeWork(rev) ?: return
    val pick = rememberPick(GoWays()) { rev++; onSaved() }      // only saves here
    if (state.unsaved.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (p in state.unsaved) button(Lang.t("Save this place as ${Lang.t(p.name)}")) { pick(p) }
    }
}
