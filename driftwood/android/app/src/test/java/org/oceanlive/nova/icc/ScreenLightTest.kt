package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.AutoBrightnessText

/** "Automatic brightness" (icc/ScreenLight.kt): the curve, the driver's hand on it, and that it is slow, calm and never dark by mistake. */
class ScreenLightTest {
    private val look = ScreenLight.LOOK_MS

    @Test fun missingAccessIsVisibleEvenBeforeTheFirstLightReading() {
        val blocked = ScreenLightRunner.Shown(here = true, allowed = false)
        assertTrue(AutoBrightnessText.line(blocked).contains("Android"))
        assertTrue(AutoBrightnessText.line(blocked.copy(here = false)).startsWith("Fisker's launcher"))
        val seen = blocked.copy(seen = true, lux = 0, level = 85)
        assertTrue(!seen.works)
        assertNull(AutoBrightnessText.now(seen))
        assertTrue(seen.copy(allowed = true).works)
        assertTrue(AutoBrightnessText.now(seen.copy(allowed = true, level = 14))!!.contains("14 %"))
        assertTrue(!seen.copy(allowed = true, on = false).works)
    }

    @Test fun theCurve() {
        var before = 0.0
        for (lux in 0..30_000 step 10) { val l = ScreenLight.curve(ScreenLight.eye(lux.toDouble())); assertTrue("$lux", l >= before && l in 14.0..100.0); before = l }
        assertEquals(100.0, ScreenLight.curve(ScreenLight.eye(25_000.0)), 0.0)
        assertEquals(14.0, ScreenLight.curve(ScreenLight.eye(0.0)), 0.0)
        for (s in -200..200 step 10) for (lux in listOf(0, 50, 900, 20_000)) assertTrue(ScreenLight.level(ScreenLight.eye(lux.toDouble()), s) in ScreenLight.FLOOR..100)
        // the sign says nothing, junk nothing at all
        assertEquals(120, ScreenLight.lux("-120")); assertEquals(120, ScreenLight.lux("120.0")); assertNull(ScreenLight.lux("x")); assertNull(ScreenLight.lux(null))
        // more than the sensor can measure is no sun, but a number that says "not valid"
        assertEquals(25_400, ScreenLight.lux("25400")); for (n in listOf("25401", "25500", "32767", "65535", "65535.0", "-65535")) assertNull(n, ScreenLight.lux(n))
    }

    /** Parked in the sun, and in again where it is really dark: less at once, the rest once that is certain. */
    @Test fun inAgainInTheDark() {
        val f = ScreenLight.Follow(); f.look(20_000, 0); f.rest()
        val t = 9 * 3_600_000L
        val half = f.look(0, t)!!
        assertTrue("$half", half in 30..45)
        assertNull(f.look(0, t + look)); assertEquals(half, f.set)
        assertEquals(listOf(14), f.run(0, t + 2 * look, 5))
        // the sensor was only not up yet: back as soon as it is, also where the driver's own hand was last
        val g = ScreenLight.Follow(); g.look(20_000, 0); g.byHand(80); g.rest()
        assertTrue(g.look(0, t)!! < 45); assertEquals(80, g.look(20_000, t + look))
        // never brighter than it was, and nothing on a screen nobody knows
        val h = ScreenLight.Follow(); assertNull(h.look(0, t, shows = 20)); assertNull(ScreenLight.Follow().look(0, t)); assertEquals(half, ScreenLight.Follow().look(0, t, shows = 90))
        // in a tunnel the light is known: as before
        val k = ScreenLight.Follow(); k.look(20_000, t); assertNull(k.look(0, t + look))
    }

    /** Whatever the slider and the sensor say, the driver display can be read by day. */
    @Test fun theDriverDisplayNeverGetsDark() {
        for (l in -10..200) assertTrue(ScreenLight.driver(l) in 5..10)
        assertEquals(listOf(5, 5, 6, 10, 10), listOf(0, 50, 51, 91, 100).map { ScreenLight.driver(it) })
    }

    private fun ScreenLight.Follow.run(lux: Int?, from: Long, looks: Int): List<Int> = (0 until looks).mapNotNull { look(lux, from + it * look) }

    @Test fun atTheStartAtOnceThenSlowly() {
        val f = ScreenLight.Follow()
        assertEquals(100, f.look(20_000, 0))
        // a bridge over the road: one look in the shade changes little
        assertTrue(f.look(300, look).let { it == null || it >= 88 })
        // a tunnel: darker in small steps, and it gets there
        val from = f.set!!
        val down = f.run(30, 2 * look, 40)
        assertTrue("$down", (listOf(from) + down).zipWithNext().all { (a, b) -> a > b && a - b <= 8 }); assertTrue("$down", down.last() in 14..25)
        // its end: bright again within a few looks
        val up = f.run(20_000, 60 * look, 8)
        assertTrue("$up", up.last() >= 95)
    }

    @Test fun aFlickerIsNoChange() {
        val f = ScreenLight.Follow(); f.look(1_000, 0)
        assertEquals(emptyList<Int>(), (1..40).mapNotNull { f.look(if (it % 2 == 0) 950 else 1_060, it * look) })
    }

    @Test fun aLightThatIsNotKnownNeverDims() {
        val f = ScreenLight.Follow()
        assertEquals(emptyList<Int>(), f.run(null, 0, 20))
        f.look(20_000, 100_000)
        assertEquals("the reading is gone", emptyList<Int>(), f.run(null, 100_000 + look, 60))
        assertEquals(100, f.set)
        // 0 may only mean that nothing was measured yet
        val g = ScreenLight.Follow()
        assertNull(g.look(0, 0)); assertNull(g.look(0, look)); assertEquals("the sensor has woken up", 100, g.look(20_000, 2 * look))
        val h = ScreenLight.Follow()
        assertEquals("ten seconds of it are the dark", 14, h.run(0, 0, 5).single())
    }

    /** A sensor that reads 0 by day, or in other steps than lux: the screen, with the rear camera on it, stays easy to see. */
    @Test fun byDayItNeverGoesDarkByItself() {
        fun ScreenLight.Follow.day(lux: Int?, from: Long, looks: Int, day: Boolean = true) = (0 until looks).mapNotNull { look(lux, from + it * look, day = day) }
        for (lux in listOf(0, 1, 5, 60, 150)) {
            val f = ScreenLight.Follow(); f.look(20_000, 0, day = true)
            assertEquals("$lux", ScreenLight.DAY_LEVEL, f.day(lux, 100_000, 60).last())
            assertTrue("$lux", f.day(lux, 400_000, 60, day = false).let { it.isNotEmpty() && it.last() < ScreenLight.DAY_LEVEL })     // the sun is down
        }
        // bright light is as it was, and the driver's own slider goes lower
        assertEquals(60, ScreenLight.Follow().look(1_000, 0, day = true))
        val g = ScreenLight.Follow(); g.look(1_000, 0, day = true); g.byHand(20)
        assertEquals(emptyList<Int>(), g.day(1_050, look, 20)); assertEquals(20, g.set)
        assertTrue(g.day(0, 100_000, 60).all { it < ScreenLight.DAY_LEVEL })
        val u = ScreenLightRunner.Shown(here = true, seen = true, allowed = false)
        assertTrue(AutoBrightnessText.line(u).startsWith("Android doesn't let Driftwood")); assertEquals(AutoBrightnessText.line(u), AutoBrightnessText.alone(u, owner = false))
    }

    @Test fun theHandMovesTheWholeCurve() {
        val f = ScreenLight.Follow()
        assertEquals(60, f.look(1_000, 0))
        assertEquals(20, f.byHand(80))
        assertEquals("theirs stays in the same light", emptyList<Int>(), f.run(1_050, look, 20))
        val night = f.run(0, 100 * look, 60).last()
        assertEquals("brighter at night as well", 34, night)
        // kept: the next start begins with it
        assertEquals(80, ScreenLight.Follow(f.shift).look(1_000, 0))
        // turned down to nothing by day it still isn't dark by itself at night
        val g = ScreenLight.Follow(); g.look(20_000, 0); assertEquals(-ScreenLight.SHIFT, g.byHand(4))
        assertTrue(g.run(5, 100 * look, 60).all { it >= ScreenLight.FLOOR })
        // no light known: only the level itself is kept
        val n = ScreenLight.Follow(7); assertEquals(7, n.byHand(50)); assertEquals(50, n.set)
    }

    @Test fun theWords() {
        val on = ScreenLightRunner.Shown(on = true, here = true, seen = true, lux = 900, level = 58)
        assertEquals("Light 900 lux, screen 58 %", AutoBrightnessText.now(on)); assertNull(AutoBrightnessText.now(on.copy(on = false)))
        assertTrue(AutoBrightnessText.now(on.copy(lux = null))!!.contains("nothing gets darker"))
        assertTrue(AutoBrightnessText.line(on.copy(here = false)).startsWith("Fisker's launcher"))
        assertEquals("only the owner's own car", AutoBrightnessText.NOT_THERE, AutoBrightnessText.driver(on, owner = false, step = 7))
        assertNull(AutoBrightnessText.driver(on.copy(here = false), owner = false, step = 7))
        // no word promises the driver display where it doesn't follow
        assertTrue("The center screen follows" in AutoBrightnessText.line(on) && "screens" !in AutoBrightnessText.line(on))
        assertTrue(AutoBrightnessText.alone(on, owner = false).endsWith(AutoBrightnessText.NOT_THERE)); assertEquals(AutoBrightnessText.WHAT, AutoBrightnessText.alone(on, owner = true))
        assertTrue(AutoBrightnessText.alone(on.copy(here = false), owner = false).startsWith("Fisker's launcher"))
        for (step in listOf(7, null)) assertTrue(AutoBrightnessText.driver(on, owner = true, step = step)!!.contains("not tried in a car yet"))
    }
}
