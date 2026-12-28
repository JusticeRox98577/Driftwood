package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.icc.LiveCatalog as C
import org.oceanlive.nova.obd.Snapshot
import org.oceanlive.nova.link.Gear

class EnergyDataTest {
    private val values = mutableMapOf<String, Double>()
    private fun data(snap: Snapshot? = null) = energyData(values::get, snap, V12Health.Unknown)

    @Test fun absentAndInvalidDoNotCreateCards() {
        assertEquals(EnergyData(), data())
        values[C.PACK_TEMP] = 255.0
        values[C.SOC_SHOWN] = Double.NaN
        values[C.CHARGE_LIMIT] = 101.0
        values[C.RANGE] = 200.0
        values[C.CHARGE_ADDED] = 20.0
        assertEquals(EnergyData(), data())
        assertFalse(data().charging)
        assertFalse(data().battery)
    }

    @Test fun packDrawIsIndependentOfCharger() {
        values[C.PACK_KW] = -20.0
        assertNull(data().power)
        values[C.CHARGE_KW] = -20.0
        assertEquals(-20.0, data().power!!, 0.0)
        assertNull(data().chargingKw)
        values[C.CHARGE_KW] = 0.0
        assertEquals(0.0, data().power!!, 0.0)
    }

    @Test fun carRangeHasPriorityAndFallbackIsLabelled() {
        val signals = mapOf(CarKeys.SOC to 70.0, CarKeys.RANGE_KM to 365.0, CarKeys.RANGE_ESTIMATED to 1.0)
        val live = EnergyData(range = 318.0).withSignals(signals)
        assertEquals(318.0, live.range!!, 0.0)
        assertFalse(live.estimatedRange)
        val fallback = EnergyData(range = 999.0).withSignals(signals)
        assertTrue(fallback.estimatedRange)
        assertEquals(365.0, fallback.range!!, 0.0)
        assertNull(EnergyData(range = 999.0).withSignals(signals + (CarKeys.SOC to 5.0)).range)
    }

    @Test fun bridgeGuessesStayMarked() {
        values.putAll(mapOf(REMAINING to 48.0, C.PACK_A to 0.0, C.PACK_V to 390.0,
            C.PACK_TEMP to 25.0, C.V12_VOLTS to 12.4))
        assertEquals(values.keys, data().unconfirmed)
    }

    @Test fun actualZerosSurvive() {
        values[C.SOC_SHOWN] = 0.0
        values[C.RANGE] = 0.0
        values[C.RANGE_VALID] = 1.0
        values[C.CHARGE_KW] = 0.0
        values[C.CABLE] = 1.0
        assertEquals(0.0, data().soc!!, 0.0)
        assertEquals(0.0, data().range!!, 0.0)
        assertEquals(0.0, data().chargingKw!!, 0.0)
        assertTrue(data().charging)
        assertTrue(data().battery)
    }

    @Test fun disconnectedCableHidesSessionAndFullUsesCorrectTimer() {
        values.putAll(mapOf(C.CHARGE_LIMIT to 100.0, C.TIME_TO_LIMIT to 10.0, C.TIME_TO_FULL to 30.0))
        assertNull(data().minutes)
        values[C.CABLE] = 1.0
        assertEquals(30.0, data().minutes!!, 0.0)
        values[C.CHARGE_LIMIT] = 80.0
        assertEquals(10.0, data().minutes!!, 0.0)
    }

    @Test fun spreadRequiresBothCells() {
        assertNull(data(Snapshot(cellMax = 3.8)).spread)
        assertEquals(10.0, data(Snapshot(cellMin = 3.79, cellMax = 3.8)).spread!!, .00001)
        assertNull(data(Snapshot(cellMin = 3.81, cellMax = 3.8)).spread)
    }

    @Test fun parkedHasNoSleepOrChargerExtrapolation() {
        val h = EnergyHistory()
        fun feed(at: Long, charging: Boolean? = false): Double? {
            h.record(TripSample(at, gear = Gear.P, speedKmh = 0.0, charging = charging, powerKw = -3.6), null)
            return h.reading(at)!!.parkedKwh
        }
        for (i in 0..29) assertNull(feed(i * 2000L))
        assertEquals(.06, feed(60000)!!, .00001)
        assertNull(feed(90000))
        assertNull(feed(92000, null))
        assertNull(feed(94000, true))
    }

    @Test fun noPriorOrNominalCapacityFallback() {
        val history = EnergyHistory()
        assertNull(history.forecast(80.0).km)
        assertTrue(history.forecast(80.0).speeds.none { it.km != null })
        assertNull(history.forecast(Double.NaN).km)
    }
}
