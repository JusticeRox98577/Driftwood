// Ported from Fisker-Ocean-Apps: android/app/src/main/java/com/justicemw/oceanlive/car/Model.kt (at 3a41b91).
// Keep the two in sync. Changes here: package; Mode, Snapshot and Tracker only (Tracker without the charge
// curve samples, with the VCU's speed as a second sign of moving, and timed by a clock a time sync can't move),
// since Nova uses the Tracker for the sleep rules and the charging flag, not for history.
package org.oceanlive.nova.obd

enum class Mode { Parked, Driving, Charging }

/** Latest readings. Pack current and power are positive when energy flows into the pack. */
data class Snapshot(
    val soc: Double? = null,
    val packV: Double? = null,
    val packA: Double? = null,
    val tempAvg: Double? = null,
    val tempMax: Double? = null,
    val tempMin: Double? = null,
    val coolantIn: Double? = null,
    val coolantOut: Double? = null,
    val cellMax: Double? = null,
    val cellMin: Double? = null,
    val cellAvg: Double? = null,
    val isolation: Double? = null,
    val aux12v: Double? = null,
    val odometerKm: Double? = null,
    // From published research (Pids.kt says which are confirmed and which likely but unconfirmed).
    val packVIso: Double? = null,
    val socMaxCell: Double? = null,
    val socMinCell: Double? = null,
    val socAvgCell: Double? = null,
    val dischargeLimitA: Double? = null,
    val chargeLimitA: Double? = null,
    val balanceTempMax: Double? = null,
    val chipTempMax: Double? = null,
    val isolationNeg: Double? = null,
    val speedKmh: Double? = null,
    val time: Long = 0,
) {
    val powerKw: Double? get() { val v = packVolts; return if (v != null && packA != null) v * packA / 1000 else null }
    /** Pack voltage: 2003, else 2107. */
    val packVolts: Double? get() = packV ?: packVIso
    /** Discharge / charge power limits at the present pack voltage, kW. */
    val dischargeLimitKw: Double? get() { val v = packVolts; return if (dischargeLimitA != null && v != null) dischargeLimitA * v / 1000 else null }
    val chargeLimitKw: Double? get() { val v = packVolts; return if (chargeLimitA != null && v != null) chargeLimitA * v / 1000 else null }
    val cellSpread: Double? get() = if (cellMax != null && cellMin != null) cellMax - cellMin else null

    fun withValue(key: String, value: Double?): Snapshot = when (key) {
        "soc" -> copy(soc = value)
        "packV" -> copy(packV = value)
        "packA" -> copy(packA = value)
        "tempAvg" -> copy(tempAvg = value)
        "tempMax" -> copy(tempMax = value)
        "tempMin" -> copy(tempMin = value)
        "coolantIn" -> copy(coolantIn = value)
        "coolantOut" -> copy(coolantOut = value)
        "cellMax" -> copy(cellMax = value?.div(1000))      // the battery says millivolts (Pids), a page shows volts
        "cellMin" -> copy(cellMin = value?.div(1000))
        "cellAvg" -> copy(cellAvg = value?.div(1000))
        "isolation" -> copy(isolation = value)
        "aux12v" -> copy(aux12v = value)
        "odometer" -> copy(odometerKm = value)
        "packVIso" -> copy(packVIso = value)
        "socMaxCell" -> copy(socMaxCell = value)
        "socMinCell" -> copy(socMinCell = value)
        "socAvgCell" -> copy(socAvgCell = value)
        "dischargeLimitA" -> copy(dischargeLimitA = value)
        "chargeLimitA" -> copy(chargeLimitA = value)
        "balanceTempMax" -> copy(balanceTempMax = value)
        "chipTempMax" -> copy(chipTempMax = value)
        "isolationNeg" -> copy(isolationNeg = value)
        "speed" -> copy(speedKmh = value)
        else -> this
    }
}

enum class EntryKind { Drive, Charge }

/** A finished drive or charging session. Energy is measured at the battery. */
data class HistoryEntry(
    val kind: EntryKind,
    val start: Long,
    val end: Long,
    val socStart: Double?,
    val socEnd: Double?,
    /** Drive: net kWh taken from the pack. Charge: kWh put into the pack. */
    val kwh: Double,
    val distanceKm: Double? = null,
    val peakKw: Double? = null,
    val fast: Boolean = false,
    val regenKwh: Double? = null,
)

/**
 * Works out from the readings whether the car is parked, driving or charging.
 * Pure logic so it can be unit tested.
 *
 * - Driving: the odometer moved, or the car had a speed, in the last few minutes.
 * - Charging: steady power into the pack for a few readings while not moving.
 *   Regen alone never lasts long enough, and the odometer moves during it.
 */
class Tracker {
    var mode = Mode.Parked
        private set
    var currentDrive: HistoryEntry? = null
        private set
    var currentCharge: HistoryEntry? = null
        private set

    private var lastTime: Long? = null
    private var lastOdo: Double? = null
    private var lastMoveAt: Long? = null
    private var driveStartOdo: Double? = null
    private var chargeEvidence = 0
    private var stopEvidence = 0

    /** [mono]: the reading's time on a clock that only runs forward (time since boot), for every wait here; [Snapshot.time] only labels. */
    fun update(s: Snapshot, mono: Long = s.time): List<HistoryEntry> {
        val now = s.time
        val finished = mutableListOf<HistoryEntry>()
        val dtMs = lastTime?.let { mono - it }?.takeIf { it in 1..60_000 } ?: 0L
        lastTime = mono

        val odo = s.odometerKm
        if (odo != null) {
            val prev = lastOdo
            if (prev != null && odo > prev + 0.005 && odo - prev < 50) lastMoveAt = mono
            lastOdo = odo
        }
        // The odometer isn't always answered: a real speed is moving too, so long regen is never taken for charging.
        if ((s.speedKmh ?: 0.0) > MOVING_KMH) lastMoveAt = mono
        val movingRecently = lastMoveAt?.let { mono - it < DRIVE_IDLE_MS } ?: false
        val movedLastMinute = lastMoveAt?.let { mono - it < 60_000 } ?: false
        val power = s.powerKw

        // Charging start / stop.
        if (mode != Mode.Charging) {
            chargeEvidence = if (power != null && power > CHARGE_START_KW && !movedLastMinute) chargeEvidence + 1 else 0
            if (chargeEvidence >= 3) {
                currentDrive?.let { finished.add(finishDrive(it, now, s)) }
                currentDrive = null
                mode = Mode.Charging
                stopEvidence = 0
                currentCharge = HistoryEntry(EntryKind.Charge, now, now, s.soc, s.soc, 0.0, peakKw = power)
            }
        } else {
            stopEvidence = if (power == null || power < CHARGE_STOP_KW) stopEvidence + 1 else 0
            if (stopEvidence >= 3 || movedLastMinute) {
                currentCharge?.let { finished.add(it.copy(end = now, socEnd = s.soc ?: it.socEnd)) }
                currentCharge = null
                mode = Mode.Parked
                chargeEvidence = 0
            }
        }

        // Driving start / stop.
        if (mode != Mode.Charging) {
            if (movingRecently && currentDrive == null) {
                currentDrive = HistoryEntry(EntryKind.Drive, now, now, s.soc, s.soc, 0.0, distanceKm = 0.0, regenKwh = 0.0)
                driveStartOdo = odo
                mode = Mode.Driving
            } else if (!movingRecently && currentDrive != null) {
                finished.add(finishDrive(currentDrive!!, now, s))
                currentDrive = null
                mode = Mode.Parked
            }
        }

        // Energy.
        val hours = dtMs / 3_600_000.0
        if (power != null && hours > 0) {
            currentCharge?.let { c ->
                currentCharge = c.copy(
                    end = now,
                    socEnd = s.soc ?: c.socEnd,
                    kwh = c.kwh + maxOf(power, 0.0) * hours,
                    peakKw = maxOf(c.peakKw ?: 0.0, power),
                    fast = c.fast || power > DC_FAST_KW,
                )
            }
            currentDrive?.let { d ->
                currentDrive = d.copy(
                    end = now,
                    socEnd = s.soc ?: d.socEnd,
                    kwh = d.kwh - power * hours,
                    regenKwh = (d.regenKwh ?: 0.0) + maxOf(power, 0.0) * hours,
                    distanceKm = driveDistance(odo) ?: d.distanceKm,
                )
            }
        }
        return finished
    }

    /** Ends any open session, e.g. when the adapter disconnects. */
    fun flush(now: Long): List<HistoryEntry> {
        val out = mutableListOf<HistoryEntry>()
        currentCharge?.let { out.add(it.copy(end = now)) }
        currentDrive?.let { out.add(it.copy(end = now)) }
        currentCharge = null
        currentDrive = null
        mode = Mode.Parked
        chargeEvidence = 0
        stopEvidence = 0
        lastTime = null
        return out.filter { it.end - it.start >= 60_000 }
    }

    private fun driveDistance(odo: Double?): Double? {
        val start = driveStartOdo ?: return null
        return odo?.let { (it - start).coerceAtLeast(0.0) }
    }

    private fun finishDrive(d: HistoryEntry, now: Long, s: Snapshot) =
        d.copy(end = now, socEnd = s.soc ?: d.socEnd, distanceKm = driveDistance(s.odometerKm) ?: d.distanceKm)

    companion object {
        const val CHARGE_START_KW = 0.8
        const val CHARGE_STOP_KW = 0.3
        const val DC_FAST_KW = 11.5
        const val DRIVE_IDLE_MS = 180_000L
        /** Above this the VCU's speed counts as moving. */
        const val MOVING_KMH = 2.0
    }
}
