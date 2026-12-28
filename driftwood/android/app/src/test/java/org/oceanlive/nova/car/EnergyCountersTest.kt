package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.icc.VhalProps

class EnergyCountersTest {
    @Test fun splitUsesOnlyMatchingDrives() {
        val old = Trip(0,100,2.0,true,11.0,2.0)
        val partial = old.copy(counterDeltas=mapOf("Driving" to 200.0))
        val full = old.copy(counterDeltas=mapOf("Driving" to 6.0,"Climate" to 1.0,"Conditioning" to 0.0,"Accessories" to 1.0))
        val split = EnergySplit(listOf(old,partial,full))
        assertEquals(1,split.count)
        assertEquals(listOf(.75,.125,0.0,.125),split.shares)
        assertTrue(EnergySplit(listOf(old,partial)).shares.all { it == null })
        assertTrue(EnergySplit(listOf(full.copy(counterDeltas=full.counterDeltas.mapValues { 0.0 }))).shares.all { it == null })
    }
    @Test fun usesNonChargingCountersAndRejectsInvalidValues() {
        assertEquals(listOf(559940002,559940001,559940003,559940005),
            EnergyUse.entries.map { VhalProps.byName.getValue(it.property).id })
        val raw = EnergyUse.entries.map { it.property }.zip(listOf("0.2","NaN","-1","0.0")).toMap()
        assertEquals(mapOf("Driving" to .2, "Accessories" to 0.0), EnergyCounterFeed.parse(raw))
    }

    @Test fun resetsGapsAndParking() {
        val c = EnergyCounters()
        var t = 0L
        fun feed(v: Double) { t += 5000; c.sample(mapOf("Climate" to v), t) }
        feed(14.0)
        assertTrue(c.snapshot().isEmpty())
        feed(14.5)
        c.sample(emptyMap(), t)
        feed(0.25)
        feed(0.75)
        c.pause()
        feed(5.0)
        assertEquals(mapOf("Climate" to 1.0), c.snapshot())
    }

    @Test fun badReadingsAreNotEnergy() {
        fun total(vararg values: Double): Double {
            val c = EnergyCounters()
            values.forEachIndexed { i, v -> c.sample(mapOf("Climate" to v), i * 5000L) }
            return c.snapshot()["Climate"] ?: 0.0
        }
        assertEquals(.1, total(100.0, 0.0, 100.1), 1e-6)
        assertEquals(.1, total(100.0, 0.0, 0.0, 100.1), 1e-6)
        assertEquals(.1, total(.4, 0.0, .5), 1e-6)            // small enough to be possible: still not counted twice
        assertEquals(.1, total(100.0, 5000.0, 100.1, 100.2), 1e-6)
        assertEquals(.3, total(.4, 0.0, .1, .2, .3), 1e-6)    // a real reset
        // the bad reading is the last one before a restart
        val c = EnergyCounters()
        c.sample(mapOf("Climate" to .4), 0)
        c.sample(mapOf("Climate" to 0.0), 5000)
        val again = EnergyCounters().apply { restore(org.json.JSONObject(c.checkpoint().toString())) }
        again.sample(mapOf("Climate" to .5), 10)
        assertEquals(.1, again.snapshot().getValue("Climate"), 1e-6)
    }

    @Test fun openAndCompletedDrivesRoundTrip() {
        var d = TripDetector(100.0)
        fun drive(i: Int) = d.feed(TripSample(100000L+i*10000L,gear=Gear.D,speedKmh=60.0,
            odometerKm=100.0+i*.16, counters=mapOf("Driving" to 12.0+i*.25,"Climate" to 1.0)))
        drive(0)
        drive(1)
        val open = d.openToJson()
        d = TripDetector(100.0)
        d.restoreOpen(open,111000L)
        drive(2)
        assertEquals(mapOf("Driving" to .5,"Climate" to 0.0),d.live()!!.counterDeltas)
        val trips = mutableListOf<Trip>()
        d.onTrip = { trips.add(it) }
        d.tick(1000000L,1000000L)
        val saved = TripStore.decode(TripStore.encode(TripStore.Data(trips))).trips.single()
        assertEquals(mapOf("Driving" to .5,"Climate" to 0.0),saved.counterDeltas)
        val selection = listOf(saved,saved.copy(counterDeltas=emptyMap()),saved)
        assertEquals(listOf(.5,.5),EnergyUse.Driving.recorded(selection))
        assertTrue(EnergyUse.Accessories.recorded(selection).isEmpty())
    }
}
