package org.oceanlive.nova.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Harmless pages work in any gear: a car whose gear can't be read is never "in Park", so a gate there would never open. */
class NoParkGateTest {
    @Test fun thesePagesAskForNoPark() {
        val gate = Regex("""\bparked\b|rememberParked|"[^"]*\b[Ii]n Park\b""")
        val held = listOf("ui/AppsArrange.kt", "ui/MusicAppsRow.kt", "ui/ProfileUi.kt", "ui/DriverKnown.kt", "ui/CopilotSettings.kt", "ui/HomeWork.kt", "nav/NavPlaces.kt",
            "ui/AutoBrightnessSettings.kt", "ui/BluetoothPanel.kt", "ui/CarHealthPage.kt", "icc/CoastPlayOff.kt", "icc/FiskerLauncher.kt", "icc/ScreenRotation.kt").flatMap { f ->
            File("src/main/java/org/oceanlive/nova", f).readLines().filter { gate.containsMatchIn(it) }.map { "$f: ${it.trim()}" }
        }
        assertEquals(emptyList<String>(), held)
    }
}
