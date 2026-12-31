package org.oceanlive.nova.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Material's bar draws a dot at its end and a gap before the rest: on a download it looks like a mistake. */
class ProgressBarsTest {
    @Test fun aSongsLineMovesInSmallSteps() {
        assertEquals(250L, songStepMs(200_000)); assertEquals(500L, songStepMs(400_000)); assertEquals(1000L, songStepMs(3_600_000)); assertEquals(250L, songStepMs(0))
    }

    @Test fun noBarHasMaterialsDotAtItsEnd() {
        val call = Regex("""LinearProgressIndicator\(\s*([^\n]*\n?[^\n]*)""")
        val bad = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            call.findAll(f.readText()).map { it.groupValues[1] }.filter { "progress = {" in it && "drawStopIndicator = {}" !in it }.map { f.name }
        }.toList()
        assertEquals(emptyList<String>(), bad)
    }
}
