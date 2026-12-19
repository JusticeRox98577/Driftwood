package org.oceanlive.nova

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A window added straight through WindowManager (an overlay, not an activity) is drawn in software unless its
 * LayoutParams ask for FLAG_HARDWARE_ACCELERATED: the manifest's hardwareAccelerated only reaches activity windows.
 * On the head unit that made every Driftwood overlay (floating Driftwood, climate strip, quick settings, floating
 * buttons, voice panel) slow to draw. Every overlay LayoutParams must carry the flag.
 */
class OverlayHardwareAccelTest {
    private val root = File("src/main/java/org/oceanlive/nova")

    @Test fun everyOverlayWindowIsHardwareAccelerated() {
        val missing = mutableListOf<String>()
        root.walkTopDown().filter { it.extension == "kt" }.forEach { f ->
            val lines = f.readLines()
            lines.forEachIndexed { i, line ->
                val creates = Regex("""^\s*WindowManager\.LayoutParams\.TYPE_(ACCESSIBILITY|APPLICATION)_OVERLAY,\s*$""").matches(line)
                if (creates) {
                    val flags = lines.getOrNull(i + 1).orEmpty()
                    if (!flags.contains("FLAG_HARDWARE_ACCELERATED")) missing += "${f.path}:${i + 2}"
                }
            }
        }
        assertTrue("overlay windows without FLAG_HARDWARE_ACCELERATED: $missing", missing.isEmpty())
    }
}
