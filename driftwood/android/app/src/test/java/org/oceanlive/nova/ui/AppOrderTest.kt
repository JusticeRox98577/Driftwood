package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.AppOrder.Arranged

/** The driver's own order of the apps: stars first, hidden ones out, and nobody locked out of what the car needs. */
class AppOrderTest {
    private val apps = listOf("a.browser", "b.calendar", "c.maps", "d.music", "e.podcasts", "com.android.settings", "com.coastplay", "cn.manstep.phonemirrorBox")
    private fun grid(a: Arranged) = AppOrder.grid(apps, a) { it }

    @Test fun starredFirstInTheirOrderTheRestAsBefore() {
        assertEquals(apps, grid(Arranged()))
        assertEquals(listOf("d.music", "b.calendar") + (apps - "d.music" - "b.calendar"), grid(Arranged(listOf("d.music", "b.calendar"))))
        assertEquals(apps - "a.browser" - "c.maps", grid(Arranged(hidden = setOf("a.browser", "c.maps"))))
        // the list to arrange them in has them all
        assertEquals(listOf("e.podcasts") + (apps - "e.podcasts"), AppOrder.all(apps, Arranged(listOf("e.podcasts"), setOf("a.browser"))) { it })
        // two pictures of one app stay together
        assertEquals(listOf("x" to 1, "x" to 2, "a" to 0), AppOrder.grid(listOf("a" to 0, "x" to 1, "x" to 2), Arranged(listOf("x"))) { it.first })
    }

    @Test fun starsAndEyes() {
        val one = AppOrder.star(Arranged(hidden = setOf("a")), "a")!!
        assertEquals("a star brings it back", Arranged(listOf("a")), one)
        assertEquals("hidden takes the star", Arranged(hidden = setOf("a")), AppOrder.hide(one, "a")); assertEquals(Arranged(), AppOrder.star(one, "a"))
        assertEquals(Arranged(), AppOrder.hide(Arranged(hidden = setOf("a")), "a"))
        val full = (1..AppOrder.MOST_FIRST).fold(Arranged()) { a, i -> AppOrder.star(a, "app$i")!! }
        assertEquals((1..AppOrder.MOST_FIRST).map { "app$it" }, full.first); assertNull(AppOrder.star(full, "one more")); assertEquals(AppOrder.MOST_FIRST - 1, AppOrder.star(full, "app3")!!.first.size)
    }

    @Test fun whatTheCarNeedsIsNeverHidden() {
        for (p in listOf("com.android.settings", "com.android.vending", "com.coastplay", "com.coastplay.hudtest", "cn.manstep.phonemirrorBox", "org.oceanlive.nova")) {
            assertTrue(p, AppOrder.stays(p)); assertNull(p, AppOrder.hide(Arranged(), p))
            // also when the saved list says so (it may be from another car, or an older Driftwood)
            assertEquals(listOf(p), AppOrder.grid(listOf(p), Arranged(hidden = setOf(p))) { it })
            assertEquals(Arranged(listOf(p)), AppOrder.star(Arranged(), p))
        }
        assertFalse(AppOrder.stays("com.spotify.music"))
    }

    @Test fun goneAppsLeaveAndNewOnesAreNeverHidden() {
        val a = Arranged(listOf("d.music", "gone"), setOf("a.browser", "also.gone"))
        val clean = AppOrder.clean(a, apps.toSet())
        assertEquals(Arranged(listOf("d.music"), setOf("a.browser")), clean)
        // put on the car again: a new app
        assertTrue("also.gone" in AppOrder.grid(apps + "also.gone", clean) { it })
        assertEquals("the list couldn't be read: nothing is forgotten", a, AppOrder.clean(a, emptySet()))
    }

    @Test fun savedAsText() {
        assertEquals(listOf("b", "a"), AppsArranged.first("b,a,,b")); assertTrue(AppsArranged.first(null).isEmpty() && AppsArranged.first("").isEmpty())
        assertEquals(AppOrder.MOST_FIRST, AppsArranged.first((1..20).joinToString(",")).size)
        // closing works on the car's own screen in any gear, arranging in Park
        assertTrue(holdDoes(icc = true, parked = false) && holdDoes(icc = false, parked = true)); assertFalse(holdDoes(icc = false, parked = false))
    }

    /** Only in Park: the page goes away with the gear, and the menu has no "Hide" on the road. */
    @Test fun nothingArrangedWhileDriving() {
        val code = java.io.File("src/main/java/org/oceanlive/nova/ui/AppsArrange.kt").readText()
        assertTrue("LaunchedEffect(parked) { if (!parked) onAway() }" in code)
        assertTrue(code.indexOf("if (parked) {") in 0 until code.indexOf("\"Show first\") {"))
    }
}
