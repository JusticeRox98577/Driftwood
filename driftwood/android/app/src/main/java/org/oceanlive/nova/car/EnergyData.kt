package org.oceanlive.nova.car

import org.oceanlive.nova.icc.LiveCarData
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.LiveCatalog as C
import org.oceanlive.nova.obd.Obd
import org.oceanlive.nova.obd.ObdStatus
import org.oceanlive.nova.obd.Snapshot

internal const val REMAINING = "FISKER_BUS2_VCU_PWRBATTAVLEGY"

/** Only the bridge adapter knows property IDs. Missing fields stay null, including on reconnect. */
internal data class EnergyData(
    val soc: Double? = null, val range: Double? = null, val remaining: Double? = null,
    val capacity: Double? = null, val temperature: Double? = null, val volts: Double? = null,
    val amps: Double? = null, val aux: Double? = null, val auxSoc: Double? = null,
    val health: V12Health? = null, val minimum: Double? = null, val maximum: Double? = null,
    val spread: Double? = null, val limit: Double? = null, val added: Double? = null,
    val addedKm: Double? = null, val minutes: Double? = null, val chargingKw: Double? = null,
    val power: Double? = null, val plugged: Boolean? = null,
    val unconfirmed: Set<String> = emptySet(),
    val estimatedRange: Boolean = false,
    val cold: Double? = null, val hot: Double? = null, val coolant: Double? = null
) {
    val battery get() = listOf(soc, remaining, capacity, temperature, volts, amps, aux, auxSoc,
        health, minimum, maximum, spread).any { it != null }
    val charging get() = listOf(limit, added, addedKm, minutes, chargingKw).any { it != null }
}

internal fun energyData(read: (String) -> Double?, obd: Snapshot?, guard: V12Health?): EnergyData {
    fun value(id: String) = read(id)?.takeIf { it.isFinite() }
    fun Double?.valid(bounds: ClosedFloatingPointRange<Double>) = this?.takeIf { it in bounds }
    val percent = 0.0..100.0
    val plugged = value(C.CABLE) == 1.0
    val limit = value(C.CHARGE_LIMIT).valid(percent)
    val min = obd?.cellMin.valid(0.1..5.0)
    val max = obd?.cellMax.valid(0.1..5.0)
    val guesses = mutableSetOf<String>()
    fun measured(id: String, obdValue: Double?, bounds: ClosedFloatingPointRange<Double>): Double? =
        obdValue.valid(bounds) ?: value(id).valid(bounds)?.also {
            if (C.byProp[id]?.unconfirmed == true) guesses.add(id)
        }
    return EnergyData(
        soc = value(C.SOC_SHOWN).valid(percent) ?: value(C.SOC_USABLE).valid(percent) ?: obd?.soc.valid(percent),
        range = value(C.RANGE).valid(0.0..2000.0).takeIf { value(C.RANGE_VALID) == 1.0 },
        remaining = measured(REMAINING, null, 0.0..200.0),
        capacity = value(C.CAPACITY).valid(0.1..200.0),
        temperature = measured(C.PACK_TEMP, obd?.tempAvg, -80.0..120.0),
        volts = measured(C.PACK_V, obd?.packVolts, 0.1..1000.0),
        amps = measured(C.PACK_A, obd?.packA, -2000.0..2000.0),
        aux = measured(C.V12_VOLTS, obd?.aux12v, 0.1..20.0),
        auxSoc = value(C.V12_SOC).valid(percent),
        health = guard?.takeUnless { it == V12Health.Unknown },
        minimum = min, maximum = max,
        spread = if (min != null && max != null && max >= min) (max - min) * 1000 else null,
        limit = limit,
        added = value(C.CHARGE_ADDED).valid(0.0..300.0).takeIf { plugged },
        addedKm = value(C.RANGE_ADDED).valid(0.0..2000.0).takeIf { plugged },
        minutes = value(if (limit == 100.0) C.TIME_TO_FULL else C.TIME_TO_LIMIT)
            .valid(0.0..10080.0).takeIf { plugged && limit != null },
        chargingKw = value(C.CHARGE_KW).valid(0.0..500.0).takeIf { plugged },
        unconfirmed = guesses.toSet(),
        plugged = when (value(C.CABLE)) { 1.0 -> true; 0.0 -> false; else -> null },
        cold = obd?.tempMin.valid(-80.0..120.0),
        hot = obd?.tempMax.valid(-80.0..120.0),
        coolant = obd?.coolantIn.valid(-80.0..120.0),
        // VCU_HVBATTACTPWR and OBD use positive into the pack. The BMS field's
        // sign and scaling are unconfirmed and cannot safely drive a signed plot.
        power = value(C.CHARGE_KW).valid(-500.0..500.0) ?: obd?.powerKw.valid(-500.0..500.0)
    )
}

internal fun cachedPackKw(): Double? {
    val value = LiveCarData.latest(C.CHARGE_KW) ?: return null
    val every = C.byProp[C.CHARGE_KW]?.every ?: return null
    if (LiveCarData.ageMs(value) !in 0L..(every + 2) * LiveCarData.TICK_MS) return null
    return LiveCarData.values.value[C.CHARGE_KW]?.number
}

internal fun currentEnergy(): EnergyData {
    val now = System.currentTimeMillis()
    val obd = Obd.state.value.takeIf { it.status == ObdStatus.Live && now - it.lastUpdate in 0L..15000L }
    val guard = Battery12VGuard.state.value.takeIf { now - (it.lastAt ?: 0) in 0L..60000L }
    val resolved = LiveCarData.values.value
    fun read(id: String): Double? {
        val latest = LiveCarData.latest(id) ?: return null
        val every = C.byProp[id]?.every ?: return null
        if (LiveCarData.ageMs(latest) !in 0L..(every + 2) * LiveCarData.TICK_MS) return null
        return resolved[id]?.number
    }
    return energyData(::read, obd?.snapshot, guard?.verdict?.health)
}

// Read only for the Trips display. Keep the vehicle odometer separate from recorded trip distance.
internal fun energyOdometerKm(read: (String) -> VhalBridge.Result = { VhalBridge.read(it) }): Double? {
    val reply = read("FISKER_BUS2_BCM_TOTMILG_ODO") as? VhalBridge.Result.Ok
    return reply?.value?.toDoubleOrNull()?.takeIf { it > 0 && it < 10_000_000 }
}

/** Prefer vehicle range. An estimate in the head-unit feed must be identified as such. */
internal fun EnergyData.withSignals(signals: Map<String, Double>): EnergyData {
    val charge = soc ?: signals[CarKeys.SOC]?.takeIf { it in 0.0..100.0 }
    val vehicle = RangeCheck.validKm(range, charge)
    val fallback = RangeCheck.validKm(signals[CarKeys.RANGE_KM], charge)
    return copy(soc = charge, range = vehicle ?: fallback,
        estimatedRange = vehicle == null && fallback != null && signals[CarKeys.RANGE_ESTIMATED] == 1.0)
}
