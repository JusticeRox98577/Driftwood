package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** CoastPlay off and on: one command, for CoastPlay alone, and only what Android says afterwards counts. */
class CoastPlayOffTest {
    @Test fun onlyCoastPlay() {
        assertEquals("echo; pm disable-user --user 0 com.coastplay 2>&1", CoastPlayOff.command("com.coastplay", off = true)); assertEquals("echo; pm enable --user 0 com.coastplay 2>&1", CoastPlayOff.command("com.coastplay", off = false))
        for (p in listOf("org.oceanlive.nova", FiskerLauncher.PACKAGE, "com.coastplay; reboot", "")) for (off in listOf(true, false)) assertNull(p, CoastPlayOff.command(p, off))
    }

    @Test fun whatAndroidSaysCounts() {
        assertEquals(CoastPlayOff.OFF, CoastPlayOff.said(off = true, isOff = true, answer = "")); assertEquals(CoastPlayOff.ON, CoastPlayOff.said(off = false, isOff = false, answer = "x"))
        assertEquals("That didn't work: Error: no permission", CoastPlayOff.said(off = true, isOff = false, answer = "\nError: no permission\nat x")); assertEquals("That didn't work", CoastPlayOff.said(off = false, isOff = true, answer = " "))
    }

    /** Not off while driving, looked at before anything is sent; and the floating button follows at once. */
    @Test fun notWhileDrivingAndTheButtonFollows() {
        val code = File("src/main/java/org/oceanlive/nova/icc/CoastPlayOff.kt").readText().substringAfter("fun set(")
        assertTrue(code.indexOf("if (off && Driving.knownDriving(") in 0 until code.indexOf("LocalAdb.exec(")); assertTrue("BackButtonService.coastPlayChanged()" in code)
        val service = File("src/main/java/org/oceanlive/nova/icc/BackButtonService.kt").readText()
        assertTrue("s.refreshSwapButton()" in service.substringAfter("fun coastPlayChanged()").substringBefore("\n"))
        assertTrue("ACTION_PACKAGE_CHANGED" in service); assertTrue("takeIf { it.enabled }" in File("src/main/java/org/oceanlive/nova/icc/CoastPlaySwap.kt").readText().substringAfter("fun genuine("))
        assertTrue("CoastPlaySwap.installed(packageManager) != null" in service.substringAfter("private fun refreshSwapButton()").substringBefore("\n    }\n"))
    }
}
