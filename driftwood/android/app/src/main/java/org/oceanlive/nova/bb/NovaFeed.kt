package org.oceanlive.nova.bb

// ---------------------------------------------------------------------------
// Nova port (not in BatteryBuddy): where the dashboard's numbers come from inside Nova.
//
// In BatteryBuddy the whole dashboard reads one CanSnapshot, filled by PulseCan. In Nova there is one owner of the
// OBD adapter, Nova's Obd (obd/Obd.kt, read-only), plus what Nova already knows about the car (Hub: the supervisor's
// gear / speed / ignition and the decoded car signals). This turns those into the same CanSnapshot, so the ported
// dashboard code stays as it was. A value the Pulse reader decoded (only where a Pulse is present) wins; everything
// else comes from Nova; anything nobody knows stays null and shows as "--".
//
// Pure Kotlin apart from the input types, so it is unit tested (NovaFeedTest).
// ---------------------------------------------------------------------------

import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.obd.Snapshot

class NovaFeed(private val trip: Trip = Trip()) {
    /** Nova's inputs at one moment. [obdLive] = Nova's OBD adapter is connected and reading (ObdStatus.Live). */
    data class Input(
        val obd: Snapshot? = null,
        val obdLive: Boolean = false,
        val obdAt: Long = 0L,
        val vehicle: Vehicle? = null,
        val linkUp: Boolean = false,
        val signals: Map<String, Double> = emptyMap(),
        val now: Long = System.currentTimeMillis(),
        /** Settings, "Flip power direction": the battery's power and current are the other way round. */
        val flipPower: Boolean = false,
    )

    /**
     * The trip, counted from Nova's speed and battery power when no Pulse counts it (BatteryBuddy's PulseCan does the
     * same from CAN). Kept apart from the feed so it can outlive a dashboard: the dashboard is rebuilt on every tab
     * switch, A-/A+ step and preset load ([shared]). Feeds sharing one also share [lastAt], so two live dashboards
     * (the activity's and the driving overlay's) never count the same seconds twice.
     */
    class Trip {
        internal var tripKm = 0.0
        internal var tripWh = 0.0
        internal var regenWh = 0.0
        internal var moveSecs = 0.0
        /** Seconds counted, moving or not: the elapsed time goes with the distance and energy, which stand still while no dashboard counts. */
        internal var secs = 0.0
        internal var tripStartMs = 0L
        internal var lastAt = -1L
    }

    /** "Trip reset" on the dashboard. */
    fun resetTrip(now: Long = System.currentTimeMillis()) = synchronized(trip) {
        trip.tripKm = 0.0; trip.tripWh = 0.0; trip.regenWh = 0.0; trip.moveSecs = 0.0; trip.secs = 0.0; trip.tripStartMs = now; trip.lastAt = -1L
    }

    /** The snapshot the dashboard shows: [pulse] (what the Pulse reader decoded, if anything) with Nova's values filled in. */
    fun merge(pulse: CanSnapshot, pulseLive: Boolean, n: Input): CanSnapshot {
        val obd = if (n.obdLive || (n.obd != null && n.now - n.obdAt < OBD_FRESH_MS)) n.obd else null
        // speed, power, current and voltage change by the second: only from an adapter that is reading, and only just read
        val quick = if (n.obdLive && n.now - n.obdAt < OBD_QUICK_MS) n.obd else null
        val flip = if (n.flipPower) -1.0 else 1.0
        val sig = n.signals
        val v = if (n.linkUp) n.vehicle else null

        val socPct = obd?.soc ?: sig[CarKeys.SOC]
        val soc = socPct?.let { Math.round(it).toInt().coerceIn(0, 100) }
        val tAvg = obd?.tempAvg ?: sig[CarKeys.HV_TEMP]
        // BatteryBuddy counts battery power and current as positive while DRAWING from the pack; Nova counts them positive INTO the pack
        // (the wrong way round on some cars: the switch in Settings turns both, before the trip and regen are counted from them)
        val kw = (quick?.powerKw ?: sig[CarKeys.POWER_KW])?.let { -it * flip }
        val amps = quick?.packA?.let { -it * flip }
        // speed: Nova's supervisor, else the VCU's EFF7 over OBD (confirmed, about 3 % under GPS)
        val speed = v?.speedKmh ?: quick?.speedKmh
        val gear = when (v?.gear) { Gear.P -> 1; Gear.N -> 2; Gear.R -> 3; Gear.D -> 4; else -> null }
        val ready = v?.ignition

        val p = if (pulseLive) pulse else CanSnapshot(chg = pulse.chg)
        val rangeKm = (p.rangeKm ?: sig[CarKeys.RANGE_KM])?.let { org.oceanlive.nova.car.RangeCheck.validKm(it, socPct, p.capKwh) }
        return synchronized(trip) { countTrip(n.now, speed, kw, ready); trip.run {

        p.copy(
            avgTempC = p.avgTempC ?: tAvg,
            cellMinC = p.cellMinC ?: obd?.tempMin,
            cellMaxC = p.cellMaxC ?: obd?.tempMax,
            cellDiffC = p.cellDiffC ?: obd?.let { o -> if (o.tempMax != null && o.tempMin != null) o.tempMax - o.tempMin else null },
            socUsable = p.socUsable ?: soc,
            // the cells' average charge (BMS 2049, AverageCellSOC) next to the displayed one; likely but unconfirmed (obd/Pids.kt)
            socReal = p.socReal ?: obd?.socAvgCell?.let { Math.round(it).toInt().coerceIn(0, 100) },
            packVolts = p.packVolts ?: quick?.packVolts,
            packAmps = p.packAmps?.let { it * flip } ?: amps,
            packKw = p.packKw?.let { it * flip } ?: kw,
            volts12 = p.volts12 ?: obd?.aux12v,
            // the range only if believable with this battery % ([RangeCheck]); an estimate is marked so it shows "≈"
            rangeKm = rangeKm,
            rangeEstimated = p.rangeKm == null && rangeKm != null && sig[CarKeys.RANGE_ESTIMATED] == 1.0,
            outsideC = p.outsideC ?: sig[CarKeys.OUTSIDE_C],
            speedKmh = p.speedKmh ?: speed,
            gear = p.gear ?: gear,
            ready = p.ready ?: ready,
            driveMode = p.driveMode ?: sig[CarKeys.DRIVE_MODE]?.toInt()?.takeIf { it in 0..2 },
            leftInd = p.leftInd || sig[CarKeys.TT_TURN_LEFT] == 1.0 || sig[CarKeys.TT_HAZARD] == 1.0,
            rightInd = p.rightInd || sig[CarKeys.TT_TURN_RIGHT] == 1.0 || sig[CarKeys.TT_HAZARD] == 1.0,
            highBeamOn = p.highBeamOn ?: sig[CarKeys.TT_HIGH_BEAM]?.let { it == 1.0 },
            hold = p.hold ?: sig[CarKeys.TT_AUTO_HOLD]?.let { it == 1.0 },
            anyDoorOpen = sig[CarKeys.DOOR_OPEN]?.let { it == 1.0 },
            // the trip: the Pulse's own counters while it is reading, otherwise Nova's
            tripKm = if (pulseLive) p.tripKm else tripKm,
            tripKwh = if (pulseLive) p.tripKwh else tripWh / 1000.0,
            regenKwh = if (pulseLive) p.regenKwh else regenWh / 1000.0,
            tripMoveSecs = if (pulseLive) p.tripMoveSecs else moveSecs,
            tripStartMs = if (pulseLive) p.tripStartMs else (if (tripStartMs == 0L) n.now.also { tripStartMs = it } else tripStartMs),
            tripSecs = if (pulseLive) null else secs,
        ) } }
    }

    private fun countTrip(now: Long, speedKmh: Double?, kw: Double?, ready: Boolean?) = trip.run {
        val dt = if (lastAt < 0L) 0.0 else (now - lastAt) / 1000.0
        lastAt = now
        if (dt <= 0.0 || dt > 5.0) return@run       // a gap (the tab was hidden): nothing is guessed for it
        secs += dt
        val moving = (speedKmh ?: 0.0) > 1.0
        if (moving) { tripKm += speedKmh!! * dt / 3600.0; moveSecs += dt }
        if (kw != null) {
            val w = kw * 1000.0
            if (moving && w < 0) regenWh += -w * dt / 3600.0
            if (moving || (ready == true && w > 0)) tripWh += w * dt / 3600.0
        }
    }

    companion object {
        /** An OBD reading older than this is not shown once the adapter has gone (the car asleep). */
        const val OBD_FRESH_MS = 120_000L
        /** The same for what changes by the second (speed, power): a round of readings takes a few seconds, the longest about ten. */
        const val OBD_QUICK_MS = 12_000L
        /** Nova's one trip, for every dashboard in the process (it survives the dashboard being rebuilt). */
        val shared = Trip()
    }
}
