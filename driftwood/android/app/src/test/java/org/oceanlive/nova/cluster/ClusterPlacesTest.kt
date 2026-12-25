package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.cluster.ClusterPlaces.Part

/** Where everything on the driver display stands: nothing covers or crowds what must be seen, at any size of the display. */
class ClusterPlacesTest {
    /** The car's own display first, then others as flat, then the taller ones. */
    private val flat = listOf(1920 to 360, 1280 to 240, 3840 to 720, 1920 to 400, 2560 to 400, 960 to 180)
    private val sizes = flat + listOf(1920 to 720, 1280 to 480, 1440 to 540, 2560 to 960, 2880 to 1080, 1920 to 550, 2560 to 720, 1024 to 400,
        800 to 320, 1600 to 720, 1920 to 1080, 1280 to 800, 1024 to 600, 800 to 480)

    private fun each(check: (String, ClusterPlaces, Int, Int) -> Unit) {
        for ((w, h) in sizes) for (l in ClusterLayout.entries) for (rhd in listOf(false, true)) for (guiding in listOf(false, true)) for (charging in listOf(false, true))
            check("${l.id} ${w}x$h${if (rhd) " rhd" else ""}${if (guiding) " guiding" else ""}${if (charging) " charging" else ""}", ClusterPlaces.of(l, w.toFloat(), h.toFloat(), rhd, guiding, charging), w, h)
    }

    @Test fun everyMandatoryLightHasAPlace() = each { n, p, _, _ ->
        val arrows = setOf(Telltale.TURN_LEFT, Telltale.TURN_RIGHT, Telltale.HAZARD)          // the hazard lights are both arrows
        assertEquals(n, Telltales.MANDATORY - arrows, p.lamps.keys)
        assertEquals(n, Telltales.OPTIONAL.toSet(), p.extra.keys)
    }

    @Test fun nothingThatMustBeSeenOverlapsOrLeavesTheDisplay() = each { n, p, _, _ ->
        val all = p.safety
        val screen = Area(0f, 0f, p.frame.w, p.frame.h)
        for ((name, a) in all) { assertTrue("$n: $name on the display $a", screen.holds(a)); assertTrue("$n: $name has room", a.w > 0 && a.h > 0) }
        for (i in all.indices) for (j in i + 1 until all.size)
            assertFalse("$n: ${all[i].first} and ${all[j].first}", all[i].second.overlaps(all[j].second))
        for ((t, a) in p.extra) for ((name, b) in all) assertFalse("$n: ${t.id} over $name", a.overlaps(b))
    }

    /** The driver's own lights at the foot stand together in the middle, however many are on, and the quiet words over or beside nothing. */
    @Test fun theFootOfTheMiddle() {
        val own = Telltales.OPTIONAL.filter { it != Telltale.AUTO_HIGH_BEAM }
        for ((w, h) in flat) for (charging in listOf(false, true)) {
            val p = ClusterPlaces.of(ClusterLayout.THIRDS, w.toFloat(), h.toFloat(), charging = charging)
            assertEquals("all of them: their own places", p.extra, p.extras(Telltales.OPTIONAL))
            for (bits in 0 until (1 shl own.size)) {
                val lit = own.filterIndexed { i, _ -> bits shr i and 1 == 1 }; val at = p.extras(lit).values.toList()
                assertEquals(lit.size, at.size); if (at.isEmpty()) continue
                assertEquals("centred", p.frame.w / 2 + 1, (at.minOf { it.x } + at.maxOf { it.right }) / 2, .01f)
                // while no gear is read they stand beside the box that says so
                for (gear in listOf(true, false)) for (a in p.extras(lit, gearRead = gear).values) {
                    assertFalse(p.state(icons = true, gearRead = gear).overlaps(a))
                    for ((name, b) in p.safety) assertFalse("$name", a.overlaps(b))
                    if (!gear) assertFalse("$lit beside the box of a gear that isn't read", a.overlaps(p.noGear))
                }
            }
            for (icons in listOf(true, false)) for (gear in listOf(true, false)) for ((name, b) in p.safety) assertFalse("$name", p.state(icons, gear).overlaps(b))
            assertFalse(p.state(false, gearRead = false).overlaps(p.noGear)); for ((name, b) in p.safety) assertFalse(name, p.noGear.overlaps(b))
        }
    }

    @Test fun nothingElseLiesOnWhatMustBeSeen() = each { n, p, _, _ ->
        for ((part, a) in p.parts) {
            assertTrue("$n: $part on the display $a", Area(0f, 0f, p.frame.w, p.frame.h).holds(a) && a.w > 0 && a.h > 0)
            p.band?.let { assertFalse("$n: $part under the lights", a.overlaps(it)) }
            for ((t, b) in p.extra) assertFalse("$n: $part over ${t.id}", a.overlaps(b) && p.flat)
            // the map alone goes on under the plain ground of speed, gear and battery, which is drawn over it
            if (part == Part.MAP && !p.flat) { assertTrue("$n: the ground covers all of it", listOf(p.speed, p.unit, p.gear, p.battery).all { p.quiet.holds(it) }); continue }
            for ((name, b) in p.safety) assertFalse("$n: $part over $name", a.overlaps(b))
            // on the flat display the middle is one plain ground, and what belongs to the speed stands on it as well
            if (p.flat && part in setOf(Part.LIMIT, Part.TIME, Part.STATE, Part.GOAL)) assertTrue("$n: $part in the middle", p.quiet.holds(a))
            else assertFalse("$n: $part on the quiet ground", a.overlaps(p.quiet))
        }
        // and the parts don't stand in each other either (what stands on the map does so on purpose)
        // the card of the song is on the map, and the song alone in the map's stead: never both
        val cards = p.parts.filterKeys { it != Part.MAP && !(p.flat && it == Part.CARD) }.toList()
        if (p.flat) assertTrue("$n: the song on the map", p.parts.getValue(Part.MAP).let { m -> m.holds(p.parts.getValue(Part.CARD)) && m.holds(p.parts.getValue(Part.SONG)) })
        for (i in cards.indices) for (j in i + 1 until cards.size) assertFalse("$n: ${cards[i].first} and ${cards[j].first}", cards[i].second.overlaps(cards[j].second))
    }

    @Test fun theLightsStandOnTheirOwnGround() = each { n, p, _, _ ->
        // one band on a taller display; on the flat one each light brings its own, as big as its place, inside the middle
        val band = p.band ?: p.quiet.also { q -> assertEquals("$n: the middle third", p.frame.w / 2, q.x + q.w / 2, .01f); assertEquals(n, 640f, q.w, .01f) }
        for ((name, a) in p.safety.filter { (k, _) -> k !in setOf("speed", "unit", "gear", "battery") }) assertTrue("$n: $name", band.holds(a))
        for (a in p.extra.values) assertTrue(n, band.holds(a))
        for (a in listOf(p.speed, p.unit, p.gear, p.battery)) assertEquals(n, p.flat, band.overlaps(a))
    }

    /** Never smaller than on the driver display Driftwood had (ui/ClusterScreen.kt: 150, 34 and 44 of 480), on the same screen. */
    @Test fun atLeastAsBigAsBefore() = each { n, p, _, h ->
        val was = h / ClusterPlaces.H
        val u = p.frame.unit
        // only while the car charges in Park the battery is bigger than the speed
        val parked = p.flat && p.speedSize == ClusterPlaces.FLAT_SPEED_SMALL
        if (!parked) assertTrue("$n: speed ${p.speedSize * u} px, was ${150 * was}", p.speedSize * u >= ClusterPlaces.SPEED_LEAST * was - .1f)
        assertTrue("$n: a light ${p.lampSize * u} px", p.lampSize * u >= ClusterPlaces.LAMP_LEAST * was - .1f)
        for (a in p.lamps.values + p.extra.values) assertTrue(n, a.h * u >= ClusterPlaces.LAMP_LEAST * was - .1f)
        assertTrue("$n: the arrows", minOf(p.left.h, p.left.w) * u >= ClusterPlaces.ARROW_LEAST * was - .1f)
        // three figures fit: Sora's widest are .76 of their size, the font the speed is written in
        // on the flat display: Nunito Sans, whose figures are all .6 wide, set .03 closer; three of them may be smaller than two, but not under the least
        val least = if (parked) p.speedSize else ClusterPlaces.SPEED_LEAST * was / u
        assertTrue("$n: 200 fits ${p.speed.w} at ${p.speedSize}", if (p.flat) p.speed.w >= least * 1.71f else p.speed.w >= p.speedSize * 2.06f)
        assertTrue("$n: the figures' height", p.speed.h >= p.speedSize * (if (p.flat) .705f else .73f))
    }

    /**
     * What the rules want in millimetres, on the car's display: 1920 x 360, said to be 9.8 in across. The arrows' lit area at
     * least a circle of 3/16 in (FMVSS 108, S9.3.4.1), the words of the brake lights 3.2 mm high (FMVSS 105, 135).
     */
    @Test fun bigEnoughInMillimetres() {
        val mm = 9.8 * 25.4 / Math.hypot(1920.0, 360.0)
        val p = ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 360f)
        assertEquals("one unit is one pixel", 1f, p.frame.unit, 0f)
        // the arrow as it is drawn (TelltaleIcons.kt): a head 9 wide and 17 high and a stem of 11 by 8, on a grid of 24
        val arrow = (9 * 17 / 2.0 + 11 * 8) * Math.pow(ClusterPlaces.FLAT_ARROW / 24.0 * mm, 2.0)
        assertTrue("arrow $arrow mm2", arrow >= Math.PI * Math.pow(25.4 * 3 / 16 / 2, 2.0))
        assertTrue("and it fits its place, with air round it", 20 / 24f * ClusterPlaces.FLAT_ARROW <= p.left.w - 12 && 17 / 24f * ClusterPlaces.FLAT_ARROW <= p.left.h - 6)
        val letters = ClusterPlaces.FLAT_WORD * .705 * mm          // Nunito Sans's capitals are .705 of its size
        assertTrue("BRAKE $letters mm", letters >= 3.2)
        // the words' widths in that font: 3.38, 2.75 and 2.06 of its size, beside a symbol of 34
        for ((t, w) in listOf(Telltale.BRAKE_FAULT to 40 + 3.38f * ClusterPlaces.FLAT_WORD, Telltale.PARK_BRAKE to 40 + 2.75f * ClusterPlaces.FLAT_WORD, Telltale.ABS_FAULT to 16 + 2.06f * ClusterPlaces.FLAT_WORD))
            assertTrue("$t $w", p.lamps.getValue(t).w >= w)
        // The high beam: 184 of the 576 parts of its drawing's grid are lit (TelltaleIcons.kt; the finished picture is counted in
        // ClusterBoardScreensTest). The rule asks for the lit area, not for the symbol's width (S9.5.1).
        val beam = 184 * Math.pow(ClusterPlaces.FLAT_BEAM / 24.0 * mm, 2.0)
        assertTrue("high beam $beam mm2", beam >= Math.PI * Math.pow(25.4 * 3 / 16 / 2, 2.0))
        val place = p.lamps.getValue(Telltale.HIGH_BEAM)
        assertTrue("and it fits its place", 20 / 24f * ClusterPlaces.FLAT_BEAM <= place.w && 14.8f / 24f * ClusterPlaces.FLAT_BEAM <= place.h)
    }

    /** A light is where it is: the same in every layout, on either side of the car, on a trip or not, driving or charging. */
    @Test fun aLightNeverMoves() {
        for ((w, h) in sizes) {
            val all = ClusterLayout.entries.flatMap { l -> listOf(false, true).flatMap { r -> listOf(false, true).flatMap { g -> listOf(false, true).map { c -> ClusterPlaces.of(l, w.toFloat(), h.toFloat(), r, g, c) } } } }
            for (p in all) {
                assertEquals(all[0].lamps, p.lamps); assertEquals(all[0].left, p.left); assertEquals(all[0].right, p.right)
                assertEquals(all[0].words, p.words); assertEquals(all[0].extra, p.extra)
                if (p.flat) { assertEquals("and so is the gear", all[0].gear, p.gear); assertEquals(all[0].quiet, p.quiet) }
            }
            // left is left, whichever side the wheel is on
            assertTrue(all[0].left.x < all[0].right.x)
        }
    }

    @Test fun redBeforeAmberBeforeTheRest() {
        assertEquals(ClusterPlaces.ORDER.sortedBy { it.color.ordinal }, ClusterPlaces.ORDER)
        assertTrue(TelltaleColor.RED.ordinal < TelltaleColor.AMBER.ordinal)
        for ((w, h) in listOf(1920 to 360, 1920 to 720)) {
            val p = ClusterPlaces.of(ClusterLayout.THIRDS, w.toFloat(), h.toFloat())
            val red = p.lamps.filterKeys { it.color == TelltaleColor.RED }.values; val amber = p.lamps.filterKeys { it.color == TelltaleColor.AMBER }.values
            assertTrue(red.maxOf { it.right } < amber.minOf { it.x })
            // on the car's display the speed stands between the two
            if (p.flat) { assertTrue(red.maxOf { it.right } <= p.frame.w / 2); assertTrue(amber.minOf { it.x } >= p.speed.right) }
        }
    }

    /** All nineteen lights and both arrows fit at once on the car's display, near the speed: none ever waits for another. */
    @Test fun roomForAllOfThemAtOnce() {
        val p = ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 360f)
        assertEquals(19, p.lamps.size); assertEquals(19, p.lamps.values.distinct().size)
        for ((t, a) in p.lamps) assertTrue("$t is in the middle third $a", a.x >= 640 && a.right <= 1280)
        // air between them: 4 at least from row to row, 6 beside each other
        val all = p.lamps.values.toList() + p.left + p.right
        for (i in all.indices) for (j in i + 1 until all.size) {
            val a = all[i]; val b = all[j]
            val across = maxOf(a.x, b.x) - minOf(a.right, b.right); val down = maxOf(a.y, b.y) - minOf(a.bottom, b.bottom)
            assertTrue("$a $b", across >= 6 || down >= 4)
        }
    }

    /** The chosen layout: the map's third, the song's card at its bottom left, the speed in the middle, the way ahead's card. */
    @Test fun asTheDrawing() {
        val p = ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 360f)
        assertEquals(Area(0f, 0f, 640f, 360f), p.parts.getValue(Part.MAP)); assertEquals(Area(20f, 232f, 300f, 108f), p.parts.getValue(Part.CARD))
        assertEquals(Area(1300f, 20f, 596f, 320f), p.parts.getValue(Part.TRIP))
        assertEquals("the speed in the middle", 960f, p.speed.x + p.speed.w / 2, 0f); assertEquals(200f, p.speedSize, 0f)
        assertTrue("the limit beside it", p.parts.getValue(Part.LIMIT).x > p.speed.right && p.parts.getValue(Part.LIMIT).y > p.speed.y)
        assertTrue("the warnings' words: air over them and under them", p.words.y - p.unit.bottom >= 8 && p.gear.y - p.words.bottom >= 4)
        assertTrue("gear below left, battery below right", p.gear.right < 960 && p.battery.x > 960 && p.gear.y > p.unit.bottom && p.battery.y > p.unit.bottom)
        // charging, percent and speed change places, and nothing else moves
        val c = ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 360f, charging = true)
        assertTrue(c.battery.holds(p.speed)); assertTrue(p.battery.holds(c.speed) && p.battery.holds(c.unit)); assertEquals(p.lamps, c.lamps)
        assertEquals("the percent it charges to is no road sign", p.parts - Part.LIMIT, c.parts - Part.GOAL); assertTrue(c.parts.getValue(Part.GOAL).x > c.battery.right)
        assertFalse("a taller display keeps the battery where it is", ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 720f, charging = true).flat)
    }

    @Test fun speedStandsOnTheDriversSide() {
        for (l in listOf(ClusterLayout.THIRDS, ClusterLayout.MUSIC)) {
            val left = ClusterPlaces.of(l, 1920f, 720f, rhd = false, guiding = true); val right = ClusterPlaces.of(l, 1920f, 720f, rhd = true, guiding = true)
            assertTrue(left.speed.right < left.frame.w / 2); assertTrue(right.speed.x > right.frame.w / 2)
            for (part in listOf(Part.TURN, Part.ARRIVAL, Part.LIMIT)) assertEquals(left.parts.getValue(part).mirrored(left.frame.w), right.parts.getValue(part))
        }
        assertEquals("the map goes from edge to edge", 0f to 1280f, ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 720f).let { it.parts.getValue(Part.MAP).x to it.parts.getValue(Part.MAP).right })
    }

    /** Range (with the battery), power, outside temperature, time and the next turn have a place in every layout of ours. */
    @Test fun everythingHasItsPlace() {
        // on the car's display: the time with the temperature, the power in the line over the driver's lights, the turn in its third
        for (l in ClusterLayout.entries) assertTrue(ClusterPlaces.of(l, 1920f, 360f).parts.keys.containsAll(listOf(Part.TIME, Part.STATE, Part.TRIP, Part.LIMIT, Part.SONG, Part.MAP)))
        for (l in listOf(ClusterLayout.CALM, ClusterLayout.THIRDS, ClusterLayout.MUSIC)) {
            val p = ClusterPlaces.of(l, 1920f, 720f, guiding = true).parts.keys
            assertTrue("$l: $p", p.containsAll(listOf(Part.POWER, Part.OUTSIDE, Part.TIME, Part.STATE)))
            assertTrue("$l: the next turn", Part.TURN in p || l == ClusterLayout.CALM && Part.LINE in p)
            assertTrue("$l: the battery on arrival", l == ClusterLayout.CALM || Part.ARRIVAL in p)
        }
        assertTrue(ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 720f, guiding = true).parts.keys.containsAll(listOf(Part.MAP, Part.LIMIT, Part.ARRIVAL)))
    }

    @Test fun whichLayoutsALookOffers() {
        assertEquals(listOf("thirds", "calm", "music"), ClusterLayout.offered(stock = true).map { it.id })
        assertEquals("gauges", ClusterLayout.offered(stock = false).first().id)
        assertEquals("nothing picked: the look's own", ClusterLayout.THIRDS, ClusterLayout.of(null, stock = true))
        assertEquals(ClusterLayout.GAUGES, ClusterLayout.of(null, stock = false))
        assertEquals(ClusterLayout.MUSIC, ClusterLayout.of("music", stock = false))
        assertEquals("one that look doesn't have", ClusterLayout.THIRDS, ClusterLayout.of("gauges", stock = true))
        assertEquals(ClusterLayout.THIRDS, ClusterLayout.of("nonsense", stock = true))
    }
}

/** The parts for a rectangle inside the car's own display, 1920 x 360. */
class InlayPlacesTest {
    private val all = InlayPart.entries.toSet()

    private fun of(w: Int, h: Int, wants: Set<InlayPart> = all, guiding: Boolean = true, song: Boolean = true, charging: Boolean = false, free: Int = 0, u: Float = 1f, centred: Boolean = false) =
        InlayPlaces.of(w.toFloat(), h.toFloat(), u, wants, guiding, song, charging, free.toFloat(), centred)

    @Test fun insideTheRectangleAndNeverOnEachOther() {
        for (w in 120..1900 step 89) for (h in 40..360 step 23) for (g in listOf(true, false)) for (s in listOf(true, false)) for (c in listOf(true, false)) for (free in listOf(0, 100)) for (mid in listOf(true, false))
            for (wants in listOf(all, all - InlayPart.TURN, setOf(InlayPart.SONG, InlayPart.LINE), setOf(InlayPart.MAP), setOf(InlayPart.TURN), emptySet())) {
                val p = of(w, h, wants, g, s, c, free, centred = mid); val n = "${w}x$h guiding $g song $s charging $c free $free wants $wants: $p"
                val box = Area(0f, free.toFloat(), w.toFloat(), (h - free).toFloat())
                assertTrue(n, p.keys.all { it in wants })
                for (a in p.values) { assertTrue(n, box.holds(a)); assertTrue(n, a.w > 0 && a.h > 0) }
                // song and turn may stand on the map, on purpose, and nothing on anything else
                val l = p.filterKeys { it != InlayPart.MAP }.values.toList()
                for (i in l.indices) for (j in i + 1 until l.size) assertFalse(n, l[i].overlaps(l[j]))
                p[InlayPart.MAP]?.let { m -> for (a in l) assertTrue(n, m.holds(a) || !m.overlaps(a)) }
                if (!g) assertFalse(n, InlayPart.TURN in p)
                if (!s) assertFalse(n, InlayPart.SONG in p)
                if (InlayPart.MAP in p) assertTrue("a map has a road ahead: $n", h - free >= InlayPlaces.MAP_H)
                if (InlayPart.CHARGE in p) assertTrue(n, c && InlayPart.MAP !in p)
            }
    }

    /** What is likely on the car as it is: the left third, the left two thirds, and a place in the middle with the car's turn card on it. */
    @Test fun theCarsOwnPlaces() {
        val third = of(640, 360)
        assertEquals("the same as on Driftwood's own display", ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 360f).parts.let { it[Part.MAP] to it[Part.CARD] }, third[InlayPart.MAP] to third[InlayPart.SONG])
        assertEquals(Area(0f, 0f, 1280f, 360f), of(1280, 360).getValue(InlayPart.MAP))
        val middle = of(1050, 360, free = 100)
        assertEquals("the car's card has the top to itself", Area(0f, 100f, 1050f, 260f), middle.getValue(InlayPart.MAP)); assertEquals(Area(20f, 232f, 300f, 108f), middle.getValue(InlayPart.SONG))
        assertFalse("no arrow of ours unless asked for", InlayPart.TURN in of(1280, 360, org.oceanlive.nova.ui.INLAY_PARTS))
        assertTrue("and never where the map's top is all there is", InlayPart.TURN in of(1280, 360))
    }

    @Test fun charging() {
        val third = of(640, 360, charging = true)
        assertEquals(setOf(InlayPart.CHARGE, InlayPart.SONG), third.keys); assertEquals("the song under it from edge to edge", Area(24f, 232f, 592f, 108f), third.getValue(InlayPart.SONG))
        assertTrue(third.getValue(InlayPart.CHARGE).h >= 200)
        val two = of(1280, 360, charging = true)
        assertEquals("the same two thirds as on Driftwood's own display", ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 360f, charging = true).parts[Part.SONG], two[InlayPart.SONG])
        assertEquals(Area(640f, 0f, 640f, 360f), two[InlayPart.CHARGE])
        val middle = of(1050, 360, charging = true, free = 100, centred = true)
        assertEquals(Area(410f, 100f, 640f, 260f), middle[InlayPart.CHARGE]); assertTrue(middle.getValue(InlayPart.SONG).let { it.right <= 410 && it.h == 108f && it.w > 300 })
        assertEquals(setOf(InlayPart.CHARGE), of(640, 360, song = false, charging = true).keys)
        assertEquals("alone in the middle of a middle", 525f, of(1050, 360, song = false, charging = true, centred = true).getValue(InlayPart.CHARGE).let { it.x + it.w / 2 }, .1f)
    }

    @Test fun theOtherShapes() {
        assertEquals("small: one line", setOf(InlayPart.LINE), of(400, 90).keys)
        assertEquals(setOf(InlayPart.LINE), of(280, 300).keys)
        // low: no strip of a map, but the next turn if it is asked for, the song, or the line
        val low = of(1000, 150, org.oceanlive.nova.ui.INLAY_PARTS, centred = true)
        assertEquals(setOf(InlayPart.SONG), low.keys); assertEquals("in the middle of its place", 500f, low.getValue(InlayPart.SONG).let { it.x + it.w / 2 }, .1f)
        assertEquals("from the display's edge: at the edge", 24f, of(1000, 150, org.oceanlive.nova.ui.INLAY_PARTS).getValue(InlayPart.SONG).x, 0f)
        assertEquals(setOf(InlayPart.TURN, InlayPart.SONG), of(1000, 150).keys); assertEquals("no room for both: the turn", setOf(InlayPart.TURN), of(600, 150).keys)
        assertEquals(setOf(InlayPart.LINE), of(1000, 150, org.oceanlive.nova.ui.INLAY_PARTS, song = false).keys)
        assertEquals(setOf(InlayPart.MAP), of(1200, 330, guiding = false, song = false).keys)
        assertEquals(setOf(InlayPart.SONG), of(600, 300, setOf(InlayPart.SONG), guiding = true).keys)
        assertEquals("twice the pixels, the same places", of(640, 360), of(1280, 720, u = 2f))
    }
}
