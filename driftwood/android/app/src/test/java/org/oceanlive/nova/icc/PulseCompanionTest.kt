package org.oceanlive.nova.icc

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseCompanionTest {
    @Test fun aRestartCountsOnce() {
        assertEquals(2, PulseCompanion.leftNow(3, sameBoot = false))
        assertEquals("only Driftwood started again", 3, PulseCompanion.leftNow(3, sameBoot = true))
        assertEquals(0, PulseCompanion.leftNow(1, sameBoot = false))
        assertEquals("still not back at the next restart", 0, PulseCompanion.leftNow(0, sameBoot = false))
    }

    @Test fun triedOnUntilItWorked() {
        var tries = 0; var pauses = 0
        assertTrue(PulseCompanion.until(5, { true }, { if (++tries < 3) "The car's ADB didn't answer." else null }) { pauses++ })
        assertEquals(3, tries); assertEquals(2, pauses)
        tries = 0
        assertFalse(PulseCompanion.until(4, { true }, { tries++; "no" }) {}); assertEquals(4, tries)
        tries = 0
        assertFalse("brought back by hand meanwhile", PulseCompanion.until(4, { tries < 1 }, { tries++; "no" }) {}); assertEquals(1, tries)
    }

    /** Android refuses the car's ADB on the main thread, where a service starts: 2.21.1 never came back by itself. */
    @Test fun comesBackOffTheMainThreadAndEndsOnlyThen() {
        val code = File("src/main/java/org/oceanlive/nova/icc/PulseCompanion.kt").readText()
        val start = code.substringAfter("fun atServiceStart(").substringBefore("@Synchronized")
        assertTrue(start.indexOf("disable(app)") > start.indexOf("concurrent.thread(") && "concurrent.thread(" in start)
        val end = code.substringAfter("fun disable(").substringBefore("fun statusText(")
        assertTrue("the mode is over only after the home screen changed", end.indexOf("makeNovaHome") in 0 until end.indexOf(".clear()"))
    }
}
