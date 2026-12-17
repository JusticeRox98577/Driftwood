package org.oceanlive.nova.obd

import android.Manifest
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.RangeCheck
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Why
import kotlin.math.roundToInt

/** The Ocean's battery, for the range estimate (Ocean Live's CarModel). */
enum class Battery(val id: String, val label: String, val usableKwh: Double) {
    BIG("big", "Ocean One, Extreme or Ultra", 106.5),
    SPORT("sport", "Ocean Sport", 75.0);

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: BIG
    }
}

/**
 * Turns OBD readings into what the screens read from Hub: the signal names in car/Signals.kt CarKeys, and a
 * NovaState carrying only the 12 V (there is no supervisor, gear or ignition on this path). Pure, so tested.
 *
 * What the Ocean's OBD port gives Nova (the DIDs Ocean Live reads): battery %, pack temperature, power, 12 V
 * and the odometer. Range is an estimate, as in Ocean Live: battery % x usable kWh / 210 Wh per km (Ocean
 * Live's default consumption). Not available this way: tire pressures, locks, gear, outside temperature, so
 * the screens leave those out rather than guess.
 */
object ObdMapping {
    /** Ocean Live's Format.DEFAULT_WH_PER_KM: consumption used for the range until it learns the driver's. */
    const val DEFAULT_WH_PER_KM = 210.0

    fun rangeKm(soc: Double?, battery: Battery): Double? =
        soc?.let { it / 100 * battery.usableKwh * 1000 / DEFAULT_WH_PER_KM }

    fun signals(s: Snapshot, mode: Mode, battery: Battery): Map<String, Double> = buildMap {
        s.soc?.let { put(CarKeys.SOC, it) }
        RangeCheck.validKm(rangeKm(s.soc, battery), s.soc, usableKwh = battery.usableKwh)?.let { put(CarKeys.RANGE_KM, it); put(CarKeys.RANGE_ESTIMATED, 1.0) }
        s.tempAvg?.let { put(CarKeys.HV_TEMP, it) }
        s.powerKw?.let { put(CarKeys.POWER_KW, it) }
        s.odometerKm?.let { put(CarKeys.ODOMETER_KM, it) }
        if (s.soc != null || s.powerKw != null) put(CarKeys.CHARGING, if (mode == Mode.Charging) 1.0 else 0.0)
        put(CarKeys.DRIVE_STATE, when (mode) { Mode.Parked -> 0.0; Mode.Driving -> 1.0; Mode.Charging -> 2.0 })
    }

    /** linkUp means "reading the car now". The 12 V goes where the screens show the supervisor's. */
    fun novaState(live: Boolean, s: Snapshot): NovaState = NovaState(
        linkUp = live,
        status = s.aux12v?.let { Status(PowerState.RUN, false, Why.NONE, (it * 1000).roundToInt(), 0) },
        vehicle = null,
    )

    /** Runtime permissions the adapter needs on this Android version (Ocean Live's bluetoothPermissions, minus notifications). */
    fun permissions(sdk: Int): List<String> =
        if (sdk >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
}
