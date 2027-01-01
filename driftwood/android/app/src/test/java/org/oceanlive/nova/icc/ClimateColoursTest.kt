package org.oceanlive.nova.icc

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.ui.DEEP_SEA
import org.oceanlive.nova.ui.MyLook
import org.oceanlive.nova.ui.NovaLook
import org.oceanlive.nova.ui.NovaLooks
import org.oceanlive.nova.ui.SEA_FOAM
import org.oceanlive.nova.ui.StripFill
import org.oceanlive.nova.ui.contrast
import org.oceanlive.nova.ui.over

/** The climate strip's and panel's colours: Driftwood's teal, each other look's own, and white readable on all of them. */
class ClimateColoursTest {
    private val looks: List<NovaLook> = NovaLooks.all + NovaLooks.Galaxy + NovaLooks.Driftwood.after(true) + NovaLooks.Stock.after(true)

    /** A theme of the driver's own: any bar, highlight and words, on a dark theme and on a light one. */
    @Test fun anyBarOfOnesOwnReads() {
        val some = listOf(null, 0x000000, 0xFFFFFF, 0x808080, 0xFF0000, 0x00FF00, 0x0000FF, 0xFFFF00, 0x00FFFF, 0xFF00FF, 0x0B4F6C, 0x7A1414)
        for (ground in listOf(null, 0xFFFFFF, 0x000000)) for (accent in listOf(null, 0x1D6F86, 0xFFFF00, 0x000000)) for (bar in some) for (lit in some) for (ink in listOf(null, 0x000000, 0xFF0000, 0x5CE1E6)) for (fill in StripFill.entries) {
            val c = ClimateColours.of(MyLook("a", "A", "Ocean", accent = lit ?: accent, ground = ground, strip = bar, stripInk = ink, stripText = ink, stripFill = fill).look())
            val what = listOf(ground, accent, bar, lit, ink).joinToString { it?.let { x -> "%06X".format(x) } ?: "-" } + " $fill"
            for (b in listOf(c.end, c.mid)) {
                assertTrue("$what: white ${contrast(Color.White, b)}", contrast(Color.White, b) >= 5.4); assertTrue("$what: words ${contrast(c.ink, b)}", contrast(c.ink, b) >= 4.5)
            }
            val glow = c.onFill.copy(alpha = ClimateColours.GLOW_ALPHA / 255f).over(c.mid)
            assertTrue("$what: white on the glow", contrast(Color.White, glow) >= 3.8); assertTrue("$what: words on the glow", contrast(c.ink, glow) >= 3.0)
            assertTrue("$what: words on a lit tile", contrast(c.onText, c.onFill) >= 4.5); assertTrue("$what: lit stands out ${contrast(c.onFill, c.mid)}", contrast(c.onFill, c.mid) >= 2.0)
            assertTrue("$what: white on a note", contrast(Color.White, c.note) >= 7.0)
        }
    }

    /** Each design of the bar, in its own colours and in any others: numbers, what is off, what is on, and white on the light behind it. */
    @Test fun everyDesignReads() {
        val some = listOf(null, 0x000000, 0xFFFFFF, 0x808080, 0xFF0000, 0x0000FF, 0xFFFF00, 0x7A1414)
        for (d in StripDesign.entries.drop(1)) for (bar in some) for (lit in some) for (ink in some) for (fill in StripFill.entries) {
            val c = ClimateColours.of(MyLook("a", "A", "Ocean", accent = lit, strip = bar, stripInk = ink, stripText = ink?.xor(0xFFFFFF), stripFill = fill, stripDesign = d).look())
            val what = "$d " + listOf(bar, lit, ink).joinToString { it?.let { x -> "%06X".format(x) } ?: "-" } + " $fill"
            for (b in listOf(c.end, c.mid)) { assertTrue("$what: numbers", contrast(c.ink, b) >= 4.5); assertTrue("$what: icons", contrast(c.icon, b) >= 4.5); assertTrue("$what: what is off", contrast(c.quiet!!, b) >= 4.5) }
            assertTrue("$what: on a lit tile", contrast(c.onText, c.onFill) >= 4.5)
            assertTrue("$what: white on the light", contrast(Color.White, c.light.copy(alpha = ClimateColours.LIGHT_ALPHA).over(c.mid)) >= 3.9)
            for (x in listOf(c.ink, c.icon)) assertTrue("$what: on the light", contrast(x, c.light.copy(alpha = ClimateColours.LIGHT_ALPHA).over(c.mid)) >= 3.0)
            if (d == StripDesign.INDEX || d == StripDesign.NOCTURNE) assertTrue("$what: lit words", contrast(c.onFill, c.mid) >= 4.5)
        }
        // as it comes, a design has its own ground and words, and what is on the theme's accent
        val c = ClimateColours.of(MyLook("a", "A", "Ocean", accent = 0xF2C14E).withStrip(StripDesign.SLATE).look())
        assertEquals(listOf(Color(0xFF15171A), Color(0xFF15171A), Color(0xFFF2C14E), Color(0xFFF4F6F7), Color(0xFFA2A8AE)), listOf(c.end, c.mid, c.onFill, c.ink, c.quiet))
    }

    /** The design without icons has a word for every place, and says what is on in it. */
    @Test fun everyPlaceHasAWord() {
        val r = ClimatePages.Readings(driverT = 21.0, fan = 3, volume = 12, volumeMax = 30, seats = mapOf(true to 2), airflow = 2)
        fun words(page: Int, r: ClimatePages.Readings) = ClimatePages.page(page).map { stripWords(it, ClimatePages.look(it, r, false), r) }
        assertEquals(listOf("21°", "Fan 3", "Defrost", "Climate", "Rear defrost", "Vol 12"), words(ClimatePages.CLIMATE, r).dropLast(1))
        assertEquals(listOf("Seat 2", "Wheel heat", "A/C", "Auto", "Climate", "Max A/C", "Recirculate", "Face and feet", "Seat"), words(ClimatePages.COMFORT, r))
        assertEquals("Fan off", words(ClimatePages.CLIMATE, r.copy(fanOff = true))[1])
        assertEquals(listOf("21°", "Fan 3", "Max A/C", "Climate", "Auto", "Vol 12"), words(ClimatePages.ADJUST, r).dropLast(1))
        assertEquals("Muted", words(ClimatePages.CLIMATE, r.copy(muted = true))[5])
        for (p in 0 until ClimatePages.PAGES) for (w in words(p, ClimatePages.Readings())) assertTrue(w.isNotBlank())
    }

    /** Stock's strip is the car's own greys with its pale periwinkle, and dark by day too, as the car's strip is. */
    @Test fun stockIsTheCarsGreys() {
        val day = ClimateColours.of(NovaLooks.Stock)
        assertEquals(Color(0xFF232426), day.end); assertEquals(Color(0xFF2F3033), day.mid); assertEquals(Color(0xFF434546), day.note)
        assertEquals(Color(0xFFA4ABD6), day.onFill); assertEquals(Color.Black, day.onText)
        val night = ClimateColours.of(NovaLooks.Stock.after(true))
        assertEquals(listOf(day.end, day.mid, day.onFill, day.onText, day.note), listOf(night.end, night.mid, night.onFill, night.onText, night.note))
    }

    @Test fun driftwoodIsTealNotBlue() {
        val day = ClimateColours.of(NovaLooks.Driftwood)
        val night = ClimateColours.of(NovaLooks.Driftwood.after(true))
        assertEquals(DEEP_SEA, day.end); assertEquals(SEA_FOAM, day.onFill); assertEquals(SEA_FOAM, night.onFill)
        assertNotEquals(day.mid, night.mid)
        for (c in listOf(day.end, day.mid, night.end, night.mid)) {
            assertTrue("green is close to blue, and red far below", c.green > c.blue * .7f && c.red < c.green * .5f)
        }
    }

    @Test fun whiteReadsOnTheWholeBarInEveryLook() {
        for (l in looks) {
            val c = ClimateColours.of(l)
            for (k in 0..10) {
                val bar = lerp(c.end, c.mid, k / 10f)
                assertTrue("${l.name}: white on the bar ${contrast(Color.White, bar)}", contrast(Color.White, bar) >= 4.5)
                // the panel: its faint sheen, a tile's fill and the slightly faded words on them
                val tile = Color.White.copy(alpha = .06f).over(Color.White.copy(alpha = .05f).over(bar))
                val words = Color.White.copy(alpha = .92f).over(tile)
                assertTrue("${l.name}: quiet words on a tile ${contrast(words, tile)}", contrast(words, tile) >= 4.0)
            }
            // the strip's lit places: white on the middle of the glow, large and bold there (3:1 is the least for that)
            val glow = c.onFill.copy(alpha = ClimateColours.GLOW_ALPHA / 255f).over(lerp(c.end, c.mid, .7f))
            assertTrue("${l.name}: white on the glow ${contrast(Color.White, glow)}", contrast(Color.White, glow) >= 3.8)
            assertTrue("${l.name}: words on a lit tile", contrast(c.onText, c.onFill) >= 4.5)
            assertTrue("${l.name}: a lit tile stands out from the bar", contrast(c.onFill, c.mid) >= 2.0)
            assertTrue("${l.name}: white on a note", contrast(Color.White, c.note) >= 7.0)
        }
    }
}
