package org.oceanlive.nova.road.radar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The owner's Road view is display only: its sources never touch the vehicle-data bridge, the property catalog or the
 * ADAS exception, and never write anything to the car (it draws the scene the read-only Road view already has).
 */
class RadarReadOnlyTest {
    private val sources: List<File> by lazy {
        val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val n = File(base, "org/oceanlive/nova")
        (File(n, "road/radar").listFiles()!!.toList() + File(n, "ui/radar").listFiles()!!.toList() +
            listOf(File(n, "ui/RadarScreen.kt"), File(n, "icc/MiniRadarOverlay.kt"), File(n, "OwnerPreview.kt")))
            .filter { it.extension == "kt" }
    }

    @Test fun displayOnly() {
        assertTrue(sources.size >= 9)
        for (f in sources) {
            val code = f.readText()
            for (bad in listOf("VhalBridge", "VhalProps", "VhalRemote", "ADAS_VIEW", "adasView", "readAdasView", "WriteRules",
                    "writeProp", "writeClimate", "SETI", "SETF", "SETB", "LocalAdb", "Cruise", "ObdLink", "Obd."))
                assertFalse("${f.name} contains $bad", code.contains(bad))
        }
    }
}
