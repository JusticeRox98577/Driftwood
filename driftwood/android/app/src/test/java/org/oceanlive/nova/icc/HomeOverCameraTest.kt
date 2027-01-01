package org.oceanlive.nova.icc

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The car's Home button, the climate strip and quick settings bring Driftwood up: never over the reversing camera, also standing still. */
class HomeOverCameraTest {
    private fun src(f: String) = File("src/main/java/org/oceanlive/nova/$f").readText()

    @Test fun reverseIsLookedAtBeforeAnythingComesUp() {
        val show = src("icc/BackButtonService.kt").substringAfter("fun showNovaAnywhere(").substringBefore("?: false")
        assertTrue(show.indexOf("s.reversing()") in 0 until show.indexOf("s.openNova("))
        val overlay = src("icc/BackButtonService.kt").substringAfter("private fun showOverlay() {").substringBefore("DriveOverlay.show(this)")
        assertTrue("and the floating window waits there too", "if (reversing()) {" in overlay)
        val open = src("ui/DockStrip.kt").substringAfter("internal fun openDriftwoodAt(").substringBefore("\n}")
        assertTrue(open.indexOf("Driving.reversing(") in 0 until open.indexOf("NovaLaunch.start("))
    }
}
