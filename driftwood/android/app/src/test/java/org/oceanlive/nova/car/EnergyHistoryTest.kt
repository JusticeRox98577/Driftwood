package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.cluster.Units

class EnergyHistoryTest {
    private val history = EnergyHistory()
    private val speed = 65 * 1.609344
    private fun feed(i: Int, id: Long = 1, kw: Double? = -speed * .2, kmh: Double = speed, soc: Double? = 70.0) {
        val s = TripSample(i*2000L, speedKmh = kmh, powerKw = kw, soc = soc)
        history.record(s, LiveRecording(true, id, i * speed / 1800, 0.0, kw, soc))
    }

    @Test fun packDrawIsReadyBeforeFirstOpenAndSurvivesPageAndDriveChanges() {
        for (i in 0..40) feed(i, kw = -8.0)
        val first = history.packDraw(80000)
        assertTrue(first.first().first <= 18.0)
        assertEquals(80.0 to 8.0, first.last())
        feed(41, id = 2, kw = 4.0)
        history.record(TripSample(84000), null)
        history.record(TripSample(86000), null, -2.0)
        val again = history.packDraw(86000)
        assertTrue(again.contains(80.0 to 8.0))
        assertTrue(again.contains(82.0 to -4.0))
        assertTrue(again[again.lastIndex - 1].second.isNaN())
        assertEquals(86.0 to 2.0, again.last())
        assertTrue(history.packDraw(92000).last().second.isNaN())
        assertTrue(history.packDraw(160000).isEmpty())
    }

    @Test fun consumptionIsMeasuredBoundedAndResets() {
        for (i in 0..1500) feed(i)
        val series = history.reading(3000000L)!!.consumption
        assertTrue(series.size in 60..120)
        assertTrue(series.zipWithNext().all { (a,b) -> a.first < b.first })
        assertTrue(series.all { kotlin.math.abs(it.second - .2) < .0001 })
        feed(1501, 2)
        assertTrue(history.reading(3002000L)!!.consumption.isEmpty())
        for (i in 1502..1520) feed(i, 2, kw = speed * .2)
        assertTrue(history.reading(3040000L)!!.consumption.last().second < 0)
    }

    @Test fun noForecastAfterShortDriveOrImplausibleRange() {
        for (i in 0..553) feed(i)
        assertNull(history.forecast(60.0).km)
        for (i in 554..555) feed(i)
        assertEquals(300.0, history.forecast(60.0).km!!, .01)
        assertNull(history.forecast(180.0).km)
    }

    @Test fun aHighDrawMinuteCountsOnceRegardlessOfWhenItOccurs() {
        // 600 intervals at 0.2 kWh/km and 30 at 0.4, all at the same speed.
        for (highFirst in listOf(false, true)) {
            val h = EnergyHistory()
            var tick = 0L
            for (high in listOf(highFirst, !highFirst)) {
                val kw = -speed * (if (high) .4 else .2)
                val driveId = tick
                for (i in 0..(if (high) 30 else 600)) {
                    h.record(TripSample(tick, speedKmh = speed, powerKw = kw),
                        LiveRecording(true, driveId, i * speed / 1800, 0.0, kw, 70.0))
                    tick += 2000
                }
            }
            val expected = 60.0 / ((600 * .2 + 30 * .4) / 630)
            assertEquals(expected, h.forecast(60.0).km!!, .001)
            val restored = EnergyHistory()
            restored.restoreRecent(h.checkpointRecent(tick))
            assertEquals(expected, restored.forecast(60.0).km!!, .001)
        }
    }

    @Test fun restartRestoresSlowDrivingAndUsesNewBatteryEnergy() {
        for (i in 0..3200) feed(i, kw = -4.0, kmh = 20.0)
        val restored = EnergyHistory()
        restored.restoreRecent(history.checkpointRecent(6400000))
        assertEquals(250.0, restored.forecast(50.0).km!!, .01)
        assertNull(restored.forecast(null).km)
        assertNull(restored.reading(500))
        assertTrue(restored.packDraw(500).isEmpty())
        assertTrue(restored.forecast(50.0).speeds.none { it.km != null })
    }

    @Test fun shortDrivesAccumulateAndThresholdIsSavedImmediately() {
        for (i in 0..550) feed(i)
        val restored = EnergyHistory()
        restored.restoreRecent(history.checkpointRecent(1100000))
        assertNull(restored.forecast(60.0).km)
        assertEquals(550 * speed / 1800, restored.forecast(null).measuredKm, .001)
        for (i in 0..10) restored.record(TripSample(i*2000L, speedKmh = speed, powerKw = -speed*.2),
            LiveRecording(true, 2, i*speed/1800, 0.0, -speed*.2, 70.0))
        val again = EnergyHistory()
        again.restoreRecent(restored.checkpointRecent(20000))
        assertEquals(300.0, again.forecast(60.0).km!!, .01)
        assertNull(restored.checkpointRecent(20001))
    }

    @Test fun parkSavesPartialHistoryAndMalformedDataIsIgnored() {
        feed(0); feed(1)
        assertNull(history.checkpointRecent(2000))
        history.record(TripSample(4000), null)
        assertNotNull(history.checkpointRecent(4000))
        val restored = EnergyHistory()
        restored.restoreRecent("0.25,0.05|NaN,0.2")
        assertNull(restored.forecast(60.0).km)
    }

    @Test fun slowDrivingStillBuildsHistory() {
        for (i in 0..3200) feed(i, kw = -4.0, kmh = 20.0)
        assertEquals(300.0, history.forecast(60.0).km!!, .01)
    }

    @Test fun traceUsesOnlyMatchingFractionalBridgeReadings() {
        assertNull(tracePercent(null, "77.2"))
        assertEquals(77.0, tracePercent(77.0, "76.9")!!, 0.0)
        assertEquals(77.0, tracePercent(77.0, "NaN")!!, 0.0)
        assertEquals(77.4, tracePercent(77.4, "77.2")!!, 0.0)
        val sample = TripSample(0, soc = 77.0)
        val live = LiveRecording(true, 1, 0.0, 0.0, null, 77.0)
        history.record(sample, live, rawSoc = "77.2")
        history.record(sample.copy(mono = 2000), live.copy(km = 0.5), rawSoc = "77.1")
        val reading = history.reading(2000)!!
        assertEquals(listOf(77.2, 77.1), reading.points.map { it.percent })
        assertEquals(77.0, reading.sample.soc!!, 0.0)
    }

    @Test fun tenMilesPerSpeedDoesNotShortenTheDrivingEstimate() {
        for (i in 0..270) feed(i, if (i < 130) 1 else 2)
        val partial = history.forecast(null).speeds
        assertEquals(listOf(45, 55, 65, 75), partial.map { it.speed })
        assertTrue(partial[2].sampledKm in 15.0..16.0)
        assertFalse(partial[2].learned)
        for (i in 271..285) feed(i, 2)
        val forecast = history.forecast(60.0)
        assertNull(forecast.km)
        assertEquals(300.0, forecast.speeds.single { it.learned }.km!!, .001)
        assertNull(history.forecast(null).speeds.single { it.learned }.km)
    }

    @Test fun metricTargetsLearnIndependentlyAndRestoreAlongsideLegacyMiles() {
        history.restore("0,0,0,-1|0,0,0,-1|18,3.6,2,3|0,0,0,-1")
        for (i in 0..300) feed(i, if (i < 150) 4 else 5, -22.0, 110.0)
        val restored = EnergyHistory()
        restored.restore(history.checkpoint(600000))
        val metric = restored.forecast(60.0, Units.KM).speeds
        assertEquals(listOf(70, 90, 110, 120), metric.map { it.speed })
        assertEquals(110, metric.single { it.learned }.speed)
        assertEquals(300.0, metric[2].km!!, .001)
        assertEquals(18.0, restored.forecast(60.0).speeds.single { it.learned }.sampledKm, .001)
    }

    @Test fun learnsOnlyAcrossDrivesAndPersists() {
        for (i in 0..600) feed(i)
        assertTrue(history.forecast(70.0).speeds.none { it.km != null })
        assertEquals(350.0, history.forecast(70.0).km!!, .001)
        for (i in 601..620) feed(i, 2)
        val rows = history.forecast(70.0).speeds.filter { it.km != null }
        assertEquals(listOf(65), rows.map { it.speed })
        assertEquals(350.0, rows.single().km!!, .001)
        val restored = EnergyHistory()
        restored.restore(history.checkpoint(600000))
        restored.record(TripSample(700000, soc = 50.0), null)
        assertEquals(250.0, restored.forecast(50.0).speeds.single { it.km != null }.km!!, .001)
        assertNull(history.checkpoint(600001))
    }

    @Test fun signedFiveSecondsAndNoGaps() {
        for (i in 0..5) feed(i, kw = speed * .2)
        assertEquals(-.2, history.reading(10000)!!.instant!!, .00001)
        feed(6, kw = null)
        assertNull(history.reading(12000)!!.instant)
        assertNull(history.reading(18000))
        feed(15)
        assertNull(history.reading(30000)!!.instant)
        feed(16, soc = null)
        assertNull(history.forecast(null).km)
    }

    @Test fun excludesTransientsAndBoundsTrace() {
        for (i in 0..3000) feed(i, kmh = speed + if (i%2 == 0) 4 else -4)
        assertTrue(history.forecast(70.0).speeds.none { it.km != null })
        val points = history.reading(6000000)!!.points
        assertTrue(points.size in 2..120)
        assertEquals(0.0, points.first().km, .00001)
        assertTrue(points.zipWithNext().all { it.second.km > it.first.km })
        history.record(TripSample(6002000, soc = 40.0, charging = true), null)
        assertTrue(history.reading(6002000)!!.points.isEmpty())
    }
}
