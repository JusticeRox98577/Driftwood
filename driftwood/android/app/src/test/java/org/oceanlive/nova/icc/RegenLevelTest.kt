package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegenLevelTest {
    private fun RegenLevel.Starts.sends(looks: Int, parked: Boolean = true) = (1..looks).count { look(ready = true, parked = parked) }

    @Test fun twiceAtAStartAndThenNever() {
        val s = RegenLevel.Starts()
        assertFalse(s.look(ready = false, parked = true))
        assertTrue(s.look(ready = true, parked = true))
        assertEquals(1, s.sends(RegenLevel.Starts.AGAIN)); assertEquals(0, s.sends(500))
        assertFalse(s.look(ready = false, parked = true))
        assertTrue("the next start", s.look(ready = true, parked = true))
    }

    /** Driftwood restarted on the road, or the car driven off at once: nothing goes out before Park. */
    @Test fun neverWhileDriving() {
        val s = RegenLevel.Starts()
        assertEquals(0, s.sends(2_000, parked = false))
        assertTrue(s.look(ready = true, parked = true))
    }

    /** A level chosen while driving goes out once parked. */
    @Test fun whatWasRefusedWaitsForPark() {
        val s = RegenLevel.Starts()
        s.sends(100); s.owe()
        assertEquals(0, s.sends(100, parked = false)); assertEquals(1, s.sends(100))
    }

    @Test fun onlyTheCarsLevels() {
        for (l in 0..2) { assertEquals(l, RegenLevel.chosen(l)); assertEquals(l, RegenLevel.levelOf("$l")) }
        for (l in listOf(-1, 3, 99)) { assertEquals(RegenLevel.DISABLED, RegenLevel.chosen(l)); assertNull(RegenLevel.levelOf("$l")) }
        assertNull(RegenLevel.levelOf(null)); assertNull(RegenLevel.levelOf("ERR"))
        assertTrue(VhalProps.byName.getValue(RegenLevel.STATUS).id in VhalProps.READ_ONLY_IDS)
    }
}
