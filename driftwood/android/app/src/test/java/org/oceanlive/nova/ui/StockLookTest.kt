package org.oceanlive.nova.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.LiveCarData
import org.oceanlive.nova.icc.LiveCatalog
import kotlin.math.abs

/** The Stock look's own parts: its colours, the climate glow's stops, how a choice breaks into rows, and what is behind "More". */
class StockLookTest {
    /** What the theme picker says about it, and what About says about whose app this is, in every look. */
    @Test fun whoseItIs() {
        assertEquals("Laid out like the screen you know from the car", NovaLooks.Stock.description)
        val about = java.io.File("src/main/java/org/oceanlive/nova/ui/SettingsScreen.kt").readText().substringAfter("Group(\"About\")").substringBefore("val credits")
        assertTrue(about.contains("SettingStatus(\"Independent and owner-made. Not affiliated with or endorsed by Fisker, Harman or TomTom.\""))
    }

    /** The colours, night and day. */
    @Test fun colours() {
        val n = Stock.colours(day = false); val d = Stock.colours(day = true)
        fun same(what: String, want: Long, got: Color) = assertEquals(what, Color(want), got)
        same("ground", 0xFF000000, n.ground); same("card", 0xFF232426, n.card); same("body", 0xFF2F3033, n.body); same("footer", 0xFF232426, n.footer)
        same("control", 0xFF434546, n.control); same("chosen row", 0xFF232426, n.chosenRow); same("on", 0xFF7174A7, n.on)
        same("key", 0xFF5A5D8A, n.key); same("home on", 0xFF5A5D8A, n.homeOn); same("quiet", 0xFF999B9E, n.quiet); same("knob ring", 0xFFB5B6BD, n.knobRing)
        same("divider", 0xFF808285, n.divider); same("dots off", 0xFF808285, n.dotOff); same("switch off", 0xFF808285, n.switchOff); same("heat", 0xFFFF6914, n.heat)
        same("ground", 0xFFFFFFFF, d.ground); same("card", 0xFFEAEAEE, d.card); same("body", 0xFFD6D7DC, d.body); same("footer", 0xFFD6D7DC, d.footer)
        same("control", 0xFFEAEAEE, d.control); same("chosen row", 0xFFEFF1FB, d.chosenRow); same("on", 0xFF8187BF, d.on); same("dots off", 0xFF999B9E, d.dotOff)
        same("switch off", 0xFFB5B6BD, d.switchOff); same("knob ring", 0xFF808285, d.knobRing); same("quiet", 0xFF434546, d.quiet)
        // the look's palette stands on the same ground, cards and page
        val p = NovaLooks.Stock.after(true).palette; val q = NovaLooks.Stock.palette
        assertEquals(listOf(n.ground, n.card, n.body, n.ink), listOf(p.deep, p.glass, p.panel, p.ink))
        assertEquals(listOf(d.ground, d.card, d.body, d.ink), listOf(q.deep, q.glass, q.panel, q.ink))
    }

    /** Words on the look's own fills: small ones at 4.5:1; the bubbles' large ones at least 3:1 (the look's own colours). */
    @Test fun wordsRead() {
        for (day in listOf(false, true)) {
            val c = Stock.colours(day)
            for ((bg, what) in listOf(c.ground to "ground", c.card to "card", c.body to "body", c.control to "control", c.secondary to "secondary", c.chosenRow to "chosen row"))
                assertTrue("day $day: ink on $what ${contrast(c.ink, bg)}", contrast(c.ink, bg) >= 7.0)
            for ((bg, what) in listOf(c.ground to "ground", c.card to "card", c.body to "body"))
                assertTrue("day $day: quiet on $what ${contrast(c.quiet, bg)}", contrast(c.quiet, bg) >= 4.5)
            assertTrue("day $day: on ${contrast(c.onKey, c.on)}", contrast(c.onKey, c.on) >= 3.0)
            assertTrue("day $day: key ${contrast(c.onKey, c.key)}", contrast(c.onKey, c.key) >= 3.0)
            assertTrue("day $day: off ${contrast(c.onSwitchOff, c.switchOff)}", contrast(c.onSwitchOff, c.switchOff) >= 3.0)
        }
    }

    /**
     * The app's own pages draw their buttons and small pills in the same two fills: white (black by day) on the grey one
     * reads at any size, and white on the periwinkle only as the bubbles' large words do.
     */
    @Test fun buttonsAreTheBubblesOwn() {
        val was = Themes.current
        try {
            for (night in listOf(true, false)) {
                Themes.setForPreview(NovaLooks.Stock, night = night)
                val c = Stock.colours(day = !night)
                assertEquals(listOf(c.on, c.onKey, c.secondary, c.onSecondary), listOf(pillFill(true), pillInk(true), pillFill(false), pillInk(false)))
                assertTrue("night $night: ${contrast(pillInk(false), pillFill(false))}", contrast(pillInk(false), pillFill(false)) >= 7.0)
                assertTrue("night $night: ${contrast(pillInk(true), pillFill(true))}", contrast(pillInk(true), pillFill(true)) >= 3.0)
                assertEquals(c.on, Stock.chip(true))
                // minus and plus are grey: periwinkle says "on" or "chosen" only
                assertTrue(c.switchOff != c.on && contrast(c.onSwitchOff, c.switchOff) >= 3.0)
            }
            Themes.setForPreview(NovaLooks.Ocean, night = false)
            assertEquals(listOf(NovaColors.Cyan, NovaColors.OnCyan, NovaColors.CyanSoft, NovaColors.Cyan), listOf(pillFill(true), pillInk(true), pillFill(false), pillInk(false)))
        } finally { Themes.setForPreview(was, night = false) }
    }

    /** The 12 V page: the voltage at rest first, else the last one; and only lines that were measured. */
    @Test fun the12VPage() {
        val now = 10 * 3_600_000L
        val none = org.oceanlive.nova.car.V12UiState()
        assertNull(StockV12Facts.volts(none)); assertTrue(StockV12Facts.of(none, null, now).isEmpty())
        val s = org.oceanlive.nova.car.V12UiState(org.oceanlive.nova.car.V12Verdict(org.oceanlive.nova.car.V12Health.Ok, restingV = 12.6, restingAt = now - 2 * 3_600_000L, worstDip = 11.4), lastVolts = 14.1)
        assertEquals(12.6, StockV12Facts.volts(s)!!, 0.0); assertEquals(14.1, StockV12Facts.volts(none.copy(lastVolts = 14.1))!!, 0.0)
        val facts = StockV12Facts.of(s, "The car reads 12.5 V", now)
        assertEquals(listOf("Lowest when the car wakes" to "11.4 V", "From the car" to "12.5 V"), facts.filter { it.first != "Measured" })
        assertTrue(facts.single { it.first == "Measured" }.second.contains("2 h ago"))
    }

    /** A long list runs on to the foot of its card; a page that is one picture keeps its room round it. */
    @Test fun listsRunToTheFoot() {
        for (t in listOf(Tab.WATCH, Tab.STORE, Tab.CHARGE, Tab.ROUTE)) assertTrue("$t", StockMore.runsOn(t, null))
        for (e in listOf(StockMore.TRIPS, StockMore.V12, StockMore.DASH)) assertTrue(e.title, StockMore.runsOn(Tab.BATTERY, e.page))
        assertFalse(StockMore.runsOn(Tab.ROAD, null) || StockMore.runsOn(Tab.CAR, StockMore.ALL))
    }

    private fun near(want: Long, got: Color) = Color(want).let { w ->
        assertTrue("$want but ${Integer.toHexString((got.value shr 32).toInt())}", abs(w.red - got.red) < .006f && abs(w.green - got.green) < .006f && abs(w.blue - got.blue) < .006f)
    }

    /** The glow over the car's temperatures: cold blue, a neutral, warm, hot, in even steps with straight lines between them. */
    @Test fun glowStops() {
        near(0xFF345EF3, Stock.glow(17.5, day = false)); near(0xFFEAEAEE, Stock.glow(22.5, day = false))
        near(0xFFF67E73, Stock.glow(27.5, day = false)); near(0xFFDB4536, Stock.glow(32.5, day = false))
        near(0xFF808285, Stock.glow(22.5, day = true)); near(0xFF345EF3, Stock.glow(17.5, day = true)); near(0xFFDB4536, Stock.glow(32.5, day = true))
        // the rings between a vent and its knob: grey in the middle, day and night
        near(0xFF345EF3, Stock.ring(17.5)); near(0xFF808285, Stock.ring(22.5)); near(0xFFF67E73, Stock.ring(27.5)); near(0xFFDB4536, Stock.ring(32.5))
        // half way between two stops: half of each
        near(0xFF8FA4F1, Stock.glow(20.0, day = false)); near(0xFFE96255, Stock.glow(30.0, day = false))
        // "LO" and "HI" are read past the ends
        assertEquals(Stock.glow(17.5, day = false), Stock.glow(15.0, day = false)); assertEquals(Stock.glow(32.5, day = false), Stock.glow(40.0, day = false))
        // nothing known: neither cold nor hot
        assertEquals(Stock.glowUnknown(false), Stock.glow(Double.NaN, day = false)); near(0xFFEAEAEE, Stock.glowUnknown(false)); near(0xFF808285, Stock.glowUnknown(true))
        near(0xFF808285, Stock.ringUnknown)
    }

    /** Only one look is the car's own, and it is drawn on a plain ground that never moves. */
    @Test fun oneStockLook() {
        assertEquals(listOf(NovaLooks.Stock), NovaLooks.all.filter { it.stock })
        assertTrue(NovaLooks.Stock.after(true).stock); assertFalse(NovaLooks.Galaxy.stock)
        assertSame(NovaLooks.Stock, NovaLooks.byName("stock"))
        assertFalse(BackgroundStyle.PLAIN.loops); assertFalse(BackgroundStyle.PLAIN.moves)
        assertTrue("the fun looks' backgrounds still loop", BackgroundStyle.NEON_GRID.loops && BackgroundStyle.GALAXY.loops)
    }

    /** A choice: up to four bubbles in one pill while their words fit, else even rows. */
    @Test fun choiceRows() {
        assertEquals(listOf(listOf("Low", "Medium", "High")), stockRows(listOf("Low", "Medium", "High"), 750.dp))
        assertEquals(1, stockRows(listOf("Stock", "Driftwood", "Ocean", "More"), 750.dp).size)
        assertEquals(listOf(3, 2), stockRows(listOf("Off", "10 min", "20 min", "30 min", "Always"), 750.dp).map { it.size })
        assertEquals(listOf(3, 3), stockRows((1..6).map { "$it%" }, 750.dp).map { it.size })
        // long words: two rows, and one above the other where even two don't fit
        assertEquals(listOf(2, 2), stockRows(listOf("Leave as is", "Landscape", "Portrait", "Same as last time"), 750.dp).map { it.size })
        assertEquals(listOf(1, 1), stockRows(listOf("Ocean One, Extreme or Ultra", "Ocean Sport"), 420.dp).map { it.size })
        // nothing lost, nothing twice, whatever the room
        for (w in 200..800 step 50) for (n in 1..9) { val items = (1..n).map { "Choice $it" }; assertEquals(items, stockRows(items, w.dp).flatten()) }
        assertTrue(stockTabWidth(listOf("a"), 155.dp) == 155.dp && stockTabWidth(listOf("Kilometres and metres"), 155.dp) > 250.dp)
    }

    /** "More": every extra leads to a page that is offered, none of them to the page it stands on, and each has a way back. */
    @Test fun more() {
        val all = Tab.entries.toList()
        assertEquals(listOf(Tab.BATTERY, Tab.CHARGE, Tab.ROUTE, Tab.ROAD, Tab.CAR, Tab.HOME, Tab.SETTINGS), StockMore.of(Tab.HOME, all).map { it.tab })
        assertEquals(listOf(Tab.WATCH), StockMore.of(Tab.MEDIA, all).map { it.tab }); assertEquals(listOf(StockMore.ARRANGE.title, "Store"), StockMore.of(Tab.APPS, all).map { it.title })
        assertEquals(listOf("Chargers", "Trip planner", "12 V battery", "Trips", "Battery dashboard"), StockMore.of(Tab.BATTERY, all).map { it.title })
        for (t in all) for (e in StockMore.of(t, all)) {
            assertTrue("${t.name}: ${e.title}", e.tab != t || e.page != null)
            assertTrue("${e.title}: one short plain line", e.line.length in 4..60 && '\n' !in e.line && !e.line.endsWith("."))
        }
        // a hidden page is not offered, and one whose first page is hidden stands on its own
        assertTrue(StockMore.of(Tab.MEDIA, all - Tab.WATCH).isEmpty())
        assertEquals(Tab.MEDIA, StockMore.behind(Tab.WATCH, all)); assertNull(StockMore.behind(Tab.WATCH, all - Tab.MEDIA)); assertNull(StockMore.behind(Tab.HOME, all))
        // every page with a back arrow is behind a "More", or on Home's list
        for (t in all) StockMore.behind(t, all)?.let { b -> assertTrue("$t from $b", StockMore.of(b, all).any { it.tab == t }) }
        assertTrue(StockMore.of(Tab.SETTINGS, all).isEmpty() && StockMore.of(Tab.CLIMATE, all).isEmpty())
        assertEquals("Trip planner", StockMore.title(Tab.ROUTE)); assertEquals("Climate", StockMore.title(Tab.CLIMATE))
    }

    /** Car's plain lines say what the car said, and a dash where it said nothing; what nobody has compared with a car yet is marked in every car but the owner's. */
    @Test fun carFacts() {
        val nothing = StockCarFacts.of(emptyMap(), OpenShown(org.oceanlive.nova.icc.OpenParts.Now(), emptyList(), "–"))
        assertEquals(listOf("Locks", org.oceanlive.nova.OwnerPreview.guess("Doors and windows", org.oceanlive.nova.icc.OpenParts.CONFIRMED), "Tires"), nothing.map { it.first }); assertTrue(nothing.all { it.second == "–" })
        assertEquals("Locked", StockCarFacts.of(mapOf(CarKeys.LOCKED to 1.0), OpenShown(org.oceanlive.nova.icc.OpenParts.Now(), emptyList(), "–")).first { it.first == "Locks" }.second)
    }
}
