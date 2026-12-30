package org.oceanlive.iccsim.core
import org.junit.Test
import org.junit.Assert.*

class PositionLabTest {
    @Test fun profilesAndSubset() {
        val lab = PositionLab()
        val one = lab.values
        lab.offset()
        val two = lab.values
        lab.recall(one,true)
        repeat(26) { lab.tick(true,true) }
        assertEquals(one,lab.values)
        assertFalse(lab.active)
        lab.recall(two.filterKeys { it.group == PositionGroup.LEFT },true)
        repeat(26) { lab.tick(true,true) }
        assertEquals(one + two.filterKeys { it.group == PositionGroup.LEFT }, lab.values)
    }
    @Test fun physicalOverrideCancelsEveryAxisEvenInSameDirection() {
        for (axis in PositionAxis.entries) for (delta in listOf(-5,5)) {
            val lab = PositionLab()
            val saved = lab.values
            lab.offset()
            lab.recall(saved,true)
            lab.tick(true,true)
            val before = lab.values
            lab.manual(axis,delta)
            assertEquals(before + (axis to (before.getValue(axis)+delta).coerceIn(0,100)),lab.values)
            val stopped = lab.values
            repeat(30) { lab.tick(true,true) }
            assertFalse(lab.active)
            assertEquals(stopped,lab.values)
        }
    }
    @Test fun connectionAndParkLossRequireExplicitRestart() {
        for (gear in listOf(true,false)) {
            val lab = PositionLab()
            val saved = lab.values
            lab.offset()
            lab.recall(saved,false)
            assertFalse(lab.active)
            lab.recall(saved,true)
            lab.tick(gear,!gear)
            val stopped = lab.values
            repeat(30) { lab.tick(true,true) }
            assertEquals(stopped,lab.values)
            assertFalse(lab.active)
        }
    }
    private val wheel = mapOf(PositionAxis.TILT to 57, PositionAxis.REACH to 34)
    @Test fun selectingAnotherDriverOnlyChangesTheVirtualColumn() {
        val lab = PositionLab()
        val original = lab.values
        lab.selectDriver(wheel + (PositionAxis.TRACK to 90) + (PositionAxis.LEFT_X to 6), true)
        assertTrue(lab.automatic)
        repeat(100) { lab.tick(true,true) }
        assertEquals(original + wheel,lab.values)
        assertFalse(lab.active)
        lab.selectDriver(original,true)
        repeat(100) { lab.tick(true,true) }
        assertEquals(original,lab.values)
    }
    @Test fun noPartialOrDelayedRecall() {
        val lab = PositionLab()
        val start = lab.values
        for (bad in listOf(emptyMap(), wheel - PositionAxis.REACH, wheel + (PositionAxis.TILT to 101))) {
            lab.selectDriver(wheel,true)
            lab.selectDriver(bad,true)
            assertFalse(lab.active)
        }
        lab.selectDriver(wheel,false)
        lab.tick(true,true)
        lab.link(false)
        lab.selectDriver(wheel,true)
        lab.link(true)
        lab.tick(true,true)
        assertEquals(start,lab.values)
    }
    @Test fun cancelledSteeringCannotRestartOnItsOwn() {
        for (interrupt in 0..3) {
            val lab = PositionLab()
            lab.selectDriver(wheel,true)
            repeat(4) { lab.tick(true,true) }
            when (interrupt) {
                0 -> lab.tick(false,true)
                1 -> lab.link(false)
                2 -> lab.manual(PositionAxis.REACH,-5)
                else -> lab.stop("Stopped")
            }
            val stopped = lab.values
            assertFalse(lab.automatic)
            assertFalse(lab.active)
            if (!lab.linked) lab.link(true)
            repeat(100) { lab.tick(true,true) }
            assertEquals(stopped,lab.values)
        }
    }
    @Test fun newDriverReplacesPreviousDestination() {
        val lab = PositionLab()
        lab.selectDriver(wheel,true)
        lab.tick(true,true)
        val other = mapOf(PositionAxis.TILT to 0,PositionAxis.REACH to 100)
        lab.selectDriver(other,true)
        repeat(100) { lab.tick(true,true) }
        assertFalse(lab.active)
        assertEquals(other,lab.values.filterKeys { it.group == PositionGroup.WHEEL })
    }
}

class SimulatedPickupTest {
    private val model = PositionLab()
    private val sim = SimulatedPickup(model)
    private val saved = mapOf(PositionAxis.TILT to 85, PositionAxis.REACH to 1, PositionAxis.LEFT_X to 12)
    private val other = SimulatedPickup.Driver("B", saved, true)
    private val original = model.values

    @Test fun noImplicitPickupAndOldProfilesDefaultOff() {
        for (source in SimulatedPickup.Source.entries) {
            if (source != SimulatedPickup.Source.TAP) {
                sim.choose("A",other,source,true)
                sim.climateSent("B",0)
                sim.tick(5000)
                assertEquals(original,model.values)
            }
        }
        for (driver in listOf(SimulatedPickup.Driver("B",saved),other.copy(id="A"),other.copy(saved=emptyMap()))) {
            sim.choose("A",driver,SimulatedPickup.Source.TAP,true)
            sim.climateSent(driver.id,0)
            sim.tick(6000)
            assertEquals(original, model.values)
        }
    }

    @Test fun countdownFollowsClimateAndOnlyMovesVirtualWheel() {
        sim.choose("A",other,SimulatedPickup.Source.TAP,true)
        sim.climateSent("A",0)
        sim.tick(4000)
        assertFalse(sim.countingDown)
        sim.climateSent("B",4100)
        sim.tick(7099)
        assertTrue(sim.countingDown)
        assertEquals(original, model.values)
        repeat(100) { sim.tick(7100L + it * 150) }
        assertFalse(model.active)
        assertEquals(original + saved.filterKeys { it.group == PositionGroup.WHEEL },model.values)
    }

    @Test fun changingDriverLosingParkOrCancellingTerminatesCountdownAndMotion() {
        for (at in listOf(1000L,3200L)) for (reason in 0..3) {
            sim.choose("A",other,SimulatedPickup.Source.TAP,true)
            sim.climateSent("B",0)
            sim.tick(at)
            val before = model.values
            when (reason) {
                0 -> sim.cancel()
                1 -> sim.tick(at, parked=false)
                2 -> sim.tick(at, connected=false)
                3 -> sim.choose("B",other.copy(id="C"),SimulatedPickup.Source.TAP,true)
            }
            sim.climateSent("C",at)
            sim.tick(9000)
            assertFalse(sim.countingDown)
            assertFalse(model.active)
            assertEquals(before,model.values)
        }
    }
}
