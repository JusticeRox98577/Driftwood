package org.oceanlive.nova.ui

import org.junit.Assert.*
import org.junit.Test

class EnergyAxesTest {
    @Test fun tripCursorUsesNearestSampleAndClampsAtEdges() {
        val xs = drivePositions(listOf(2.0 to .1, 3.0 to .2, 12.0 to .3))
        assertEquals(listOf(0f, .1f, 1f), xs)
        assertEquals(0, tripPick(-.2f, xs))
        assertEquals(1, tripPick(.3f, xs))
        assertEquals(2, tripPick(1.2f, xs))
        assertEquals(0, tripPick(1f, listOf(.5f)))
        for (count in listOf(7, 13, 30, 120)) {
            val slots = List(count) { tickFraction(it, count, true) }
            slots.forEachIndexed { i, x -> assertEquals(i, tripPick(x, slots)) }
        }
    }
    @Test fun sevenDaysAlignWithCentres() {
        assertEquals((0..6).toList(),tickIndices(7,8))
        assertEquals(.5f,tickFraction(3,7,true),.0001f)
        assertEquals(1f/14,tickFraction(0,7,true),.0001f)
        assertEquals(13f/14,tickFraction(6,7,true),.0001f)
        assertEquals(0f,tickFraction(0,5,false),.0001f)
        assertEquals(1f,tickFraction(4,5,false),.0001f)
    }
    @Test fun sparseTicksKeepEndpointsAndAvoidDuplicates() {
        for (n in 2..365) {
            val ticks=tickIndices(n,6)
            assertEquals(0,ticks.first())
            assertEquals(n-1,ticks.last())
            assertEquals(ticks,ticks.distinct().sorted())
        }
    }
    @Test fun readableScales() {
        assertEquals(listOf(25.0,20.0,15.0,10.0,5.0,0.0),energyTicks(0.0,23.0))
        assertEquals("25 mi",tickText(25.0,5.0,"mi"))
        assertTrue(tickText(.25,.05,"kWh/km").endsWith(" kWh/km"))
        for ((a,b) in listOf(-.42 to .3,0.0 to .0001,0.0 to 0.0,-3.0 to -.4,0.0 to 4800.0)) {
            val ticks=energyTicks(a,b)
            assertTrue(ticks.first()>=b && ticks.last()<=a && ticks.contains(0.0))
            assertTrue(ticks.size in 2..7)
        }
    }
}
