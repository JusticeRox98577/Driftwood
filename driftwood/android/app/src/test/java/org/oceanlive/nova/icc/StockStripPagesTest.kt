package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.icc.ClimatePages.Held
import org.oceanlive.nova.icc.ClimatePages.Readings
import org.oceanlive.nova.icc.ClimatePages.Sent
import org.oceanlive.nova.icc.ClimatePages.Slot
import org.oceanlive.nova.icc.StockStripPages.Act
import org.oceanlive.nova.icc.StockStripPages.Align
import org.oceanlive.nova.icc.StockStripPages.Ink
import org.oceanlive.nova.icc.StockStripPages.Item
import org.oceanlive.nova.icc.StockStripPages.Pic
import org.oceanlive.nova.icc.StockStripPages.Sign
import org.oceanlive.nova.icc.StockStripPages.Word
import org.oceanlive.nova.ui.StripPic

/** The Stock look's strip on the lower screen: where everything is, what it shows, and what a tap or a slide does. */
class StockStripPagesTest {
    private val p = StockStripPages
    /** A car that has climate power and SYNC, and one that reports neither. */
    private val has = StockClimate.Offers.FIRST; private val hasnt = has.copy(power = false, sync = false)
    private val all = (0 until p.PAGES).flatMap { page -> listOf(false, true).flatMap { rhd -> listOf(hasnt, has, has.copy(sync = false), has.copy(power = false)).map { Triple(page, rhd, it) } } }

    /** A letter's width as a part of the text size: about that of the car's own wide font, and one far wider. */
    private fun font(wide: Float): (String, Float) -> Float = { t, size -> t.sumOf { c -> (when (c) { '.', ' ' -> .3; '°' -> .42; '-' -> .45; 'I' -> .3; 'M', 'm' -> .95; else -> .68 }) }.toFloat() * size * wide }
    private val fonts = listOf(font(1f), font(1.6f))

    private val on = Control.entries.filter { it.toggle }.associateWith { true as Boolean? }
    private val usual = Readings(driverT = 22.0, passengerT = 21.0, fan = 3, volume = 12, volumeMax = 40, toggles = on.mapValues { false }, airflow = 2, power = true, sync = false)

    // ---- the places ----

    /** Every pixel of the display belongs to one place and one tap target, each at least 48 dp (38 px) wide. */
    @Test fun noGapsAndNothingTooSmall() {
        for ((page, rhd, new) in all) {
            val what = "view $page, right-hand $rhd, a car with $new"
            val places = p.places(page, rhd, new); val taps = p.targets(page, rhd, new)
            for (l in listOf(places.map { it.left to it.right }, taps.map { it.left to it.right })) {
                assertEquals(what, 0f, l.first().first, 0f); assertEquals(what, p.W, l.last().second, 0f)
                for ((a, b) in l.zipWithNext()) assertEquals(what, a.second, b.first, 0f)
                assertTrue("$what: ${l.minOf { it.second - it.first }}", l.all { it.second - it.first >= 38f })
            }
            for (x in places) assertTrue("$what: ${x.item} is drawn inside its own place", x.from >= x.left && x.to <= x.right)
            // the minus and plus are as wide as on the other looks' strip
            for (t in taps) if (t.act is Act.Step) assertTrue("$what: ${t.w}", t.w >= ClimatePages.STEP_HIT_PX)
            // outside the edges the end places count
            assertEquals(taps.first().act, p.hit(-5f, page, rhd, new)); assertEquals(taps.last().act, p.hit(p.W + 5f, page, rhd, new))
            for (t in taps) { assertEquals(t.act, p.hit(t.left, page, rhd, new)); assertEquals(t.act, p.hit(t.right - .01f, page, rhd, new)) }
        }
    }

    @Test fun firstViewAddsClimateBetweenTheDefrosters() {
        val l = p.places(p.STOCK, rhd = false, has = has)
        assertEquals(listOf(Item.DRIVER, Item.FAN, Item.FRONT, Item.CLIMATE, Item.REAR, Item.VOLUME, Item.PASSENGER), l.map { it.item })
        assertEquals(listOf(3, 276, 447, 551, 747, 892, 1118), l.map { Math.round(it.from) })
        assertEquals(listOf(162, 394, 533, 729, 833, 1039, 1277), l.map { Math.round(it.to) })
        // the pictures and figures in them, as the picture of the goal has them
        val m = p.marks(p.STOCK, usual, true, false, has, font(1f))
        assertEquals(listOf(StripPic.FAN to 253, StripPic.FRONT to 456, StripPic.REAR to 756, StripPic.SPEAKER to 916), m.filterIsInstance<Pic>().map { it.pic to Math.round(it.x) })
        assertEquals(listOf("72°" to 3, "3" to 321, "CLIMATE" to 640, "12" to 984, "70°" to 1277), m.filterIsInstance<Word>().map { it.text to Math.round(it.x) })
        assertEquals(Align.RIGHT, m.filterIsInstance<Word>().last().align)
        assertTrue(m.filterIsInstance<Word>().all { (if (it.text == "CLIMATE") it.size in 32f..33f else it.size == 48f) && it.ink == Ink.WHITE }); assertTrue(m.none { it is Sign })
    }

    /**
     * With the wheel on the right the temperatures change ends and the rest stays over the car's own keys; the second view is
     * mirrored. Minus stays left of plus and a figure right of its picture.
     */
    @Test fun rightHandDrive() {
        p.places(p.COMFORT, rhd = false, has = has).zip(p.places(p.COMFORT, rhd = true, has = has).reversed()).forEach { (a, b) ->
            assertEquals(a.item, b.item); assertEquals(p.W - a.to, b.from, .01f); assertEquals(p.W - a.right, b.left, .01f)
        }
        for (page in listOf(p.STOCK, p.ADJUST)) {
            val l = p.places(page, rhd = false, has = has); val r = p.places(page, rhd = true, has = has)
            assertEquals(l.map { listOf(it.from, it.to, it.left, it.right) }, r.map { listOf(it.from, it.to, it.left, it.right) })
            assertEquals(listOf(Item.PASSENGER, Item.DRIVER), listOf(r.first().item, r.last().item))
            assertEquals(l.map { it.item }.drop(1).dropLast(1), r.map { it.item }.drop(1).dropLast(1))
        }
        for (rhd in listOf(false, true)) assertEquals(listOf(-1, 1, -1, 1, -1, 1, -1, 1), p.targets(p.ADJUST, rhd, has).mapNotNull { (it.act as? Act.Step)?.dir })
        assertEquals(Act.Step(Slot.Temp(false), -1), p.hit(5f, p.ADJUST, true, has)); assertEquals(Act.Step(Slot.Temp(true), 1), p.hit(1275f, p.ADJUST, true, has))
        // a seat's picture is the one for its side of the car, its level the driver's or the passenger's
        val m = p.marks(p.COMFORT, usual.copy(seats = mapOf(true to 3, false to 1)), true, true, has, font(1f)).filterIsInstance<Pic>()
        assertEquals(StripPic.SEAT_LEFT_1, m.first().pic); assertEquals(StripPic.SEAT_RIGHT_3, m.last().pic)
    }

    // ---- taps ----

    @Test fun tapsAsInTheCar() {
        val t = p.targets(p.STOCK, rhd = false, has = has).map { it.act }
        assertEquals(listOf(Act.Sync, Act.Power, Act.Press(Slot.Toggle(Control.FRONT_DEFROST)), Act.Press(Slot.OpenClimate), Act.Press(Slot.Toggle(Control.REAR_DEFROST)), Act.Mute, Act.Sync), t)
        assertEquals(listOf(Slot.Seat(true), Slot.Toggle(Control.WHEEL_HEAT), Slot.Toggle(Control.AC), Slot.Toggle(Control.AUTO), Slot.OpenClimate, null, Slot.Toggle(Control.RECIRC), Slot.Airflow(true), Slot.Seat(false)),
            p.targets(p.COMFORT, false, has).map { (it.act as? Act.Press)?.slot })
        assertEquals(Act.Sync, p.targets(p.COMFORT, false, has)[5].act)
        assertEquals(listOf(Act.Step(Slot.Temp(true), -1), Act.None, Act.Step(Slot.Temp(true), 1), Act.Step(Slot.Fan, -1), Act.None, Act.Step(Slot.Fan, 1), Act.Press(Slot.MaxAc), Act.Press(Slot.OpenClimate),
            Act.Step(Slot.Volume, -1), Act.Mute, Act.Step(Slot.Volume, 1), Act.Step(Slot.Temp(false), -1), Act.None, Act.Step(Slot.Temp(false), 1)), p.targets(p.ADJUST, false, has).map { it.act })
    }

    /** Between minus and plus nobody could say which way a tap goes: it does nothing there, on the figure and on the fan. */
    @Test fun aFigureOnTheThirdViewDoesNothing() {
        for (rhd in listOf(false, true)) for (x in p.places(p.ADJUST, rhd, has).filter { it.item in setOf(Item.DRIVER, Item.PASSENGER, Item.FAN) }) {
            for (d in listOf(-21f, 0f, 21f)) assertEquals("${x.item}", Act.None, p.hit(x.mid + d, p.ADJUST, rhd, has))
            assertEquals(-1, (p.hit(x.mid - 23f, p.ADJUST, rhd, has) as Act.Step).dir); assertEquals(1, (p.hit(x.mid + 23f, p.ADJUST, rhd, has) as Act.Step).dir)
        }
        for (t in p.targets(p.ADJUST, false, has)) if (t.act is Act.Step && (t.act as Act.Step).slot != Slot.Volume) assertTrue("${t.w}", t.w >= 80f)
    }

    /** On the third view every place is as far from the next, and every minus and plus at least 28 px (6 mm) from where another control's taps begin. */
    @Test fun theThirdViewsSpaces() {
        for (rhd in listOf(false, true)) {
            val l = p.places(p.ADJUST, rhd, has)
            for ((a, b) in l.zipWithNext()) assertEquals("${a.item} ${b.item}", 22.8f, b.from - a.to, .1f)
            for (s in p.marks(p.ADJUST, usual, true, rhd, has, font(1f)).filterIsInstance<Sign>()) {
                val at = l.first { s.x < it.right }
                if (at.left > 0f) assertTrue("${at.item} ${s.x - at.left}", s.x - at.left >= 28f)
                if (at.right < p.W) assertTrue("${at.item} ${at.right - s.x}", at.right - s.x >= 28f)
            }
        }
    }

    /** What lights up for a tap is round the sign that was touched, and never in another control's place. */
    @Test fun theTouchedPlaceLightsUp() {
        for ((page, rhd, new) in all) {
            val marks = p.marks(page, usual, true, rhd, new, font(1f))
            for (t in p.targets(page, rhd, new)) if (t.act != Act.None) {
                val (from, to) = p.lit(t, page, rhd, new); val what = "view $page, right-hand $rhd, ${t.act}: $from $to"
                assertTrue(what, to - from >= 38f && (from >= t.left || t.left == 0f) && (to <= t.right || t.right == p.W))
                (t.act as? Act.Step)?.let { a -> assertEquals(what, 1, marks.count { it is Sign && it.plus == a.dir > 0 && it.x > from + 20 && it.x < to - 20 }) }
            }
        }
        assertTrue(p.LIT_BOTTOM < p.BAR_TOP)
    }

    /** A car that reports neither SYNC nor its climate's switch: a tap brings the minus and plus, and SYNC isn't there. */
    @Test fun aCarWithoutTheTwo() {
        for (rhd in listOf(false, true)) {
            for (page in 0 until p.PAGES) for (t in p.targets(page, rhd, has = hasnt)) assertFalse("$page", t.act == Act.Sync || t.act == Act.Power)
            assertEquals(3, p.targets(p.STOCK, rhd, hasnt).count { it.act == Act.ToAdjust })
            assertTrue(p.places(p.COMFORT, rhd, hasnt).let { l -> l.size == 8 && l.none { it.item == Item.SYNC } })
            assertTrue(p.marks(p.COMFORT, usual, true, rhd, hasnt, font(1f)).none { it is Word && it.text == "SYNC" })
        }
        assertTrue(p.targets(p.ADJUST, false, hasnt).none { it.act == Act.ToAdjust })
    }

    /** Nothing the other looks' strip can do is missing (its places for seat cooling only say that there is none). */
    @Test fun nothingIsLost() {
        val here = (0 until p.PAGES).flatMap { p.targets(it, rhd = false, has = hasnt) }.map { it.act }
        for (page in 0 until ClimatePages.PAGES) for (s in ClimatePages.page(page)) when {
            s is Slot.SeatCool -> {}
            s is Slot.Airflow -> assertTrue(Act.Press(Slot.Airflow(true)) in here)
            ClimatePages.adjustable(s) -> assertTrue("$s", Act.Step(s, -1) in here && Act.Step(s, 1) in here)
            else -> assertTrue("$s", Act.Press(s) in here)
        }
        assertTrue(Act.Mute in here)
    }

    /** Seats go as on every other strip: first 3, then 2, 1 and off, from the level last sent. */
    @Test fun seats() {
        val s = (p.targets(p.COMFORT, false, hasnt).first().act as Act.Press).slot
        assertEquals(listOf(3, 2, 1, 0, 3), listOf(null, 3, 2, 1, 0).map { ClimatePages.valueFor(s, it) })
    }

    @Test fun theWindshieldDefrostTakesOneTapInTwoSeconds() {
        assertTrue(p.frontMayGo(Long.MAX_VALUE / 2)); assertTrue(p.frontMayGo(2_000)); assertFalse(p.frontMayGo(1_999)); assertFalse(p.frontMayGo(0))
    }

    @Test fun whichWayTheFanSwitchesTheClimate() {
        assertEquals(false, p.powerPress(usual)); assertEquals(true, p.powerPress(usual.copy(power = false, fan = 0)))
        assertEquals("it blows no air: on", true, p.powerPress(usual.copy(fan = 0)))
        assertNull("not read: nobody knows which way", p.powerPress(usual.copy(power = null)))
    }

    // ---- sliding ----

    @Test fun theBarFollowsTheFinger() {
        val slop = ClimatePages.TAP_SLOP_PX
        assertEquals(0f, p.follow(0f, -slop), 0f); assertEquals(0f, p.follow(0f, slop - 1), 0f)
        assertEquals(.5f, p.follow(0f, -slop - 640f), .001f); assertEquals(1.5f, p.follow(2f, slop + 640f), .001f)
        // the bright part goes the same way as the views, and never leaves the track
        var last = -1f
        for (k in 0..40) p.thumb(k / 20f).let { x -> assertTrue(x > last && x >= p.BAR_LEFT && x + p.BAR_W / p.PAGES <= p.BAR_LEFT + p.BAR_W + .01f); last = x }
        assertEquals(listOf(520f, 600f, 680f), listOf(0f, 1f, 2f).map { p.thumb(it) })
        // past the ends: stiffly, and the bar stays
        assertTrue(p.follow(0f, 400f).let { it < 0f && it > -.1f }); assertTrue(p.follow(2f, -400f).let { it > 2f && it < 2.1f })
        assertEquals(p.BAR_LEFT, p.thumb(-.2f), 0f); assertEquals(680f, p.thumb(2.3f), 0f)
        assertEquals(640f, p.BAR_LEFT + p.BAR_W / 2, 0f)
        // the same snap as on the other looks' strip: as many views
        assertEquals(ClimatePages.PAGES, p.PAGES)
    }

    // ---- what is shown ----

    private fun words(page: Int, r: Readings, fahrenheit: Boolean = true, rhd: Boolean = false, new: StockClimate.Offers = has) = p.marks(page, r, fahrenheit, rhd, new, font(1f)).filterIsInstance<Word>()
    private fun pics(page: Int, r: Readings) = p.marks(page, r, true, false, has, font(1f)).filterIsInstance<Pic>()

    @Test fun temperatures() {
        assertEquals("72°" to Ink.WHITE, p.temp(22.0, false, true)); assertEquals("21.5°" to Ink.WHITE, p.temp(21.5, false, false))
        assertEquals("HI" to Ink.HI, p.temp(32.5, false, true)); assertEquals("LO" to Ink.LO, p.temp(17.5, false, false))
        assertEquals("OFF" to Ink.GREY, p.temp(22.0, true, true)); assertEquals("--" to Ink.GREY, p.temp(null, false, true)); assertEquals("--" to Ink.GREY, p.temp(Double.NaN, false, true))
    }

    /** Nothing read yet: grey, and not one figure. */
    @Test fun nothingReadYet() {
        for ((page, rhd, new) in all) {
            val m = p.marks(page, Readings(), false, rhd, new, font(1f))
            for (w in m.filterIsInstance<Word>()) assertFalse("$page: ${w.text}", w.text.any { it.isDigit() } || w.text in setOf("OFF", "HI", "LO") || w.ink == Ink.ON)
            assertTrue(m.filterIsInstance<Pic>().none { it.ink == Ink.ON || it.ink == Ink.HEAT || it.pic == StripPic.LINK || it.pic == StripPic.MUTED || it.pic == StripPic.FAN_OFF })
        }
        assertEquals(listOf("--", "--", "CLIMATE", "--", "--"), words(p.STOCK, Readings()).map { it.text }); assertTrue(words(p.STOCK, Readings()).all { it.ink == (if (it.text == "CLIMATE") Ink.WHITE else Ink.GREY) })
        assertTrue(pics(p.STOCK, Readings()).all { it.ink == Ink.GREY })
        assertEquals(StripPic.AIR_NONE, pics(p.COMFORT, Readings())[3].pic)
    }

    @Test fun climateOffAndFanOff() {
        val off = usual.copy(power = false, fan = 0, sync = true)
        assertEquals(listOf("OFF" to Ink.GREY, "CLIMATE" to Ink.WHITE, "12" to Ink.WHITE, "OFF" to Ink.GREY), words(p.STOCK, off).map { it.text to it.ink })
        assertEquals(Pic(StripPic.FAN_OFF, pics(p.STOCK, off)[0].x, 0f, Ink.GREY), pics(p.STOCK, off)[0]); assertTrue(pics(p.STOCK, off).none { it.pic == StripPic.LINK })
        // an A/C that reads on, or a fan that runs, says that it isn't off
        assertFalse(p.off(off.copy(toggles = on))); assertFalse(p.off(off.copy(fan = 3))); assertTrue(p.off(off.copy(fan = null)))
        assertEquals("then the temperatures stay in sight", listOf("72°", "3", "CLIMATE", "12", "70°"), words(p.STOCK, off.copy(fan = 3)).map { it.text })
        // the fan alone: no figure, but the temperatures stay
        for (r in listOf(usual.copy(fan = 0), usual.copy(fanOff = true))) {
            assertEquals(listOf("72°", "CLIMATE", "12", "70°"), words(p.STOCK, r).map { it.text }); assertEquals(StripPic.FAN_OFF, pics(p.STOCK, r)[0].pic)
        }
    }

    @Test fun litAndMuted() {
        val r = usual.copy(toggles = on, sync = true, maxAc = true, muted = true, volume = 0)
        assertEquals(listOf(StripPic.LINK to Ink.WHITE, StripPic.FAN to Ink.WHITE, StripPic.FRONT to Ink.ON, StripPic.REAR to Ink.ON, StripPic.MUTED to Ink.WHITE, StripPic.LINK to Ink.WHITE),
            pics(p.STOCK, r).map { it.pic to it.ink })
        assertEquals("no figure while it is muted", listOf("72°", "3", "CLIMATE", "70°"), words(p.STOCK, r).map { it.text })
        assertEquals(listOf(Ink.ON, Ink.ON, Ink.WHITE, Ink.ON), words(p.COMFORT, r).map { it.ink }); assertEquals(Ink.HEAT, pics(p.COMFORT, r)[1].ink); assertEquals(Ink.ON, pics(p.COMFORT, r)[2].ink)
        assertEquals(Ink.ON, words(p.ADJUST, r).first { it.text == "MAX A/C" }.ink); assertEquals(Ink.WHITE, words(p.ADJUST, usual).first { it.text == "MAX A/C" }.ink)
        assertEquals(listOf(StripPic.AIR_FACE, StripPic.AIR_FACE_FLOOR, StripPic.AIR_FLOOR, StripPic.AIR_FLOOR_WINDOW, StripPic.AIR_WINDOW, StripPic.AIR_NONE, StripPic.AIR_NONE),
            listOf(1, 2, 3, 4, 5, 0, null).map { StripPic.air(it) })
        assertEquals(StripPic.SEAT_LEFT_3, StripPic.seat(true, 9)); assertEquals(StripPic.SEAT_RIGHT_0, StripPic.seat(false, -1))
    }

    /** The longest figures in °F and °C, in the car's wide font and in one far wider: whole, apart from their neighbours, and never in another's place. */
    @Test fun nothingIsCutOrTouches() {
        val long = listOf(true to usual.copy(driverT = 31.5, passengerT = 32.0, fan = 7, volume = 40, sync = true), false to usual.copy(driverT = 21.5, passengerT = 29.5, fan = 7, volume = 40, sync = true),
            false to Readings(), true to usual.copy(driverT = 32.5, passengerT = 17.5, sync = true, fan = 0), true to usual.copy(power = false, fan = 0))
        for (width in fonts) for ((page, rhd, new) in all) for ((f, r) in long) {
            val m = p.marks(page, r, f, rhd, new, width); val places = p.places(page, rhd, new)
            val spans = m.map { span(it, width) }.sortedBy { it.first }
            val what = "view $page, right-hand $rhd, °F $f, $r"
            assertTrue(what, spans.first().first >= 0f && spans.last().second <= p.W)
            for ((a, b) in spans.zipWithNext()) assertTrue("$what: $a $b", a.second <= b.first + .01f)
            for (s in spans) assertEquals("$what: $s", 1, places.count { s.first >= it.left && s.second <= it.right })
        }
        // at full size where the font is about as wide as the car's
        for ((f, r) in long) assertTrue(p.marks(p.STOCK, r, f, false, has, font(1f)).filterIsInstance<Word>().all { if (it.text == "CLIMATE") it.size in 32f..33f else it.size == p.TEXT_PX })
    }

    // ---- the car's readings ----

    /** Two more in the strip's own request, still one request, and only for this strip. */
    @Test fun confirmedSeatLevelsOutrankOldCommandsIndependently() {
        val initial = usual.copy(seats = mapOf(true to 0, false to 3))
        val raw = List<String?>(ClimatePages.STATUS_PROPS.size + 2) { null }
        for (n in 1..4) {
            assertEquals(mapOf(true to 4 - n, false to n - 1),
                p.more(raw + n.toString() + (5 - n).toString(), initial).seats)
        }
        assertEquals(mapOf(true to 2, false to 3), p.more(raw + "2" + "255", initial).seats)
        assertEquals(initial.seats, p.more(raw, initial).seats)
    }

    @Test fun climateLabelIsSmallerThanBothModeLabels() {
        for (font in fonts) {
            val words = p.marks(p.COMFORT, usual, true, false, has, font).filterIsInstance<Word>()
            val size = words.single { it.text == "CLIMATE" }.size
            for (text in listOf("AUTO", "SYNC")) {
                val limit = words.single { it.text == text }.size * .85f
                assertTrue(size > 0f && size <= limit + .01f)
            }
        }
    }

    @Test fun shortcutStaysCentered() {
        for (o in listOf(has, hasnt)) for (rhd in listOf(true, false)) for (page in listOf(p.STOCK, p.COMFORT)) {
            assertEquals(Act.Press(Slot.OpenClimate), p.hit(640f, page, rhd, o))
            assertEquals(640f, p.places(page, rhd, o).single { it.item == Item.CLIMATE }.mid, .01f)
        }
    }

    @Test fun oneRequestStill() {
        val names = ClimatePages.STATUS_PROPS + p.MORE_STATUS + p.SEAT_STATUS
        assertTrue(names.size <= VhalBridge.MAX_BATCH); assertEquals(names, names.distinct()); assertTrue(names.all { it in VhalProps.byName })
        val raw = List<String?>(ClimatePages.STATUS_PROPS.size) { null }
        assertEquals(true to false, p.more(raw + "1" + "0", Readings()).let { it.power to it.sync }); assertEquals(false to true, p.more(raw + "2" + "1.0", Readings()).let { it.power to it.sync })
        assertEquals("no answer, or not asked: not known", null to null, p.more(raw, Readings(power = true, sync = true)).let { it.power to it.sync })
        assertEquals(null to null, p.more(emptyList(), Readings(power = true, sync = true)).let { it.power to it.sync })
    }

    /** What the strip's request brought tells which of the two the car has, also once they are left out of it. */
    @Test fun theTwoAreThereWhileTheCarReportsThem() {
        val names = ClimatePages.STATUS_PROPS; val raw = List<String?>(names.size) { "1" }
        assertEquals((names + p.MORE_STATUS).toSet(), p.heard(raw).keys); assertEquals(listOf("1", null), p.MORE_STATUS.map { p.heard(raw + "1" + null)[it] })
        val car = StockClimate.CarHas(); repeat(2) { assertEquals(has, car.heard(p.heard(raw))) }; assertEquals(hasnt, car.heard(p.heard(raw)))
        assertTrue("StockClimate.heard(StockStripPages.heard(raw))" in java.io.File("src/main/java/org/oceanlive/nova/icc/ClimateOverlay.kt").readText())
        // a car without them: the temperatures side by side with nothing between them, and the fan says that it stands
        val marks = p.marks(p.STOCK, usual.copy(power = null, sync = null, fan = 0), false, false, hasnt, font(1f))
        assertTrue(marks.filterIsInstance<Word>().none { it.text == "OFF" }); assertEquals(listOf(StripPic.FAN_OFF), marks.filterIsInstance<Pic>().map { it.pic }.filter { it == StripPic.LINK || it == StripPic.FAN || it == StripPic.FAN_OFF })
    }

    /** A request nobody answers because of the two is asked again without them; twice in a row, and they stay out: the other readings are never lost for them. */
    @Test fun theTwoMoreNeverCostTheRest() {
        val asked = ArrayList<Int>(); var left = 0
        val more = p.MORE_STATUS.map { VhalProps.byName.getValue(it).id }
        var answers = { _: String -> "OK 1" as String? }
        VhalBridge.resetForTest()
        try {
            VhalBridge.transport = object : VhalBridge.Transport {
                override fun exchange(line: String): String? = "OK"
                override fun exchangeAll(lines: List<String>): List<String?> { asked += lines.size; return lines.map(answers) }
            }
            val r = StripRequest({ left++ }) { names -> VhalBridge.readBatch(names.map { VhalProps.byName.getValue(it) }) }
            val base = ClimatePages.STATUS_PROPS.size
            assertEquals(base + 4, r.raw(stock = true).size); assertEquals("not for another look", base, r.raw(stock = false).size)
            // the two don't answer: the others still come, with no reading for these
            answers = { l -> if (more.any { "$it" in l }) throw VhalBridge.NoReplyException() else "OK 21" }
            asked.clear()
            assertEquals(List(base) { "21" }, r.raw(true)); assertEquals(listOf(base + 4, base + 2, base), asked); assertTrue(r.asksMore)
            // an answer in between: it wasn't them
            answers = { "OK 21" }; r.raw(true); assertEquals(0, left)
            answers = { l -> if (more.any { "$it" in l }) throw VhalBridge.NoReplyException() else "OK 21" }
            r.raw(true); assertTrue(r.asksMore); assertEquals(List(base) { "21" }, r.raw(true)); assertFalse(r.asksMore); assertEquals(1, left)
            asked.clear(); assertEquals(List(base) { "21" }, r.raw(true)); assertEquals(listOf(base), asked)
            // nobody answers at all: that is no reason to leave them out, and an error is an answer
            for (all in listOf<(String) -> String?>({ throw VhalBridge.NoReplyException() }, { "ERR busy" })) {
                answers = all
                StripRequest({ left++ }) { names -> VhalBridge.readBatch(names.map { VhalProps.byName.getValue(it) }) }.let { q -> repeat(4) { q.raw(true) }; assertTrue(q.asksMore) }
            }
            assertEquals(1, left)
        } finally { VhalBridge.resetForTest() }
    }

    // ---- a value that was just sent ----

    @Test fun aValueJustSentShowsAtOnce() {
        fun after(s: Sent, vararg newer: Held) = ClimatePages.withSent(usual, s, newer.toSet())
        assertEquals(usual.copy(driverT = 23.0), after(Sent.Temp(true, false, 23.0))); assertEquals(usual.copy(driverT = 23.0, passengerT = 23.0), after(Sent.Temp(true, true, 23.0)))
        assertEquals(usual.copy(fan = 4), after(Sent.Fan(4, off = false))); assertEquals(usual.copy(fanOff = true), after(Sent.Fan(null, off = true)))
        assertEquals(usual.copy(volume = 13), after(Sent.Volume(13, 40, muted = false))); assertEquals(usual.copy(volume = 0, muted = true), after(Sent.Volume(0, 40, muted = true)))
        // what a second tap on the strip already shows doesn't jump back
        assertEquals(usual, after(Sent.Fan(4, off = false), Held.FAN)); assertEquals(usual, after(Sent.Volume(13, 40, false), Held.VOLUME))
        assertEquals("the other side still follows", usual.copy(passengerT = 23.0), after(Sent.Temp(true, true, 23.0), Held.DRIVER_T))
        assertEquals(setOf(Held.DRIVER_T, Held.PASSENGER_T), ClimatePages.heldFor(Sent.Temp(true, true, 23.0))); assertEquals(setOf(Held.VOLUME), ClimatePages.heldFor(Sent.Volume(1, 40, false)))
    }

    /** Words only where the value can't be seen: on the second view, and a temperature while the climate is off. */
    @Test fun wordsOnlyWhereTheValueIsNot() {
        val sent = listOf(Sent.Temp(true, false, 23.0), Sent.Fan(4, false), Sent.Fan(null, true), Sent.Volume(13, 40, false))
        for (v in sent) { assertTrue(p.inSight(p.STOCK, v, usual)); assertTrue(p.inSight(p.ADJUST, v, usual)); assertFalse(p.inSight(p.COMFORT, v, usual)) }
        val off = usual.copy(power = false, fan = 0)
        assertFalse(p.inSight(p.STOCK, sent[0], off)); assertTrue(p.inSight(p.STOCK, sent[3], off))
    }

    // ---- notes ----

    private val said = listOf("Fan 4 of 7", "Busy, tap again", "Speakers on: volume 12", "Driver temperature: already the warmest", "Speakers on/off: bridge not answering",
        "MAX A/C: bridge not available; press again to finish putting the climate back")

    @Test fun notes() {
        for (width in fonts) for (page in 0 until p.PAGES) for (t in said + "x".repeat(300)) {
            val n = p.note(t, page, width)
            assertTrue(n.w <= p.NOTE_WIDE + .01f); assertTrue(n.lines.size in 1..2 && n.lines.all { width(it, n.size) <= n.w })
            assertTrue(n.lines.size * n.size * 1.2f <= p.NOTE_BOTTOM - p.NOTE_TOP); assertTrue("no smaller than on the other looks' strip", n.size >= ClimatePages.Sizes.NOTE_SMALL_PX)
        }
        val w = font(.8f)
        assertEquals(listOf("Busy, tap again"), p.note("Busy, tap again", p.ADJUST, w).lines)
        // whole, what to do about it above all; only then wider than the free middle of the third view
        for (page in 0 until p.PAGES) for (t in said) p.note(t, page, w).let { n -> assertEquals(t, n.lines.joinToString(" ")); if (t.length < 40) assertTrue(t, n.w <= p.noteMax(page)) }
        // clear of the scroll bar, and on the third view between the fan's plus and the volume's minus
        assertTrue(p.NOTE_BOTTOM < p.BAR_TOP)
        for (rhd in listOf(false, true)) p.marks(p.ADJUST, usual, true, rhd, has, w).filterIsInstance<Sign>().forEach { assertTrue(Math.abs(it.x - p.W / 2) - p.SIGN_PX / 2 > p.noteMax(p.ADJUST) / 2 + 4) }
    }

    private fun span(m: StockStripPages.Mark, width: (String, Float) -> Float) = when (m) {
        is Word -> width(m.text, m.size).let { w -> when (m.align) { Align.LEFT -> m.x to m.x + w; Align.MIDDLE -> m.x - w / 2 to m.x + w / 2; Align.RIGHT -> m.x - w to m.x } }
        is Sign -> m.x - p.SIGN_PX / 2 to m.x + p.SIGN_PX / 2
        is Pic -> m.x to m.x + m.pic.w
    }

    /** Beside a note's pill stands no piece of a sign or a word, and what stays is whole; a tap on it, or where something is left out for it, is on the note. */
    @Test fun nothingSticksOutBesideANote() {
        val width = font(.85f)
        for ((page, rhd, new) in all) for (t in said) {
            val n = p.note(t, page, width); val marks = p.marks(page, usual.copy(sync = true), true, rhd, new, width)
            val b = p.beside(n, page, marks, rhd, new, 0f, width); val what = "view $page, right-hand $rhd, a car with $new, $t"
            val left = (p.W - n.w) / 2; val right = (p.W + n.w) / 2
            for (m in b.shown) span(m, width).let { (from, to) -> assertTrue("$what: $m", to < left || from > right) }
            assertTrue(what, 640f > b.left && 640f < b.right && b.left <= left + .01f && b.right >= right - .01f)
            for (m in marks - b.shown.toSet()) span(m, width).let { (from, to) -> assertTrue("$what: where $m was is on the note", (from + to) / 2 > b.left && (from + to) / 2 < b.right) }
            // on the third view the plus's taps begin on the figure beside it
            for (m in b.shown) if (page != p.ADJUST || m is Sign) span(m, width).let { (from, to) -> assertTrue("$what: $m can be tapped", (from + to) / 2 < b.left || (from + to) / 2 > b.right) }
            // the temperatures always stay, and beside an ordinary note the fan and the volume too, with their minus and plus
            assertEquals(what, marks.filter { it is Word && it.text.endsWith("°") }, b.shown.filter { it is Word && it.text.endsWith("°") })
            if (n.w <= p.noteMax(p.ADJUST) && page != p.COMFORT) {
                assertEquals(what, marks.filter { it is Sign || it is Pic && it.pic in setOf(StripPic.FAN, StripPic.SPEAKER) || it is Word && it.text in setOf("3", "12") },
                    b.shown.filter { it is Sign || it is Pic && it.pic in setOf(StripPic.FAN, StripPic.SPEAKER) || it is Word && it.text in setOf("3", "12") })
            }
        }
        // the longest leaves the fan and the volume in sight, and one longer still leaves no lone minus or plus behind
        for (rhd in listOf(false, true)) {
            val m = p.marks(p.ADJUST, usual, true, rhd, has, width)
            fun left(t: String) = p.beside(p.note(t, p.ADJUST, width), p.ADJUST, m, rhd, has, 0f, width).shown
            assertEquals(listOf("12", "3", "70°", "72°"), left("MAX A/C: bridge not available; press again to put the climate back").filterIsInstance<Word>().map { it.text }.sorted())
            val rest = left("x ".repeat(200)); assertTrue(rest.size < m.size)
            for (x in p.places(p.ADJUST, rhd, has)) if (rest.any { it is Sign && it.x > x.left && it.x < x.right }) assertTrue("${x.item}", rest.any { it is Word && it.x > x.left && it.x < x.right })
        }
        // while the view slides under it, too
        val marks = p.marks(p.STOCK, usual, true, false, has, width); val n = p.note("Busy, tap again", p.STOCK, width)
        assertEquals(listOf(StripPic.FAN, StripPic.REAR, StripPic.SPEAKER), p.beside(n, p.STOCK, marks, false, has, 100f, width).shown.filterIsInstance<Pic>().map { it.pic })
        assertEquals(marks, p.beside(n, p.STOCK, marks, false, has, p.W, width).shown)
    }
}
