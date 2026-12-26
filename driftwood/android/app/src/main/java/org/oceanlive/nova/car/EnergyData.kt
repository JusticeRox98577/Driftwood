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
    val power: Double? = null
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
    return EnergyData(
        soc = value(C.SOC_SHOWN).valid(percent) ?: value(C.SOC_USABLE).valid(percent) ?: obd?.soc.valid(percent),
        range = value(C.RANGE).valid(0.0..2000.0).takeIf { value(C.RANGE_VALID) == 1.0 },
        remaining = value(REMAINING).valid(0.0..200.0),
        capacity = value(C.CAPACITY).valid(0.1..200.0),
        temperature = (value(C.PACK_TEMP) ?: obd?.tempAvg).valid(-80.0..120.0),
        volts = (value(C.PACK_V) ?: obd?.packVolts).valid(0.1..1000.0),
        amps = (value(C.PACK_A) ?: obd?.packA).valid(-2000.0..2000.0),
        aux = (value(C.V12_VOLTS) ?: obd?.aux12v).valid(0.1..20.0),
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
        power = (value(C.PACK_KW) ?: obd?.powerKw).valid(-500.0..500.0)
    )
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
