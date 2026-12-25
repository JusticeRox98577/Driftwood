package org.oceanlive.nova.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.charge.LatLon
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.route.Place
import org.oceanlive.nova.route.RoutePrefs
import org.oceanlive.nova.ui.HomeWork
import org.oceanlive.nova.ui.RouteText
import java.io.File

/** What leads to a place (a charger, a planned trip, Home and Work), and the saved places by their names. */
class GoToPlacesTest {
    private val maps = listOf(null, "Google Maps")

    /** Signed in or not, Navigate there, hidden or not on this device, a maps app or none. */
    @Test fun theButtonsBesideACharger() {
        fun texts(offered: Boolean, shown: Boolean, signedIn: Boolean, maps: String?) = GoWays(offered, shown, signedIn, maps).buttons().map { it.text }
        assertEquals(listOf("Go", "Open in Google Maps"), texts(true, true, true, "Google Maps"))
        assertEquals(listOf("Go"), texts(true, true, true, null))
        // it can't work here: the button of before, or what would make it work
        for (w in listOf(GoWays(true, true, false, "Google Maps"), GoWays(true, false, true, "Google Maps"), GoWays(false, false, false, "Google Maps")))
            assertEquals("$w", listOf(GoButton(GoKind.MAPS, "Navigate", true)), w.buttons())
        assertEquals(listOf("Sign in to navigate"), texts(true, true, false, null)); assertEquals(listOf("Turn on Navigate"), texts(true, false, true, null)); assertEquals(emptyList<String>(), texts(false, false, false, null))
        for (o in listOf(true, false)) for (s in listOf(true, false)) for (i in listOf(true, false)) for (m in maps) {
            val w = GoWays(o, s, i, m); val b = w.buttons()
            assertEquals("$w", w.own, b.any { it.kind == GoKind.GO }); assertTrue("$w: one main button, the first", b.isEmpty() || b.first().main && b.count { it.main } == 1)
            assertTrue("$w: no maps app, no button for it", m != null || b.none { it.kind == GoKind.MAPS })
        }
    }

    @Test fun theButtonsUnderAPlan() {
        val own = GoWays(true, true, true, "Waze"); val signedOut = GoWays(true, true, false, "Waze")
        // never into a trip the battery can't finish
        for (w in listOf(own, signedOut, GoWays())) for (stops in listOf(true, false))
            assertEquals(listOf(RouteText.Act.CHARGERS to "Find a fast charger"), RouteText.buttons(w, feasible = false, stops).map { it.act to it.text })
        for (stops in listOf(true, false)) assertEquals(listOf(GoKind.GO to "Go", GoKind.MAPS to "Open in Waze"), RouteText.buttons(own, true, stops).map { it.kind to it.text })
        // as before: a maps app doesn't know the plan's stops
        assertEquals(listOf("Navigate to stop 1", "Navigate to destination"), RouteText.buttons(signedOut, true, true).map { it.text })
        assertEquals(listOf("Navigate"), RouteText.buttons(signedOut, true, false).map { it.text })
        assertEquals(listOf("Sign in to navigate"), RouteText.buttons(GoWays(true, true, false, null), true, true).map { it.text })
    }

    /** In Park the route waits for Start; on the road, or with no gear read, it starts by itself with Cancel. */
    @Test fun whenItStartsByItself() {
        for (g in Gear.entries) assertEquals("$g", g != Gear.P, NavHandoff.startsByItself(Vehicle(g, 0, true)))
        assertTrue(NavHandoff.startsByItself(null))
        val go = File("src/main/java/org/oceanlive/nova/nav/NavHandoff.kt").readText().substringAfter("fun go(").substringBefore("\n    }\n")
        assertTrue("the place's own name and position", "NavPlace(label, \"\", lat, lon)" in go && "autoStart = byItself" in go)
    }

    // ---- saved places ----

    private val here = LatLon(33.60, -117.90)
    private fun place(name: String, lat: Double, lon: Double = -117.9) = NavPlace(name, "", lat, lon)

    @Test fun byItsName() {
        val saved = listOf(place("home ", 33.70), place("Starbucks", 34.0), place("Starbucks", 33.61), place("Gym", 33.65))
        assertEquals("home ", NavPlaces.named(saved, "Home", here)!!.place.name); assertEquals(11.1, NavPlaces.named(saved, "Home", here)!!.km!!, .1)
        // two with one name: the nearer one, and it says so
        NavPlaces.named(saved, "starbucks", here)!!.let { assertEquals(33.61, it.place.lat, 0.0); assertTrue(it.others) }
        NavPlaces.named(saved, "starbucks", null)!!.let { assertEquals("the first while the car doesn't know where it is", 34.0, it.place.lat, 0.0); assertNull(it.km) }
        assertFalse(NavPlaces.named(saved, "Gym", here)!!.others); assertNull(NavPlaces.named(saved, "Work", here)); assertNull(NavPlaces.named(emptyList(), "Home", here))
    }

    @Test fun savingThisPlace() {
        val full = (1..RoutePrefs.MAX_FAVOURITES).map { Place("P$it", 10.0 + it, 0.0) }
        assertNull("nothing falls off the end", NavPlaces.with(full, "Home", here))
        assertEquals("the old Home makes way", RoutePrefs.MAX_FAVOURITES, NavPlaces.with(full.drop(1) + Place("HOME", 1.0, 1.0), "Home", here)!!.size)
        val list = NavPlaces.with(listOf(Place("12 Elm St", here.lat + .0002, here.lon), Place("Gym", 1.0, 1.0)), "Work", here)!!
        assertEquals("the same spot only gets the name", listOf("Work", "Gym"), list.map { it.name })
        // where the car stood stays in this car; a spot that was a favourite already is on a linked account as it is
        assertFalse(list[0].here); assertTrue(NavPlaces.with(emptyList(), "Home", here)!!.single().here); assertTrue(NavPlaces.with(listOf(Place("Home", 1.0, 1.0)), "Home", here)!!.single().here)
        val p = NavPlaces.with(emptyList(), "Home", here)!!.single(); assertEquals(p, Place.fromJson(p.toJson())); assertFalse("here" in Place("Gym", 1.0, 1.0).toJson().toString())
        // never over the other one
        assertEquals("Home", NavPlaces.already(listOf(Place("Home", here.lat, here.lon)), "Work", here)); assertNull(NavPlaces.already(listOf(Place("Home", here.lat, here.lon)), "Home", here))
        assertNull(NavPlaces.already(listOf(Place("Home", 1.0, 1.0)), "Work", here))
        // an old or a vague position isn't the front door
        assertNull(NavPlaces.tooVague(1_000, 8f)); assertNull(NavPlaces.tooVague(1_000, null)); assertNotNull(NavPlaces.tooVague(1_000, 900f)); assertNotNull(NavPlaces.tooVague(GpsStatus.FRESH_MS + 1, 8f)); assertNotNull(NavPlaces.tooVague(null, 8f))
        // Park only, asked again when it is saved
        val save = File("src/main/java/org/oceanlive/nova/nav/NavPlaces.kt").readText().substringAfter("fun saveHere(").substringBefore("\n    }\n")
        assertTrue(save.substringAfter("{").trim().startsWith("if (!parked) return Saved.Not(PARK_FIRST)"))
    }

    /** The pills on Home's "More": a saved one goes there, one that isn't is saved, in Park only. */
    @Test fun thePills() {
        val saved = listOf(place("Home", 33.70), place("Work", 33.65))
        HomeWork.of(saved, here, parked = false).let { assertEquals(listOf("Home", "Work"), it.pills.map { p -> p.text }); assertEquals("Home 6.9 mi away, Work 3.5 mi away", it.line(imperial = true)); assertTrue(it.unsaved.isEmpty()) }
        HomeWork.of(saved.take(1), here, parked = true).let { assertEquals(listOf("Home", "Save as Work"), it.pills.map { p -> p.text }); assertEquals(listOf("Work"), it.unsaved.map { p -> p.name }) }
        assertEquals("on the road only the saved one", listOf("Home"), HomeWork.of(saved.take(1), here, parked = false).pills.map { it.text })
        HomeWork.of(emptyList(), null, parked = true).let { assertEquals(2, it.unsaved.size); assertTrue(it.line(true).startsWith("Save this place")) }
        HomeWork.of(emptyList(), null, parked = false).let { assertTrue(it.pills.isEmpty()); assertTrue(it.line(true).startsWith("Park there once")) }
        assertEquals("One tap, and the way there starts", HomeWork.of(saved, null, parked = false).line(imperial = true))
        // signed out, and no maps app: said before the tap
        assertEquals("Going there needs the Ocean Live sign-in", HomeWork.of(saved, here, parked = true).line(true, signedOut = true)); assertTrue(HomeWork.of(emptyList(), here, parked = true).line(true, signedOut = true).startsWith("Save this place. Going needs"))
    }
}
