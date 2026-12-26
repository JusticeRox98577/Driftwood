package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class EnergySolarTest {
    private val date = LocalDate.of(2026, 1, 2)
    private val zone = ZoneOffset.UTC

    @Test fun missingPowerIsDifferentFromZero() {
        assertTrue(SolarReport().validated(1000, date).empty)
        val roof = SolarReport(0.0, 1000L, lifetimeKwh = 45.0)
        assertEquals(0.0, roof.validated(2000, date).watts!!, 0.0)
        assertNull(roof.validated(31700, date).watts)
        assertEquals(45.0, roof.validated(31700, date).lifetimeKwh!!, 0.0)
        assertNull(roof.validated(500, date).watts)
    }

    @Test fun invalidValuesAndOldYearAreHidden() {
        val report = SolarReport(-1.0, 2000L, 9.0, Double.NaN,
            mapOf(date to -1.0, date.plusDays(1) to 5.0), date.minusDays(3))
        assertTrue(report.validated(2000, date).empty)
    }

    @Test fun rollingWindowKeepsGapsAndSharesPrice() {
        val days = mapOf(date.minusDays(7) to 6.0, date.minusDays(5) to 1.0, date to .5)
        val period = solarPeriod(days, date, 7, emptyList(), .20, zone)!!
        assertEquals(2, period.daily.size)
        assertEquals(1.5, period.kwh, .0001)
        assertEquals(.30, period.cost!!, .0001)
        assertNull(period.equivalentKm)
        assertNull(period.contribution)
    }

    @Test fun equivalentsUseMatchingMeasuredDrivesOnly() {
        val at = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val drive = Trip(at, at + 600000, 10.0, true, 2.5, .5)
        val days = mapOf(date to 1.0)
        val p = solarPeriod(days, date, null, listOf(drive), null, zone)!!
        assertEquals(5.0, p.equivalentKm!!, .0001)
        assertEquals(50.0, p.contribution!!, .0001)
        assertNull(p.cost)
        assertNull(solarPeriod(days, date, 1, listOf(drive.copy(usedKwh = 0.0, regenKwh = 0.0)), null, zone)!!.contribution)
    }
}
