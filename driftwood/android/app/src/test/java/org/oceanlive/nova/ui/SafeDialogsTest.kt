package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Dialogs never open as a window outside an activity (ui/SafeDialogs.kt): the policy, and source checks that keep every
 * screen on the safe wrappers and every overlay Compose host marked as one.
 */
class SafeDialogsTest {
    @Test fun windowsOnlyInAnActivity() {
        assertTrue(DialogPolicy.windowed(preview = false, hostAllows = true, activity = true))
        assertFalse(DialogPolicy.windowed(preview = false, hostAllows = true, activity = false))   // the floating Driftwood
        assertFalse(DialogPolicy.windowed(preview = false, hostAllows = false, activity = true))   // an overlay host
        assertFalse(DialogPolicy.windowed(preview = false, hostAllows = false, activity = false))
        assertTrue(DialogPolicy.windowed(preview = true, hostAllows = false, activity = false))     // screenshots
    }

    private val src = File("src/main/java/org/oceanlive/nova")
    private fun kt() = src.walkTopDown().filter { it.isFile && it.extension == "kt" }

    private val raw = Regex("""(?<![A-Za-z0-9_.])(?:androidx\.compose\.(?:\w+\.)+)?(AlertDialog|Dialog|DropdownMenu|ModalBottomSheet|Popup)\s*\(""")

    @Test fun catchesQualifiedCallsWithoutMatchingSafeWrappers() {
        assertTrue(raw.containsMatchIn("androidx.compose.material3.AlertDialog("))
        assertTrue(raw.containsMatchIn("androidx.compose.ui.window.Dialog ("))
        assertTrue(raw.containsMatchIn("AlertDialog("))
        assertFalse(raw.containsMatchIn("NovaAlertDialog("))
    }

    /** Material's AlertDialog / Compose's Dialog / DropdownMenu called directly: a crash waiting in an overlay window. */
    @Test fun noScreenOpensARawDialogWindow() {
        // allowed: the wrappers themselves; bb/ is views (safeShow there). Not dog mode: its Climate card asks in the
        // floating Driftwood too
        val allowed = setOf("SafeDialogs.kt")
        val offenders = kt().filter { it.name !in allowed && "/bb/" !in it.path.replace('\\', '/') }
            .flatMap { f -> f.readLines().mapIndexedNotNull { i, l ->
                val code = l.substringBefore("//")
                if (raw.containsMatchIn(code) && !code.trimStart().startsWith("*")) "${f.name}:${i + 1}: ${l.trim()}" else null
            } }.toList()
        assertEquals("use NovaAlertDialog / NovaDialog / NovaDropdownMenu (ui/SafeDialogs.kt)", emptyList<String>(), offenders)
    }

    /** Every ComposeView added to the window manager says it has no activity under it. */
    @Test fun everyOverlayComposeHostDisallowsDialogWindows() {
        val hosts = kt().filter { f -> f.readText().contains("ComposeView(") }.toList()
        assertTrue(hosts.map { it.name }.toSet().containsAll(setOf("DriveOverlay.kt", "QuickStrip.kt", "VoiceOverlay.kt")))
        for (f in hosts) assertTrue("${f.name}: provide LocalDialogsAllowed false", f.readText().contains("LocalDialogsAllowed provides false"))
    }

    /** The dashboard's view dialogs all go through safeShow (a refused window logs, never crashes). */
    @Test fun dashboardDialogsAreGuarded() {
        val bb = File(src, "bb/BbDashboard.kt").readLines()
        val raw = bb.withIndex().filter { (_, l) -> Regex("""\b(d|dialog|dlg)\.show\(\)""").containsMatchIn(l) && "safeShow" !in l && "try { d.show()" !in l }
        assertEquals(emptyList<String>(), raw.map { "${it.index + 1}: ${it.value.trim()}" })
    }

    @Test fun safeStartNoticeText() {
        assertEquals("Driftwood restarted after repeated crashes - some features paused", SAFE_START_TEXT)
    }
}
