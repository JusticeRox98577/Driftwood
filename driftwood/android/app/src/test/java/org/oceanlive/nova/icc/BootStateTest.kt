package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BootStateTest {
    private fun r(vbs: String = "", flash: String = "", dev: String = "", verity: String = "") =
        BootState.Reading(vbs, flash, dev, verity, "_b", "FISKER_MY23_R9.4.6")

    @Test fun ownersCarIsUnlocked() {
        // What the owner's ICC reports (2.6.1).
        val v = BootState.classify(r("orange", "0", "unlocked", "enforcing"))
        assertEquals(BootState.Lock.UNLOCKED, v.lock)
    }

    @Test fun greenIsLockedToTheMakersKey() {
        val v = BootState.classify(r("green", "1", "locked"))
        assertEquals(BootState.Lock.LOCKED, v.lock)
        assertTrue(v.detail.contains("car maker's key"))
    }

    @Test fun yellowIsLockedToAnotherKey() {
        val v = BootState.classify(r("yellow", "1", "locked"))
        assertEquals(BootState.Lock.LOCKED, v.lock)
        assertTrue(v.detail.contains("other than"))
    }

    @Test fun oneReportedPropertyIsEnough() {
        assertEquals(BootState.Lock.UNLOCKED, BootState.classify(r(flash = "0")).lock)
        assertEquals(BootState.Lock.LOCKED, BootState.classify(r(dev = "locked")).lock)
        assertEquals(BootState.Lock.UNLOCKED, BootState.classify(r(vbs = " ORANGE ")).lock)
    }

    @Test fun disagreementIsUnclearNotAGuess() {
        assertEquals(BootState.Lock.MIXED, BootState.classify(r("green", "0", "unlocked")).lock)
    }

    @Test fun nothingReportedIsUnknown() {
        assertEquals(BootState.Lock.UNKNOWN, BootState.classify(r()).lock)
        assertEquals(BootState.Lock.UNKNOWN, BootState.classify(r("weird", "2", "maybe")).lock)
    }

    @Test fun redIsMentioned() {
        assertTrue(BootState.classify(r("red", "1", "locked")).detail.contains("red"))
    }

    @Test fun formatListsEveryValue() {
        val text = BootState.format(r("orange", "0", "unlocked", "enforcing"))
        assertTrue(text.startsWith("Boot lock: Unlocked"))
        listOf("orange", "unlocked", "enforcing", "_b", "R9.4.6").forEach { assertTrue(it, text.contains(it)) }
        assertTrue(BootState.format(r()).contains("(not reported)"))
    }
}
