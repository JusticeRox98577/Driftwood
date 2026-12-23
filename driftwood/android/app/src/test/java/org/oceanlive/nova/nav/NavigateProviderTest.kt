package org.oceanlive.nova.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NavigateProviderTest {
    /** An activity or a broadcast doesn't say who sent it: the only way in is call(), checked first. */
    @Test fun onlyTheCheckedCallTakesADestination() {
        val main = File("src/main")
        val manifest = File(main, "AndroidManifest.xml").readText()
        assertFalse(manifest.contains("NavigateActivity") || manifest.contains("action.NAVIGATE"))
        val call = File(main, "java/org/oceanlive/nova/nav/NavigateProvider.kt").readText().substringAfter("override fun call(")
        val check = call.indexOf("callerPackage(ctx.packageManager, Binder.getCallingUid())")
        assertTrue(check in 0 until call.indexOf("extras?."))
    }

    /** What is open or being planned stays, and the driver is told how to get on. */
    @Test fun nothingTheDriverHasOpenIsReplaced() {
        assertEquals("End this trip", NavHandoff.inTheWay(NavUi(phase = NavPhase.GUIDING)))
        assertNotNull("a route on the preview", NavHandoff.inTheWay(NavUi(phase = NavPhase.PREVIEW)))
        assertNotNull("one still being planned", NavHandoff.inTheWay(NavUi(phase = NavPhase.PLANNING)))
        assertNull(NavHandoff.inTheWay(NavUi(phase = NavPhase.IDLE)))
        assertNull(NavHandoff.inTheWay(NavUi(phase = NavPhase.ARRIVED)))
    }

    @Test fun aPositionOrASearch() {
        assertEquals(Destination("Ferry Building", 37.7955, -122.3937, null), Destination.of("Ferry Building", "1 Ferry Plaza", 37.7955, -122.3937))
        assertEquals(Destination("Home", null, null, "1 Main St"), Destination.of("Home", "1 Main St", null, null))
        assertEquals(Destination("Pier 39", null, null, "Pier 39"), Destination.of("Pier 39", null, null, null))
        assertEquals(Destination("Destination", 42.29, -85.58, null), Destination.of(null, "", 42.29, -85.58))
        // half a position, one off the globe and 0,0 are none
        assertEquals("1 Main St", Destination.of(null, "1 Main St", 42.0, null)!!.query)
        assertEquals("1 Main St", Destination.of(null, "1 Main St", 95.0, 200.0)!!.query)
        assertEquals("1 Main St", Destination.of(null, "1 Main St", Double.NaN, 1.0)!!.query)
        assertEquals("1 Main St", Destination.of(null, "1 Main St", 0.0, 0.0)!!.query)
        assertNull(Destination.of(null, null, null, null))
        assertNull(Destination.of(" \n", "\u0000", 0.0, 0.0))
    }

    @Test fun onlyAWholeCoordinatePairIsOne() {
        val d = Destination.of(null, "12, 34 Main St", null, null)!!
        assertNull(d.lat); assertEquals("12, 34 Main St", d.query)
        assertNull(Destination.of(null, "12, 34, 56", null, null)!!.lat)
        assertEquals(12.5, Destination.of(null, " 12.5, -34.25 ", null, null)!!.lat!!, 0.0)
        assertNull("off the globe: a search", Destination.of(null, "120, 34", null, null)!!.lat)
    }

    @Test fun textIsCleanedAndCut() {
        val long = Destination.of("n".repeat(100_000), "a".repeat(100_000), null, null)!!
        assertEquals(Destination.MAX_NAME, long.label.length)
        assertEquals(Destination.MAX_ADDRESS, long.query!!.length)
        assertEquals("an address alone is cut for the label too", Destination.MAX_NAME, Destination.of(null, "a".repeat(500), null, null)!!.label.length)
        assertEquals("Joe's Diner", Destination.clean("  Joe's\r\n\tDiner\u0007 ", 80))
        assertEquals("no hidden direction marks", "abc", Destination.clean("a\u202Eb\u200Bc\uFEFF", 80))
        assertEquals("never half a character", "a", Destination.clean("a\uD83D\uDE97", 2))
        assertEquals("Caf\u00E9 \u6771\u4EAC", Destination.clean("Caf\u00E9 \u6771\u4EAC", 80))
    }
}
