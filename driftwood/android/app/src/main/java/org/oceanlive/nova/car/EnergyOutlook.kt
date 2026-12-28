package org.oceanlive.nova.car

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*
import org.oceanlive.nova.Hub
import org.oceanlive.nova.nav.*
import org.oceanlive.nova.route.*

internal data class OutlookState(
    val chart: ArrivalOutlook? = null, val reason: String = "Start directions to see the arrival forecast.",
    val phone: Boolean = false, val destination: String? = null, val revision: Int? = null
)

internal fun compatibleRoute(routeKm: Double, phoneKm: Double): Boolean =
    routeKm.isFinite() && routeKm > 0 && phoneKm > 0 &&
        kotlin.math.abs(routeKm - phoneKm) <= maxOf(2.0, phoneKm * .35)

private fun profile(p: RouteProfile, inputs: EnergyInputs): OutlookProfile {
    val wx = inputs.condFor(p).wx
    val temperature = inputs.tempC.takeUnless { inputs.seasonalTemp }
    val segments = RouteEnergy.energySegments(p, wx ?: SegmentWeather.none(p.size)).map {
        it.copy(tempC = it.tempC ?: temperature)
    }
    return OutlookProfile(RouteEnergy.boundariesKm(p), segments, inputs.fit.params, inputs.fit.usableKwh,
        p.hasElevation, wx != null, temperature != null || wx != null)
}

/** One in-memory session. Never starts guidance, records a place or changes the active map. */
internal class EnergyOutlook(private val app: Context) {
    companion object {
        const val PREFS = "energy_navigation"
        const val PARALLEL = "coastplay_route_estimates"
        @Volatile var state = OutlookState()
            private set
    }
    private val settings = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var key: Any? = null
    private var trip = OutlookTrip()
    private var revision = -1
    private var shape: OutlookProfile? = null
    private var originKm = 0.0
    private var lookup: Deferred<OutlookProfile?>? = null
    private var attempted = false
    private var recalculating = false

    private fun resetProfile() {
        lookup?.cancel()
        lookup = null
        shape = null
        attempted = false
        originKm = 0.0
    }

    private fun reset(next: Any?) {
        resetProfile()
        trip = OutlookTrip()
        key = next
        revision = -1
        recalculating = false
        state = OutlookState()
    }

    suspend fun run() = supervisorScope {
        while (isActive) {
            try { update(this) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { state = OutlookState(reason = "Waiting for fresh route data.") }
            delay(2_000)
        }
    }

    private suspend fun parallel(scope: CoroutineScope, destination: String?, remaining: Double) {
        if (!settings.getBoolean(PARALLEL, false)) {
            if (attempted) resetProfile()
            return
        }
        if (destination.isNullOrBlank() || remaining < .2) return
        val task = lookup
        if (task != null && task.isCompleted) {
            lookup = null
            shape = task.await()
        }
        if (attempted) return
        val here = listOfNotNull(LiveMap.location.value, NavLocation.last)
            .filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos in 0L..60_000_000_000L }
            .maxByOrNull { it.elapsedRealtimeNanos } ?: return
        attempted = true
        originKm = remaining
        lookup = scope.async(Dispatchers.IO) {
            try {
                val inputs = NavEnergy.inputs(app)
                ensureActive()
                val reply = NavApi.routeReply(app, here.latitude, here.longitude, null, null,
                    query = destination, imperial = NavSession.imperial())
                val p = NavEnergy.profileOf(reply, inputs.cruiseCapKmh, inputs.speedFactor) ?: return@async null
                if (!compatibleRoute(p.totalKm, remaining)) return@async null
                ensureActive()
                profile(p, NavEnergy.forecast(app, p, inputs))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        }
    }

    private suspend fun update(scope: CoroutineScope) {
        val native = NavSession.ui.value.takeIf { it.phase == NavPhase.GUIDING }
        val phone = if (native == null) NavNotifications.coastRoute else null
        if (org.oceanlive.nova.Demo.on.value || (native == null && phone == null)) {
            if (key != null) reset(null)
            return
        }
        val next = if (phone != null) phone.destination to phone.stop else native?.destination ?: "native"
        if (key != next) reset(next)
        val busy = native?.rerouting == true || phone?.recalculating == true
        val rev = native?.routeRev
        val changed = recalculating || (rev != null && rev != revision)
        recalculating = busy
        val km = (if (phone != null) phone.remainingMeters?.toDouble() else
            native?.guidance?.remainingM ?: native?.route?.totalM)?.div(1000)?.takeIf { it.isFinite() }
        val soc = tracePercent(NavEnergy.carSoc(), org.oceanlive.nova.icc.BackgroundCar.raw(
            org.oceanlive.nova.icc.LiveCatalog.SOC_SHOWN))
        val pending = OutlookState(reason = forecastReason(true, busy, km, soc, phone != null),
            phone = phone != null, destination = phone?.destination, revision = rev)
        if (phone != null && attempted && !settings.getBoolean(PARALLEL, false)) resetProfile()
        if (busy || km == null || km <= 0 || soc == null) {
            state = pending
            if (busy) resetProfile()
            return
        }
        if (changed) resetProfile()
        if (phone != null) parallel(scope, phone.destination, km)
        if (native != null) {
            revision = native.routeRev
            if (!attempted) NavSession.outlookInputs(native)?.let { (p, input) ->
                attempted = true
                originKm = (native.route?.totalM ?: 0.0) / 1000
                shape = runCatching { profile(p, input) }.getOrNull()
            }
        }
        val fraction = if (originKm > 0) (1 - km/originKm).coerceIn(0.0, 1.0) else 0.0
        val terrain = shape
        val range = RangeCheck.validKm(Hub.signals.value[CarKeys.RANGE_KM], soc)
        val arrival = when {
            native != null -> native.energy?.destPct
            terrain != null -> (soc - terrain.percent(fraction)).coerceAtMost(100.0)
            else -> phone?.arrivalPercent(soc, range)
        }
        val source = when {
            native != null -> "Driftwood navigation"
            terrain != null -> "Approximate Driftwood route"
            lookup != null -> "Distance estimate · Finding a matching route"
            attempted -> "Vehicle range estimate · No matching Driftwood route"
            settings.getBoolean(PARALLEL, false) && phone?.destination.isNullOrBlank() -> "Vehicle range estimate · No destination name from CoastPlay"
            settings.getBoolean(PARALLEL, false) -> "Vehicle range estimate · Waiting for GPS"
            else -> "Distance estimate from CoastPlay and vehicle range"
        }
        val option = native?.options?.getOrNull(native.selected)?.takeIf { it.route === native.route }
        val chart = trip.update(km, soc, arrival, source, terrain, fraction, option?.arrivalPct,
            native?.stops.orEmpty(), native?.guidance?.alongM ?: 0.0, phone?.stop == true, changed)
        state = pending.copy(chart = chart)
    }
}
