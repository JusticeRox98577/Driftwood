package org.oceanlive.nova.bb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.obd.Snapshot

class NovaFeedTest {
    private val obd = Snapshot(soc = 72.4, packV = 400.0, packA = -25.0, tempAvg = 24.0, tempMax = 26.0, tempMin = 22.5, aux12v = 12.6)

    @Test fun obdValuesFillTheDashboardSnapshot() {
        val s = NovaFeed().merge(CanSnapshot(), false, NovaFeed.Input(obd = obd, obdLive = true, now = 1_000L))
        assertEquals(72, s.socUsable)
        assertEquals(400.0, s.packVolts!!, 1e-9)
        assertEquals(24.0, s.avgTempC!!, 1e-9)
        assertEquals(22.5, s.cellMinC!!, 1e-9)
        assertEquals(26.0, s.cellMaxC!!, 1e-9)
        assertEquals(3.5, s.cellDiffC!!, 1e-9)
        assertEquals(12.6, s.volts12!!, 1e-9)
        // Nova: negative current = out of the pack. BatteryBuddy: positive = drawing.
        assertEquals(25.0, s.packAmps!!, 1e-9)
        assertEquals(10.0, s.packKw!!, 1e-9)
    }

    @Test fun researchObdValuesFeedTheDashboard() {
        val o = Snapshot(soc = 75.1, socAvgCell = 73.3, packVIso = 402.0, speedKmh = 48.0)
        val s = NovaFeed().merge(CanSnapshot(), false, NovaFeed.Input(obd = o, obdLive = true, now = 1_000L))
        assertEquals(73, s.socReal)
        assertEquals(402.0, s.packVolts!!, 1e-9)
        assertEquals(48.0, s.speedKmh!!, 1e-9)
    }

    @Test fun pulseOnlyValuesStayBlankWithoutAPulse() {
        val s = NovaFeed().merge(CanSnapshot(), false, NovaFeed.Input(obd = obd, obdLive = true))
        assertNull(s.sohPct)
        assertNull(s.soh12)
        assertNull(s.soc12)
        assertNull(s.lead)
        assertNull(s.climateKw)
    }

    @Test fun aLivePulseWinsAndAddsItsOwnValues() {
        val pulse = CanSnapshot(socUsable = 70, sohPct = 97, packKw = 5.0)
        val s = NovaFeed().merge(pulse, true, NovaFeed.Input(obd = obd, obdLive = true, now = 1_000L))
        assertEquals(70, s.socUsable)
        assertEquals(97, s.sohPct)
        assertEquals(5.0, s.packKw!!, 1e-9)
        assertEquals(400.0, s.packVolts!!, 1e-9)      // not in the Pulse snapshot: from Nova
    }

    @Test fun aStalePulseIsIgnored() {
        val s = NovaFeed().merge(CanSnapshot(sohPct = 97), false, NovaFeed.Input())
        assertNull(s.sohPct)
    }

    @Test fun oldObdReadingsGoAwayOnceTheAdapterHasGone() {
        val f = NovaFeed()
        assertEquals(72, f.merge(CanSnapshot(), false, NovaFeed.Input(obd = obd, obdLive = false, obdAt = 0L, now = 60_000L)).socUsable)
        assertNull(f.merge(CanSnapshot(), false, NovaFeed.Input(obd = obd, obdLive = false, obdAt = 0L, now = 200_000L)).socUsable)
    }

    @Test fun novaHardwareGivesSpeedGearReadyAndSignals() {
        val s = NovaFeed().merge(CanSnapshot(), false, NovaFeed.Input(
            vehicle = Vehicle(Gear.D, 5_000, true), linkUp = true,
            signals = mapOf(CarKeys.SOC to 55.0, CarKeys.RANGE_KM to 300.0, CarKeys.POWER_KW to -12.0, CarKeys.TT_TURN_LEFT to 1.0)))
        assertEquals(50.0, s.speedKmh!!, 1e-9)
        assertEquals(4, s.gear)
        assertEquals(true, s.ready)
        assertEquals(55, s.socUsable)
        assertEquals(300.0, s.rangeKm!!, 1e-9)
        assertEquals(12.0, s.packKw!!, 1e-9)
        assertTrue(s.leftInd)
        assertFalse(s.rightInd)
    }

    @Test fun noLinkMeansNoSpeed() {
        val s = NovaFeed().merge(CanSnapshot(), false, NovaFeed.Input(vehicle = Vehicle(Gear.D, 5_000, true), linkUp = false))
        assertNull(s.speedKmh)
        assertNull(s.gear)
    }

    @Test fun theTripIsCountedFromNovaWithoutAPulse() {
        val f = NovaFeed()
        val v = Vehicle(Gear.D, 3_600, true)        // 36 km/h = 10 m/s
        val sig = mapOf(CarKeys.POWER_KW to -18.0)   // drawing 18 kW
        var t = 0L
        var s = CanSnapshot()
        repeat(11) { s = f.merge(CanSnapshot(), false, NovaFeed.Input(vehicle = v, linkUp = true, signals = sig, now = t)); t += 1_000L }
        assertEquals(0.1, s.tripKm, 1e-9)                  // 10 s at 10 m/s
        assertEquals(0.05, s.tripKwh, 1e-9)                // 18 kW for 10 s
        assertEquals(10.0, s.tripMoveSecs, 1e-9)
        f.resetTrip(t)
        s = f.merge(CanSnapshot(), false, NovaFeed.Input(vehicle = v, linkUp = true, signals = sig, now = t))
        assertEquals(0.0, s.tripKm, 1e-9)
    }

    @Test fun theTripOutlivesARebuiltDashboardAndIsNotCountedTwice() {
        val trip = NovaFeed.Trip()
        val v = Vehicle(Gear.D, 3_600, true)        // 36 km/h = 10 m/s
        val a = NovaFeed(trip)
        var t = 1_000L
        repeat(6) { a.merge(CanSnapshot(), false, NovaFeed.Input(vehicle = v, linkUp = true, now = t)); t += 1_000L }   // 5 s
        val b = NovaFeed(trip)                      // a second live dashboard (or the rebuilt one)
        var s = CanSnapshot()
        repeat(5) {                                 // both tick for 5 more seconds
            a.merge(CanSnapshot(), false, NovaFeed.Input(vehicle = v, linkUp = true, now = t))
            s = b.merge(CanSnapshot(), false, NovaFeed.Input(vehicle = v, linkUp = true, now = t + 500L))
            t += 1_000L
        }
        assertEquals(0.105, s.tripKm, 1e-9)                   // 1.0 s to 11.5 s at 10 m/s, each second once
        assertEquals(10.5, s.tripMoveSecs, 1e-9)
        assertEquals(1_000L, s.tripStartMs)                   // the trip the first dashboard started
    }

    @Test fun fastObdValuesNeedAReadingThatIsJustIn() {
        val o = obd.copy(speedKmh = 100.0)
        // the adapter dropped 5 s ago: the charge and temperatures stay for a while, speed and power don't
        val gone = NovaFeed().merge(CanSnapshot(), false, NovaFeed.Input(obd = o, obdLive = false, obdAt = 1_000L, now = 6_000L))
        assertEquals(72, gone.socUsable)
        assertNull(gone.speedKmh); assertNull(gone.packKw); assertNull(gone.packAmps); assertNull(gone.packVolts)
        // still connected, but nothing new for a while
        val stale = NovaFeed().merge(CanSnapshot(), false, NovaFeed.Input(obd = o, obdLive = true, obdAt = 1_000L, now = 31_000L))
        assertNull(stale.speedKmh); assertNull(stale.packKw)
        val live = NovaFeed().merge(CanSnapshot(), false, NovaFeed.Input(obd = o, obdLive = true, obdAt = 1_000L, now = 6_000L))
        assertEquals(100.0, live.speedKmh!!, 1e-9)
        assertEquals(10.0, live.packKw!!, 1e-9)
    }

    @Test fun flippedPowerIsCountedTheRightWayRound() {
        val v = Vehicle(Gear.D, 3_600, true)
        val sig = mapOf(CarKeys.POWER_KW to 18.0)    // a car that reports driving as charging
        val f = NovaFeed(); var s = CanSnapshot(); var t = 0L
        repeat(11) { s = f.merge(CanSnapshot(), false, NovaFeed.Input(vehicle = v, linkUp = true, signals = sig, now = t, flipPower = true)); t += 1_000L }
        assertEquals(18.0, s.packKw!!, 1e-9)
        assertEquals(0.05, s.tripKwh, 1e-9)
        assertEquals(0.0, s.regenKwh, 1e-9)
        // the current turns with it
        assertEquals(-25.0, f.merge(CanSnapshot(), false, NovaFeed.Input(obd = obd, obdLive = true, now = 1_000L, flipPower = true)).packAmps!!, 1e-9)
    }

    @Test fun elapsedTimeStandsStillWhileNothingIsCounted() {
        val f = NovaFeed()
        val v = Vehicle(Gear.D, 3_600, true)
        var s = CanSnapshot()
        for (t in listOf(0L, 1_000L, 2_000L, 602_000L, 603_000L))      // ten minutes on another tab in between
            s = f.merge(CanSnapshot(), false, NovaFeed.Input(vehicle = v, linkUp = true, now = t))
        assertEquals(3.0, s.tripSecs!!, 1e-9)
        assertEquals(3.0, s.tripMoveSecs, 1e-9)
    }

    @Test fun onlyAVolumeStillLoweredForADoorGoesBackUp() {
        assertTrue(leftLowered(from = 20, lowered = 6, now = 6))
        assertTrue(leftLowered(20, 6, 8))          // the head unit can round what was set
        assertFalse(leftLowered(20, 6, 9))         // changed by hand since
        assertFalse(leftLowered(5, 4, 5))          // already back
        assertFalse(leftLowered(-1, -1, 0))        // nothing usable saved
    }

    @Test fun crossingNorthDoesNotBendTheRoad() {
        assertEquals(3.75, headingBend(1.0, 359.0), 1e-9)
        assertEquals(-3.75, headingBend(359.0, 1.0), 1e-9)
        assertEquals(18.75, headingBend(100.0, 90.0), 1e-9)
    }
}
