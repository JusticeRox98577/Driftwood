package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.icc.VhalBridge.Result
import org.oceanlive.nova.cluster.Units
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

    private fun car(power: String?, lifetime: String?) = SolarBridge.read(1000L) { fields ->
        assertEquals(listOf(557847313, 557847314), fields.map { it.id })
        listOf(power, lifetime).map { if (it == null) Result.Err("missing") else Result.Ok(it) }
    }

    @Test fun stockLifetimeAndOwnerConfirmedWatts() {
        val roof = car("78", "292510").validated(2000, date)
        assertEquals(292.510, roof.lifetimeKwh!!, .00001)
        assertTrue(roof.active == true)
        assertEquals(78.0, roof.watts!!, 0.0)
        assertEquals(92.0, car("92", "292665").watts!!, 0.0)
        assertEquals(0.0, car("0", "292665").watts!!, 0.0)
        assertNull(car("1023", "292665").watts)
        assertNull(roof.validated(32000, date).watts)
        assertNull(roof.yearKwh)
        assertTrue(roof.days.isEmpty())
        assertEquals(false, car("0", "292510").active)
        assertNull(roof.validated(32000, date).active)
    }

    @Test fun unsupportedAndInvalidRoofsStayEmpty() {
        assertTrue(car(null, null).empty)
        assertTrue(car("0", "0").empty)
        assertTrue(car("1023", "16777215").empty)
        assertTrue(car("-1", "NaN").empty)
        assertNull(car(null, "292510").active)
        assertNull(car("78", null).lifetimeKwh)
    }

    @Test fun bcmOdometerUsesKilometersAndIgnoresBadReplies() {
        val km = energyOdometerKm { name ->
            assertEquals("FISKER_BUS2_BCM_TOTMILG_ODO", name)
            Result.Ok("16093.44")
        }!!
        assertEquals(10000L, Math.round(Units.MI.distance(km)))
        assertEquals(16093.44, Units.KM.distance(km), .001)
        assertNull(energyOdometerKm { Result.Err("unavailable") })
        for (bad in listOf("0", "-1", "NaN", "Infinity", "invalid"))
            assertNull(energyOdometerKm { Result.Ok(bad) })
    }
}
