package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Only the launcher and the driver display may say they're safe while driving; the video screens never do. */
class DistractionOptimizedTest {
    @Test fun onlyTheDrivingSafeScreensAreMarked() {
        val f = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml")).first { it.exists() }
        val xml = f.readText()
        val marked = Regex("""<activity\b(?:(?!</activity>|<activity\b).)*?distractionOptimized""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).map { Regex("""android:name="([^"]+)"""").find(it.value)!!.groupValues[1] }.toSet()
        assertEquals(setOf(".ui.MainActivity", ".cluster.ClusterActivity"), marked)
    }
}
