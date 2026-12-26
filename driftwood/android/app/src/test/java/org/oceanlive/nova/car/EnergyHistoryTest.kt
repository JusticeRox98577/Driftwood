package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test

class EnergyHistoryTest {
    private val history = EnergyHistory()
    private val speed = 65 * 1.609344
    private fun feed(i: Int, id: Long = 1, kw: Double? = -speed * .2, kmh: Double = speed, soc: Double? = 70.0) {
        val s = TripSample(i*2000L, speedKmh = kmh, powerKw = kw, soc = soc)
        history.record(s, LiveRecording(true, id, i * speed / 1800, 0.0, kw, soc))
    }

    @Test fun learnsOnlyAcrossDrivesAndPersists() {
        for (i in 0..200) feed(i)
        assertTrue(history.forecast(70.0).speeds.isEmpty())
        assertEquals(350.0, history.forecast(70.0).km!!, .001)
        for (i in 201..220) feed(i, 2)
        val rows = history.forecast(70.0).speeds
        assertEquals(listOf(65), rows.map { it.mph })
        assertEquals(350.0, rows.single().km, .001)
        val restored = EnergyHistory()
        restored.restore(history.checkpoint(600000))
        restored.record(TripSample(700000, soc = 50.0), null)
        assertEquals(250.0, restored.forecast(50.0).speeds.single().km, .001)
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
        assertTrue(history.forecast(70.0).speeds.isEmpty())
        val points = history.reading(6000000)!!.points
        assertTrue(points.size in 2..120)
        assertEquals(0.0, points.first().km, .00001)
        assertTrue(points.zipWithNext().all { it.second.km > it.first.km })
        history.record(TripSample(6002000, soc = 40.0, charging = true), null)
        assertTrue(history.reading(6002000)!!.points.isEmpty())
    }
}
