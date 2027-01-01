package org.oceanlive.nova.icc

import org.junit.Assert.*
import org.junit.Test

class PulseCompanionOffTest {
    @Test fun itIsCalledPulseThere() {
        assertEquals(listOf("Pulse", "Driftwood"), PulseCompanionOff.CHOICES)
        assertEquals("Only one", PulseCompanionOff.LINE)
        for (s in listOf(PulseCompanionOff.OFF, PulseCompanionOff.ON, BridgeSetup.COMPANION_HAS_IT, BridgeSetup.COMPANION_WHY)) assertEquals(s, true, "Pulse" in s && "Companion" !in s)
    }

    @Test fun androidItselfKeepsItFromStarting() {
        assertEquals("echo; pm disable-user --user 0 com.retechimagine.companion 2>&1", PulseCompanionOff.command(on = false))
        assertEquals("echo; pm enable --user 0 com.retechimagine.companion 2>&1", PulseCompanionOff.command(on = true))
    }

    @Test fun whatAndroidSaysCounts() {
        assertEquals(PulseCompanionOff.OFF, PulseCompanionOff.said(on = false, isOn = false, answer = "whatever"))
        assertEquals(PulseCompanionOff.ON, PulseCompanionOff.said(on = true, isOn = true, answer = ""))
        assertEquals("That didn't work: Error: denied", PulseCompanionOff.said(on = false, isOn = true, answer = "\nError: denied\nat x"))
        assertEquals("That didn't work", PulseCompanionOff.said(on = true, isOn = null, answer = ""))
    }
}
