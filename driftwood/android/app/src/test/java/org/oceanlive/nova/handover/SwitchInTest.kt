package org.oceanlive.nova.handover

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwitchInTest {
    private val pub = SwitchPins.PUBLIC_CERT
    private val test = "bdbb0240218880c56bf70897e4f9ffe1baf00bfd7d54ee373773d3a4224107e1"

    @Test fun asksOnceInTheFirstDayOnlyInPublicNova() {
        assertTrue(SwitchIn.shouldAsk(testBuild = false, alreadyTaken = false, helperInstalled = true, installedForMs = 60_000))
        assertFalse(SwitchIn.shouldAsk(testBuild = true, alreadyTaken = false, helperInstalled = true, installedForMs = 60_000))
        assertFalse(SwitchIn.shouldAsk(testBuild = false, alreadyTaken = true, helperInstalled = true, installedForMs = 60_000))
        assertFalse(SwitchIn.shouldAsk(testBuild = false, alreadyTaken = false, helperInstalled = false, installedForMs = 60_000))
        assertFalse(SwitchIn.shouldAsk(testBuild = false, alreadyTaken = false, helperInstalled = true, installedForMs = SwitchIn.FIRST_START_MS + 1))
        assertFalse(SwitchIn.shouldAsk(testBuild = false, alreadyTaken = false, helperInstalled = true, installedForMs = -5))
    }

    @Test fun onlyOceanLivesNovaSwitch() {
        assertTrue(SwitchIn.helperOk("org.oceanlive.novaswitch", listOf(pub), systemApp = false))
        assertTrue(SwitchIn.helperOk("org.oceanlive.novaswitch", listOf(pub.uppercase()), systemApp = false))
        assertFalse(SwitchIn.helperOk("com.evil.provider", listOf(pub), systemApp = false))
        assertFalse(SwitchIn.helperOk(null, listOf(pub), systemApp = false))
        assertFalse(SwitchIn.helperOk("org.oceanlive.novaswitch", listOf(test), systemApp = false))
        assertFalse(SwitchIn.helperOk("org.oceanlive.novaswitch", listOf(pub, test), systemApp = false))
        assertFalse(SwitchIn.helperOk("org.oceanlive.novaswitch", null, systemApp = false))
        assertFalse(SwitchIn.helperOk("org.oceanlive.novaswitch", listOf(pub), systemApp = true))
    }
}
