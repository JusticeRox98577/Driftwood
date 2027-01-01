package org.oceanlive.nova.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** A search is never held back by the gear: a car whose gear can't be read is never "in Park", and its searches never worked. */
class SearchAnyGearTest {
    @Test fun noSearchWaitsForPark() {
        val main = File("src/main/java/org/oceanlive/nova")
        val held = listOf("nav/ui/NavigateScreen.kt", "ui/RouteScreen.kt", "ui/HelpScreen.kt", "ui/SettingsSearch.kt", "ui/AppsScreen.kt", "ui/StockMediaApps.kt").flatMap { f ->
            File(main, f).readLines().filter { l -> ("StockSearch(" in l || "OutlinedTextField(" in l || "query = \"\"" in l) && "parked" in l }.map { "$f: ${it.trim()}" }
        }
        assertEquals(emptyList<String>(), held)
        assertEquals(emptyList<String>(), main.walkTopDown().filter { it.extension == "kt" && it.readLines().any { l -> Regex("\"[^\"]*(Search|Type)[^\"]* in Park").containsMatchIn(l) } }.map { it.name }.toList())
    }
}
