package org.oceanlive.nova.road

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The Road view only reads: its sources never call a bridge write nor build a SET command (like obd/ReadOnlyTest). */
class RoadReadOnlyTest {
    private val sources: List<File> by lazy {
        File("src/main/java/org/oceanlive/nova/road").listFiles()!!.filter { it.extension == "kt" } +
            File("src/main/java/org/oceanlive/nova/ui/RoadScreen.kt")
    }

    @Test fun noWritesAnywhere() {
        assertTrue(sources.size >= 8)
        for (f in sources) {
            val code = f.readText()
            for (bad in listOf("VhalBridge.write", ".writeProp", "writeProp(", "writeClimate", "WriteRules.propCommand",
                    "WriteRules.command", "SETI", "SETF", "SETG", "SETB", "VhalRemote"))
                assertFalse("${f.name} contains $bad", code.contains(bad))
            // the only bridge calls are reads and the availability check
            Regex("""VhalBridge\.(\w+)""").findAll(code).map { it.groupValues[1] }.forEach { m ->
                assertTrue("${f.name}: VhalBridge.$m", m in setOf("readAdasView", "readAdasViewBatch", "readBatch", "ADAS_MAX_BATCH", "available", "availableCached", "Result", "MIN_GAP_MS"))
            }
        }
    }

    /** The ADAS read exception is the Road view's alone: no other source reads through it or looks its entries up. */
    @Test fun theAdasExceptionIsOnlyUsedByTheRoadView() {
        val root = File("src/main/java")
        val all = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(all.size > 50)
        for (f in all) {
            val rel = f.relativeTo(root).path.replace(File.separatorChar, '/')
            val code = f.readText()
            val road = rel.startsWith("org/oceanlive/nova/road/")
            val bridge = rel == "org/oceanlive/nova/icc/VhalBridge.kt" || rel == "org/oceanlive/nova/icc/VhalProps.kt"
            for (k in listOf("readAdasView", "readAdasViewBatch", "ADAS_VIEW", "adasViewByName", "adasViewById", "adasViewCommand",
                    "adasViewBatchCommands", "ADAS_MAX_BATCH"))
                if (code.contains(k)) assertTrue("$rel uses $k", road || bridge)
        }
    }
}
