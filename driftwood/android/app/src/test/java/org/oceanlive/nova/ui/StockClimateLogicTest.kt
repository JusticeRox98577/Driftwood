package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CarProfilePlanner
import org.oceanlive.nova.icc.CarProfiles
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.StockClimate
import org.oceanlive.nova.icc.StockClimate.VentAt
import org.oceanlive.nova.ui.StockClimateLogic.Air
import org.oceanlive.nova.ui.StockClimateLogic.Foot
import org.oceanlive.nova.ui.StockClimateLogic.Head
import org.oceanlive.nova.ui.StockClimateLogic.Knob
import org.oceanlive.nova.ui.StockClimateLogic.More

/** The pure parts of the Stock look's climate page (ui/StockClimateLogic.kt). */
class StockClimateLogicTest {
    private val all = StockClimate.offers(owner = true)
    private val public = StockClimate.offers(owner = false)

    // ---- size ----

    @Test fun itsOwnSizeOnTheCar() {
        assertEquals(1f, StockClimateLogic.scale(1151f, 1086f), 0f)
        assertEquals(StockClimateLogic.Fit(1f, 1f, low = false, scrolls = false), StockClimateLogic.fit(1151f, 1086f))
        // never larger than the stock page, however big the card (the turned screen)
        assertEquals(1f, StockClimateLogic.scale(1621f, 1106f), 0f)
    }

    @Test fun smallerCardsShowAllOfIt() {
        assertEquals(.5f, StockClimateLogic.scale(575.5f, 1086f), .001f)          // narrow: as wide as the card
        assertEquals(.8f, StockClimateLogic.scale(1151f, 868.8f), .001f)          // low: as high as the card
        assertFalse(StockClimateLogic.fit(1151f, 868.8f).low)
        // an 800 x 480 box: the header's and footer's keys stay a finger wide, the dash and seats shrink into the rest
        for ((w, h) in listOf(704f to 424f, 760f to 400f)) {
            val f = StockClimateLogic.fit(w, h)
            assertTrue("$f", f.low && !f.scrolls && f.stage < f.scale)
            assertTrue("a rear seat key stays a finger wide", 100 * f.scale >= 52)
            // all three parts, one under the other, fill the card and no more: both knobs and front seat keys are in view
            val all = (f.header + StockClimateLogic.PILLS_LOW + f.footer) * f.scale + StockClimateLogic.STAGE_H * f.stage
            assertTrue("$all of $h", all <= h + .5f)
            assertTrue("the seat keys end in the stage", 716f - StockClimateLogic.STAGE_TOP <= StockClimateLogic.STAGE_H)
            assertTrue("and take a finger", StockClimateLogic.touch(100f, f.stage) * f.stage >= 48f)
        }
        // only a still lower card scrolls
        assertTrue(StockClimateLogic.fit(704f, 300f).scrolls)
        for (h in 200..1200 step 7) StockClimateLogic.fit(1151f, h.toFloat()).let { assertTrue("$h $it", it.stage in .1f..1f && it.stage <= it.scale) }
    }

    // ---- Home's card ----

    /** Its height is shared out without a hole in it, with the power key or without, on every screen: never 200 dp of nothing. */
    @Test fun homesCardHasNoHole() {
        // the car's own: the stock card as it was
        val own = StockHomeClimate.of(485f, 717f, power = true)
        assertEquals(1f, own.scale, 0f); assertEquals(125f, own.key, 0f)
        assertEquals(80f, own.top, 1f); assertEquals(75f, own.mid, 1f); assertEquals(27f, own.low, 1f)
        for ((w, h) in listOf(485f to 717f, 485f to 560f, 547f to 1106f, 300f to 330f, 262f to 540f, 262f to 700f)) for (power in listOf(true, false)) {
            val l = StockHomeClimate.of(w, h, power)
            val what = "$w x $h power=$power $l"
            // the numbers themselves are 90 high in their line of 130: 20 dp of it over and under them is air too
            assertTrue(what, listOf(l.top, l.mid, l.low).all { (it + 20f) * l.scale <= 200f })
            if (!power) assertEquals("the key's place closes", 0f, l.mid, 0f)
            val all = (l.top + l.mid + l.low + 130f + (if (power) 110f else 0f) + 2 * l.key + StockHomeClimate.BETWEEN + StockHomeClimate.FOOT) * l.scale
            assertEquals(what, h, all, 1f)
        }
    }

    // ---- header and footer ----

    @Test fun headerPlaces() {
        assertEquals(listOf(Head.POWER to 159f, Head.SYNC to 365f, Head.AC to 579f, Head.AUTO to 786f, Head.RECIRC to 998f), StockClimateLogic.header(all))
        // the public build: no power, no SYNC, and no gap where they were
        assertEquals(listOf(Head.AC, Head.AUTO, Head.RECIRC), StockClimateLogic.header(public).map { it.first })
        for (o in listOf(all, public, all.copy(power = false), all.copy(sync = false))) {
            val x = StockClimateLogic.header(o).map { it.second }
            assertEquals(159f, x.first(), .01f); assertEquals(998f, x.last(), .01f)
            val gaps = x.zipWithNext { a, b -> b - a }
            assertTrue("$x", gaps.min() >= 181f && gaps.max() - gaps.min() < 10f)
        }
    }

    @Test fun footerPlaces() {
        assertEquals(listOf(Foot.REAR_LEFT to 149f, Foot.LOCK to 492f, Foot.MORE to 659f, Foot.REAR_RIGHT to 1001f), StockClimateLogic.footer(true, true, true))
        assertEquals("More is always there", listOf(Foot.MORE to 575.5f), StockClimateLogic.footer(false, false, false))
        assertEquals(listOf(Foot.REAR_LEFT, Foot.MORE), StockClimateLogic.footer(true, false, false).map { it.first })
    }

    // ---- air and glow ----

    @Test fun whatGlowsWithWhichAir() {
        fun glow(mode: Int?, defrost: Boolean? = false) = StockClimateLogic.glow(true, 3, mode, defrost)
        assertEquals("face", Air(vents = true, feet = false, window = false), glow(1))
        assertEquals("face and feet", Air(vents = true, feet = true, window = false), glow(2))
        assertEquals("feet", Air(vents = false, feet = true, window = false), glow(3))
        assertEquals("feet and windshield", Air(vents = false, feet = true, window = true), glow(4))
        assertEquals("windshield", Air(vents = false, feet = false, window = true), glow(5))
        for (m in listOf(null, 0, 1, 2, 3, 4, 5)) assertEquals("front defrost over $m", Air(false, false, true), glow(m, defrost = true))
        for (m in listOf(null, 0, 6, 15)) assertFalse("$m", glow(m).any)
    }

    @Test fun nothingGlowsWhileItIsOff() {
        for (m in 1..5) for (defrost in listOf(true, false)) {
            assertFalse(StockClimateLogic.glow(false, 3, m, defrost).any)
            assertFalse(StockClimateLogic.glow(true, 0, m, defrost).any)
            // not read isn't off
            assertTrue(StockClimateLogic.glow(null, null, m, defrost).any)
        }
    }

    @Test fun itMovesOnlyWithAirAndMotionOn() {
        val air = Air(true, true, false)
        assertTrue(StockClimateLogic.moves(true, air, 1))
        assertFalse("Motion effects off: lit, at rest", StockClimateLogic.moves(false, air, 1))
        assertFalse("fan not read", StockClimateLogic.moves(true, air, null))
        assertFalse(StockClimateLogic.moves(true, air, 0))
        assertFalse("nothing glows", StockClimateLogic.moves(true, Air(false, false, false), 3))
    }

    @Test fun knobsBelongToTheDashVents() {
        for (m in 0..5) assertEquals("$m", m == 1 || m == 2, StockClimateLogic.knobs(true, true, m, false))
        assertFalse("front defrost", StockClimateLogic.knobs(true, true, 1, true))
        assertFalse("climate off", StockClimateLogic.knobs(true, false, 1, false))
        assertFalse("not offered", StockClimateLogic.knobs(false, true, 1, false)); assertTrue("in every build", public.vents)
        assertFalse("air not read", StockClimateLogic.knobs(true, true, null, null))
    }

    @Test fun thePillFollowsTheCar() {
        assertEquals(listOf("Feet", "Face", "Face and feet", "Feet and windshield"), StockClimateLogic.PILL.map { ClimateControl.airflowLabel(it) })
        assertEquals(listOf(1, 2, 0, 3), listOf(1, 2, 3, 4).map { StockClimateLogic.pill(it, false) })
        for (m in listOf(null, 0, 5, 9)) assertNull("$m", StockClimateLogic.pill(m, false))
        assertEquals("the defrost has the last tab", 3, StockClimateLogic.pill(1, true))
    }

    /** The clouds' and rings' colours at the ends and the two stops between them, and an unread temperature. */
    @Test fun colourStops() {
        for (day in listOf(false, true)) {
            val at = listOf(17.5, 22.5, 27.5, 32.5).map { Stock.glow(it, day) }
            assertEquals(4, at.toSet().size)
            assertEquals("not read is the neutral stop", at[1], Stock.glowUnknown(day))
            assertEquals("colder than the coldest", at[0], Stock.glow(10.0, day))
            assertEquals("hotter than the hottest", at[3], Stock.glow(40.0, day))
        }
        assertEquals(Stock.ring(22.5), Stock.ringUnknown)
        assertEquals("the windshield takes the left side's", 19.0, StockClimateLogic.windowTemp(19.0, 28.0)!!, 0.0)
        assertEquals(28.0, StockClimateLogic.windowTemp(null, 28.0)!!, 0.0)
        assertNull(StockClimateLogic.windowTemp(null, null))
    }

    // ---- seats ----

    @Test fun seatsGoDownAsOnTheStockPage() {
        assertEquals(listOf(3, 2, 1, 0, 3), generateSequence(3) { StockClimateLogic.seatNext(it) }.take(5).toList())
        assertNull("not read: nothing is sent", StockClimateLogic.seatNext(null))
        // one order for every seat and every look: off, then the warmest first
        for (l in -2..9) assertEquals(org.oceanlive.nova.icc.ClimatePages.seatNext(l), StockClimateLogic.seatNext(l))
        assertEquals("a front seat that isn't read counts as off", 3, org.oceanlive.nova.icc.ClimatePages.seatNext(StockClimateLogic.seat(StockClimate.Readings(), true, emptyMap())))
    }

    /**
     * The seats' reading was never seen to follow in a car. If it stays at "off", the key still goes 3, 2, 1, off, however long
     * between the taps ([StockSeatHold] forgets after 3 s): the heat can always be switched off from the page.
     */
    @Test fun aSeatGoesOffAlsoWhenItsReadingStaysAtOff() {
        assertFalse(org.oceanlive.nova.icc.ClimateControl.FRONT_SEAT_READING_CONFIRMED)
        val stuck = StockClimate.Readings(driverSeat = 0, passengerSeat = 0)
        for (driver in listOf(true, false)) {
            var sent = emptyMap<Boolean, Int>()
            val went = List(5) { org.oceanlive.nova.icc.ClimatePages.seatNext(StockClimateLogic.seat(stuck, driver, sent)).also { sent = sent + (driver to it) } }
            assertEquals(listOf(3, 2, 1, 0, 3), went)
        }
        // before anything was sent from here the reading counts; once it is confirmed it counts first
        assertEquals(2, StockClimateLogic.seat(StockClimate.Readings(driverSeat = 2), true, mapOf(false to 1)))
        assertEquals(0, StockClimateLogic.seat(stuck, true, mapOf(true to 3), readingFirst = true)); assertEquals(3, StockClimateLogic.seat(StockClimate.Readings(), true, mapOf(true to 3), readingFirst = true))
    }

    /** Off, tap, tap, tap while the car still says off: 3, 2, 1. */
    @Test fun quickTapsOnASeatGoOnFromEachOther() {
        val h = StockSeatHold()
        assertEquals(listOf(3, 2, 1, 0), List(4) { h.tap(0, StockClimateLogic::seatNext) })
        assertEquals("shown at once", 0, h.shown(3))
        h.tap(0, StockClimateLogic::seatNext); assertEquals(3, h.shown(0))
        h.follow(2); assertEquals("the car is on its way", 3, h.shown(2))
        h.follow(3); assertNull(h.sent)                                          // it has caught up: only the car counts again
        assertEquals(1, h.shown(1))
        // one that didn't go through is taken back, but not a newer one
        assertEquals(2, h.tap(3, StockClimateLogic::seatNext)); assertEquals(1, h.tap(3, StockClimateLogic::seatNext))
        h.drop(2); assertEquals(1, h.shown(3)); h.drop(1); assertEquals(3, h.shown(3))
        // not read: nothing to go on from, and nothing shown that the car didn't say
        assertNull(h.tap(null, StockClimateLogic::seatNext)); assertNull(h.shown(null))
    }

    /** The switch "Windshield air" does what it shows: its press goes by the shown state, not by the airflow alone. */
    @Test fun windshieldAir() {
        fun press(airflow: Int?, defrost: Boolean?) = StockClimateLogic.windshieldPress(StockClimateLogic.windshieldOnly(airflow, defrost))
        assertEquals(true, StockClimateLogic.windshieldOnly(5, false)); assertEquals(4, press(5, false))
        assertEquals("all air by the defrost: the switch shows off", false, StockClimateLogic.windshieldOnly(5, true)); assertEquals(5, press(5, true))
        for (m in listOf(1, 2, 3, 4)) assertEquals(5, press(m, false))
        assertNull(StockClimateLogic.windshieldOnly(null, false)); assertEquals(5, press(null, null))
    }

    /** What a saved climate keeps shows the seats as the page's own keys do: without the car's codes, as last sent. */
    @Test fun whatIsKeptAgreesWithTheKeys() {
        val r = StockClimate.Readings(ac = true, driverSeat = 3, passengerSeat = 1)
        fun seats(l: List<Pair<String, String>>) = l.filter { "seat" in it.first }.map { it.second }
        assertEquals(listOf("Level 3", "Level 1"), seats(StockClimateLogic.kept(r)))
        assertEquals("what was last sent comes first, as on the keys", listOf("Level 1", "Level 1"), seats(StockClimateLogic.kept(r, mapOf(true to 1))))
        assertEquals("not read: what was last sent", listOf("Level 1", "–"), seats(StockClimateLogic.kept(StockClimate.Readings(), mapOf(true to 1))))
    }

    /** The car is read only for a page in front on a lit screen (the floating window hears no "stopped" when it goes dark). */
    @Test fun readOnlyWhileSeen() {
        var open = 0; var asked = 0
        val s = WhileSeen { open++; asked++; AutoCloseable { open-- } }
        assertEquals(0, open)
        s.front = true; assertEquals(1, open); s.front = true; assertEquals("one handle", 1, open)
        s.lit = false; assertEquals("dark: nothing is read", 0, open)
        s.lit = true; assertEquals(1, open); assertEquals(2, asked)
        s.front = false; assertEquals(0, open); s.lit = false; s.lit = true; assertEquals("behind another app", 0, open)
    }

    // ---- vents ----

    @Test fun placeAndPercent() {
        val t = StockClimateLogic.TRAVEL_X
        assertEquals(0, StockClimateLogic.percent(0f, t))
        assertEquals(-100, StockClimateLogic.percent(-t, t)); assertEquals(100, StockClimateLogic.percent(t, t))
        assertEquals("over the edge", 100, StockClimateLogic.percent(t * 3, t))
        assertEquals("no field yet", 0, StockClimateLogic.percent(5f, 0f))
        for (p in -100..100) assertEquals(p, StockClimateLogic.percent(StockClimateLogic.place(p, 85f), 85f))
        assertTrue("the knob stays inside its field", StockClimateLogic.TRAVEL_X * 2 + StockClimateLogic.KNOB <= StockClimateLogic.FIELD_W &&
            StockClimateLogic.TRAVEL_Y * 2 + StockClimateLogic.KNOB <= StockClimateLogic.FIELD_H)
    }

    /** The fields touch each other but never overlap, and stay on the page. */
    @Test fun fields() {
        val x = StockClimate.Vent.entries.map { StockClimateLogic.VENT_X.getValue(it) }
        assertEquals("left to right as seen from the seats", x.sorted(), x)
        for ((a, b) in x.zipWithNext()) assertTrue(b - a >= StockClimateLogic.FIELD_W)
        assertTrue(x.first() - StockClimateLogic.FIELD_W / 2 >= 0 && x.last() + StockClimateLogic.FIELD_W / 2 <= StockClimateLogic.W)
    }

    private fun touch(x: Float = 0f, y: Float = 0f) = StockClimateLogic.Touch(x, y, 62f, 85f, slop = 6.4f)

    @Test fun aTapIsShort() {
        val t = touch()
        t.move(3f, -3f)
        assertFalse(t.dragged)
        assertEquals("the knob waits", 0f, t.x + t.y, 0f)
        assertEquals(Knob.Closed, t.lifted(Knob.At(0, 0), null))
        assertEquals("opens again where it stood", Knob.At(40, 20), touch().lifted(Knob.Closed, Knob.At(40, 20)))
    }

    @Test fun aDragIsAPlace() {
        val t = touch(31f, 0f)                       // half way to the right
        t.move(0f, -42.5f)
        assertTrue(t.dragged)
        assertEquals(Knob.At(50, -50), t.lifted(Knob.At(50, 0), null))
        t.move(500f, 500f)
        assertEquals("not out of the field", Knob.At(100, 100), t.lifted(Knob.At(50, 0), null))
        t.move(1f, 1f)
        assertEquals("back where it began it is still a drag", Knob.At(52, 1), t.lifted(Knob.At(50, 0), null))
        // a closed vent that is dragged opens there; one that wasn't read too
        val d = touch().apply { move(62f, 0f) }
        for (k in listOf(Knob.Closed, Knob.Unknown)) assertEquals(Knob.At(100, 0), d.lifted(k, Knob.At(-20, -20)))
    }

    @Test fun knobFromTheReading() {
        assertEquals(Knob.Unknown, StockClimateLogic.knob(null))
        assertEquals(Knob.Unknown, StockClimateLogic.knob(VentAt(null, null, null)))
        assertEquals("half a place is none", Knob.Unknown, StockClimateLogic.knob(VentAt(20, null, false)))
        assertEquals(Knob.Closed, StockClimateLogic.knob(VentAt(null, 40, true)))
        assertEquals(Knob.At(20, -40), StockClimateLogic.knob(VentAt(20, -40, false)))
    }

    @Test fun aTapClosesAndOpens() {
        assertEquals(Knob.Closed, StockClimateLogic.tapped(Knob.At(20, 20), Knob.At(20, 20)))
        assertEquals(Knob.Closed, StockClimateLogic.tapped(Knob.Unknown, null))
        assertEquals("where it last stood", Knob.At(-60, 40), StockClimateLogic.tapped(Knob.Closed, Knob.At(-60, 40)))
        assertEquals("else the middle", Knob.At(0, 0), StockClimateLogic.tapped(Knob.Closed, null))
    }

    @Test fun spokenSteps() {
        assertEquals(Knob.At(20, -20), StockClimateLogic.nudge(Knob.At(0, 0), 1, -1))
        assertEquals("not past the edge", Knob.At(100, -100), StockClimateLogic.nudge(Knob.At(95, -90), 1, -1))
        assertEquals(Knob.At(0, 20), StockClimateLogic.nudge(Knob.Closed, 0, 1))
        // every step reaches another of the car's codes until the edge
        for (p in listOf(-80, -40, 0, 40, 60)) assertEquals(ClimateControl.ventCode(p) + 1, ClimateControl.ventCode(StockClimateLogic.nudge(Knob.At(p, 0), 1, 0).x))
        assertEquals("closed", StockClimateLogic.words(Knob.Closed))
        assertEquals("position not known", StockClimateLogic.words(Knob.Unknown))
        assertEquals("straight ahead", StockClimateLogic.words(Knob.At(0, 10)))
        assertEquals("40 percent up, 60 percent left", StockClimateLogic.words(Knob.At(-60, -40)))
        assertEquals("95 percent down", StockClimateLogic.words(Knob.At(0, 95)))
    }

    /** On a car the knob jumped back after a drag though the vent had moved, and a tap on one made the others twitch. */
    @Test fun aKnobStaysWhereTheFingerLeftIt() {
        val p = StockClimateLogic.VentPlace(); val settle = StockClimateLogic.SETTLE_MS
        assertEquals("first as the car says", Knob.At(0, 0), p.shown(Knob.At(0, 0), 0))
        p.sent(Knob.At(77, -38), 1_000)
        // read while the motor runs: the old place, a halfway one, not at all
        for ((at, read) in listOf(1_700L to Knob.At(0, 0), 3_700L to Knob.At(40, -20), 5_000L to Knob.Unknown, settle to Knob.At(40, -40))) assertEquals("$at", Knob.At(77, -38), p.shown(read, at))
        // arrived: the car's step is 80, -40; a step beside it is the same place too
        for (read in listOf(Knob.At(80, -40), Knob.At(60, -40), Knob.At(95, -20), Knob.At(80, -60))) assertEquals("$read", Knob.At(77, -38), p.shown(read, 60_000))
        assertEquals(Knob.At(77, -38), p.lastOpen)
        // moved by something else: two steps away
        assertEquals(Knob.At(40, -40), p.shown(Knob.At(40, -40), 61_000)); assertEquals(Knob.At(40, -40), p.lastOpen)
        assertEquals("long not read", Knob.Unknown, p.shown(Knob.Unknown, 80_000)); assertEquals(Knob.At(40, -40), p.shown(Knob.At(40, -40), 81_000))
        // closed, and open again where it stood
        p.sent(Knob.Closed, 100_000)
        assertEquals(Knob.Closed, p.shown(Knob.At(40, -40), 100_700)); assertEquals(Knob.Closed, p.shown(Knob.Closed, 120_000)); assertEquals(Knob.At(40, -40), p.lastOpen)
        assertEquals("opened by something else", Knob.At(0, 0), p.shown(Knob.At(0, 0), 130_000))
        // the car never followed: after its time the page says what the car says
        p.sent(Knob.At(-95, 95), 200_000)
        assertEquals(Knob.At(-95, 95), p.shown(Knob.At(0, 0), 200_000 + settle - 1)); assertEquals(Knob.At(0, 0), p.shown(Knob.At(0, 0), 200_000 + settle))
        // refused: as before at once; an answer that comes after a newer press changes nothing
        p.sent(Knob.Closed, 300_000); p.refused(Knob.Closed)
        assertEquals(Knob.At(0, 0), p.shown(Knob.At(0, 0), 300_100))
        p.sent(Knob.Closed, 400_000); p.sent(Knob.At(50, 50), 400_500); p.refused(Knob.Closed)
        assertEquals(Knob.At(50, 50), p.shown(Knob.Closed, 401_000))
    }

    // ---- rings and breath ----

    @Test fun ringsRunAThirdApart() {
        for (ms in longArrayOf(0, 300, 1_799, 1_800, 123_456)) {
            val at = (0..2).map { StockClimateLogic.ringAt(it, ms) }
            assertTrue(at.all { it in 0f..1f })
            val sorted = at.sorted()
            assertEquals(1 / 3f, sorted[1] - sorted[0], .001f); assertEquals(1 / 3f, sorted[2] - sorted[1], .001f)
        }
        assertEquals("one lap", StockClimateLogic.ringAt(0, 500), StockClimateLogic.ringAt(0, 500 + StockClimateLogic.RING_MS), .0001f)
        // 23 and about 33 dp
        assertEquals(listOf(23, 32), StockClimateLogic.RINGS_AT_REST.map { Math.round(StockClimateLogic.ringRadius(it)) })
        assertEquals(0f, StockClimateLogic.ringAlpha(0f), 0f); assertEquals(1f, StockClimateLogic.ringAlpha(.5f), 0f); assertEquals(0f, StockClimateLogic.ringAlpha(.95f), 0f)
        assertTrue("always behind the knob at the end", StockClimateLogic.ringRadius(1f) < StockClimateLogic.KNOB / 2)
    }

    @Test fun theBreathStartsAndRestsFull() {
        assertEquals(1f, StockClimateLogic.breath(-1), 0f); assertEquals(1f, StockClimateLogic.breath(0), .0001f)
        for (ms in 0L..6_000L step 50) assertTrue(StockClimateLogic.breath(ms) in .67f..1f)
    }

    // ---- "More" ----

    @Test fun moreHoldsEverythingOnce() {
        assertEquals(listOf(More.WARM, More.CLEAR, More.MAX_AC, More.FRONT_DEFROST, More.REAR_DEFROST, More.AUTO_SEATS, More.VENTS, More.DOG, More.CAMPING, More.DRIVERS),
            StockClimateLogic.more(vents = true, icc = true).take(10))
        for (vents in listOf(true, false)) for (icc in listOf(true, false)) {
            val m = StockClimateLogic.more(vents, icc)
            assertEquals("nothing twice", m.size, m.toSet().size)
            val without = setOfNotNull(More.VENTS.takeIf { !vents }, More.AUTO_SEATS.takeIf { !icc }, More.CAMPING.takeIf { !icc })
            assertEquals(More.entries.toSet() - without, m.toSet())
            // two abreast: the driver's and the passenger's temperature stand in one row
            assertEquals("$m", 0, m.indexOf(More.TEMP_LEFT) % 2)
            assertEquals(m.indexOf(More.TEMP_LEFT) + 1, m.indexOf(More.TEMP_RIGHT))
        }
    }

    @Test fun aDriversClimateInOneLine() {
        fun item(o: CarProfilePlanner.Outcome) = CarProfilePlanner.ItemResult(ClimateControl.Control.FAN, o)
        assertEquals("Rod: climate set", stockReport(CarProfiles.Report("Rod", listOf(item(CarProfilePlanner.Outcome.DONE), item(CarProfilePlanner.Outcome.ALREADY)))))
        assertEquals("Rod: nothing to set", stockReport(CarProfiles.Report("Rod", emptyList())))
        assertEquals("Rod: Fan: couldn't send", stockReport(CarProfiles.Report("Rod", listOf(item(CarProfilePlanner.Outcome.DONE), item(CarProfilePlanner.Outcome.FAILED)))))
        assertEquals("Not in Demo", stockReport(CarProfiles.Report("Rod", emptyList(), "Not in Demo")))
    }
}
