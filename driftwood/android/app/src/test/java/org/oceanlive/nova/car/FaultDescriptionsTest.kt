package org.oceanlive.nova.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** Driftwood's fault-code lookup: the served format, typed codes, and that it never talks to the car. */
class FaultDescriptionsTest {
    @Test fun aHalfWrittenListIsReplacedNotKept() {
        val dir = java.nio.file.Files.createTempDirectory("faults").toFile()
        try {
            val f = File(dir, "faults.json")
            FaultDescriptions.save(f, served)
            assertEquals(2, FaultDescriptions.read(f).size)
            assertEquals(listOf("faults.json"), dir.list()!!.toList())     // no .tmp left
            f.writeText(served.take(served.length / 2))
            assertEquals(0, FaultDescriptions.read(f).size)
            assertEquals(false, f.exists())
        } finally { dir.deleteRecursively() }
    }

    // The shape the hardware server serves (made-up wording; the real list is not in this repo).
    private val served = """
        {"dtcLabels": {
          "U1A0087": {"name": "Example module: no messages from the gateway", "ecu": "PVIU",
                      "causes": ["Loose connector"], "steps": ["Check the connector"], "impact": "Solar charging may stop.",
                      "source": "community-fisker-dtc", "rank": 2},
          "P0A0D": {"name": "Example base code", "ecu": "VCU", "causes": [], "steps": [], "impact": ""},
          "junk": {"name": "not a code"},
          "C1B0001": {"ecu": "ABS"}
        }}
    """.trimIndent()

    @Test fun readsTheServedFormat() {
        val t = FaultDescriptions.parse(served)!!
        assertEquals(setOf("U1A0087", "P0A0D"), t.keys)
        val e = t.getValue("U1A0087")
        assertEquals("Example module: no messages from the gateway", e.name)
        assertEquals("PVIU", e.module)
        assertEquals(listOf("Loose connector"), e.causes)
        assertEquals(listOf("Check the connector"), e.steps)
        assertEquals("Solar charging may stop.", e.impact)
        assertNull(t.getValue("P0A0D").impact)
    }

    @Test fun nothingUsableIsNull() {
        assertNull(FaultDescriptions.parse("<html>Not found</html>"))
        assertNull(FaultDescriptions.parse("{\"error\": \"not yet\"}"))
        assertNull(FaultDescriptions.parse(""))
    }

    @Test fun typedCodes() {
        val t = FaultDescriptions.parse(served)!!
        assertEquals("U1A0087", FaultDescriptions.lookup(t, " u1a0-087 ")?.code)
        assertEquals("P0A0D", FaultDescriptions.lookup(t, "P0A0D00")?.code)   // falls back to the 5-character base
        assertNull(FaultDescriptions.lookup(t, "U1A0088"))
        assertNull(FaultDescriptions.normalize("hello"))
        assertNull(FaultDescriptions.normalize("X123456"))
        assertEquals("B1234AB", FaultDescriptions.normalize("b1234ab"))
    }

    @Test fun comesFromTheHardwareServer() =
        assertEquals("https://hardware.oceanlive.org/api/dtc-catalog", FaultDescriptions.URL)

    /** Lookup only: no OBD or VHAL class is used, so nothing can reach the car from here. */
    @Test fun neverTalksToTheCar() {
        val dir = listOf("src/main/java/org/oceanlive/nova", "app/src/main/java/org/oceanlive/nova").map(::File).first { it.isDirectory }
        for (f in listOf("car/FaultDescriptions.kt", "ui/FaultLookup.kt")) {
            val text = File(dir, f).readText()
            for (bad in listOf("nova.obd", "VhalBridge", "Elm", "HeadUnit", "CarControls")) {
                assertEquals("$f uses $bad", false, text.contains(bad))
            }
        }
    }
}
