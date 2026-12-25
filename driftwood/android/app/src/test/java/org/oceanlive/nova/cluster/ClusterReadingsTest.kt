package org.oceanlive.nova.cluster

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.car.Lamp
import org.oceanlive.nova.car.LampCodes
import org.oceanlive.nova.car.Signal
import org.oceanlive.nova.car.Signals
import org.oceanlive.nova.link.CanFrame
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.NovaState
import org.oceanlive.nova.link.PowerState
import org.oceanlive.nova.link.Status
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.link.Why
import org.oceanlive.nova.nav.map.MapColor
import org.oceanlive.nova.ui.BoardInk
import org.oceanlive.nova.ui.NovaLooks
import androidx.compose.ui.graphics.toArgb

/** Which light when, what an old or missing reading becomes, the words, and that all of it can be read. */
class ClusterReadingsTest {
    private fun state(gear: Gear = Gear.D, kmh: Double = 50.0, v12: Int = 12_600) =
        NovaState(linkUp = true, status = Status(PowerState.RUN, true, Why.NONE, v12, 0), vehicle = Vehicle(gear, (kmh * 100).toInt(), true))
    private val dark = Telltales.NEEDED.associateWith { 0.0 } + (CarKeys.SOC to 60.0)

    @Test fun offIsNotTheSameAsNotRead() {
        val v = ClusterModel.view(state(), dark, null)
        assertTrue(v.lights.isEmpty()); assertTrue(v.unread.isEmpty())
        val w = ClusterModel.view(state(), dark - CarKeys.TT_BRAKE, null)
        assertTrue(w.lights.isEmpty()); assertEquals(listOf(Telltale.BRAKE_FAULT), w.unread)
        assertEquals("nothing heard at all", Telltales.MANDATORY - Telltale.LOW_12V, ClusterModel.view(state(), emptyMap(), null).unread.toSet())
        assertTrue("a light the driver may hide isn't asked for", ClusterModel.view(state(), emptyMap(), null).unread.all { it.mandatory })
        assertTrue("no 12 V measured either", Telltale.LOW_12V in Telltales.unread(state(v12 = 0), emptyMap()))
    }

    @Test fun missingNumbersStayMissing() {
        val v = ClusterModel.view(NovaState(linkUp = true), emptyMap(), null)
        assertNull(v.speed); assertNull(v.gear); assertNull(v.socPct); assertNull(v.rangeKm); assertNull(v.driveKw); assertNull(v.outsideC)
        assertNull("the box's message always says 0: that is no speed", ClusterModel.view(state(kmh = 0.0), dark, null, speedSent = false).speed)
        assertEquals("a speed of its own goes first", 50, ClusterModel.view(state(kmh = 0.0), dark + (CarKeys.SPEED_KMH to 80.4672), null, speedSent = false).speed)
        assertEquals("31.07 mph", 32, ClusterModel.view(state(kmh = 50.0), dark, null).speed)
        assertFalse(Vehicle.SPEED_SENT)
    }

    /** UN R39, 5.4: never less than the true speed, at most a tenth and 4 km/h more; a round one stays as it is. */
    @Test fun theSpeedIsNeverTooLow() {
        for (u in Units.entries) for (c in 0..20_000) {
            val km = c / 100.0; val shown = ClusterModel.view(state().copy(vehicle = Vehicle(Gear.D, c, true)), dark, null, ClusterSettings(u)).speed!!
            val back = shown / u.speed(1.0)
            assertTrue("$km km/h shows $shown ${u.speed}", back >= km - 1e-5 && back <= km * 1.1 + 4)
        }
        assertEquals(50, ClusterModel.shownSpeed(50.0)); assertEquals(51, ClusterModel.shownSpeed(50.01)); assertEquals(0, ClusterModel.shownSpeed(0.0))
    }

    /**
     * Every light knows its own numbers: 0 dark, 1 lit, the tires' 2 blinking. Anything else (an error code, a value nobody has
     * seen yet) is not read: a dash, and the road given back, never "off".
     */
    @Test fun anyOtherNumberIsNoReading() {
        for (k in Telltales.NEEDED) for (v in listOf(2.0, 3.0, 255.0, -1.0, .5, Double.NaN)) {
            val t = Telltale.entries.firstOrNull { it.key == k } ?: LampPart.entries.first { it.key == k }.light
            val w = ClusterModel.view(state(), dark + (k to v), null)
            if (k == CarKeys.TT_TPMS && v == 2.0) {
                assertTrue("a blinking tire light is no dark one", t in w.lights && t in w.blinking); assertTrue(w.unread.isEmpty()); continue
            }
            // what can be told from something else goes on being told
            val other = t in setOf(Telltale.LOW_12V, Telltale.LOW_SOC, Telltale.HAZARD)
            assertFalse("$k = $v lights nothing", t in w.allShown); assertEquals("$k = $v", if (other) emptyList() else listOf(t), w.unread)
        }
        assertTrue("steady: nothing blinks", ClusterModel.view(state(), dark + (CarKeys.TT_TPMS to 1.0), null).let { it.blinking.isEmpty() && Telltale.TPMS in it.lights })
        // numbers no car has
        for (v in listOf(-1.0, 262.0, 6553.5, Double.NaN)) assertNull("$v km/h", ClusterModel.view(state(), dark + (CarKeys.SPEED_KMH to v), null, speedSent = false).speed)
        assertNull("in the box's own message too", ClusterModel.view(state(kmh = 655.35), dark, null).speed)
        for (v in listOf(-1.0, 101.0, 255.0)) { val w = ClusterModel.view(state(), dark + (CarKeys.SOC to v), null); assertNull("$v %", w.socPct); assertFalse(Telltale.LOW_SOC in w.lights) }
        assertEquals(listOf(Telltale.TPMS), ClusterModel.view(state(), dark - CarKeys.TT_TPMS + mapOf(CarKeys.TIRE_FL to 283.0, CarKeys.TIRE_FR to 283.0, CarKeys.TIRE_RL to 283.0, CarKeys.TIRE_RR to 6553.5), null).unread)
    }

    /** The car's own numbers for a light are named one by one in its signal, and turned into ours. */
    @Test fun aSignalKnowsItsNumbers() {
        val s = Signals(listOf(Signal(CarKeys.TT_TPMS, 1, 0x10, 0, 8, staleMs = 1_000, lamp = LampCodes(off = setOf(0), lit = setOf(1), blinking = setOf(2))),
            Signal(CarKeys.TT_TURN_LEFT, 1, 0x20, 0, 8, staleMs = 500, lamp = LampCodes(off = setOf(0), lit = setOf(1, 2, 3))),
            Signal(CarKeys.SPEED_KMH, 1, 0x30, 0, 16, scale = .1, staleMs = 500, range = 0.0..260.0)))
        fun feed(id: Long, vararg v: Int) = s.feed(listOf(CanFrame(1, 0, id, 0, ByteArray(v.size) { v[it].toByte() })), 0)
        feed(0x10, 2); assertEquals(Lamp.BLINKING, s[CarKeys.TT_TPMS]!!, 0.0); feed(0x10, 1); assertEquals(Lamp.LIT, s[CarKeys.TT_TPMS]!!, 0.0)
        assertTrue("heard, but it says nothing: gone at once, not after a while", feed(0x10, 255)); assertNull(s[CarKeys.TT_TPMS]); assertFalse(feed(0x10, 3))
        feed(0x20, 3); assertEquals(Lamp.LIT, s[CarKeys.TT_TURN_LEFT]!!, 0.0); feed(0x20, 7); assertNull(s[CarKeys.TT_TURN_LEFT])
        feed(0x30, 0xF4, 1); assertEquals(50.0, s[CarKeys.SPEED_KMH]!!, 1e-9); feed(0x30, 0xFF, 0xFF); assertNull("the bus's sign for no value", s[CarKeys.SPEED_KMH])
    }

    /** How long a signal counts is its own (no default, so one can't be forgotten), and short for what is acted on at once. */
    @Test fun noSignalIsShownForLongAfterItWasHeard() {
        fun tooLong(l: List<Signal>) = l.filter { it.staleMs !in 1..Signals.longestMs(it.name) }.map { it.name }
        assertEquals(emptyList<String>(), tooLong(Signals.ocean))
        for (k in listOf(CarKeys.SPEED_KMH, CarKeys.TT_TURN_LEFT, CarKeys.TT_TURN_RIGHT, CarKeys.TT_HAZARD, CarKeys.TT_COLLISION, CarKeys.TT_HANDS_ON)) assertEquals(k, 500L, Signals.longestMs(k))
        assertEquals(listOf(CarKeys.SPEED_KMH), tooLong(listOf(Signal(CarKeys.SPEED_KMH, 1, 1, 0, 8, staleMs = 1_000), Signal(CarKeys.TT_ABS, 1, 1, 0, 8, staleMs = 1_000))))
        // and every light in the table says what its numbers mean
        assertTrue(Signals.ocean.none { s -> s.lamp == null && (s.name in Telltales.NEEDED || Telltale.entries.any { it.key == s.name }) })
    }

    /** Charging is a matter of Park: with another gear in, or none read, the speed has its place whatever is said of a charge. */
    @Test fun chargingOutOfParkIsADrive() {
        fun mode(g: Gear) = ClusterModel.view(state(g, 0.0), dark + (CarKeys.CHARGING to 1.0), null).mode
        assertEquals(ClusterMode.CHARGING, mode(Gear.P)); for (g in listOf(Gear.D, Gear.N, Gear.UNKNOWN)) assertEquals("$g", ClusterMode.DRIVE, mode(g)); assertEquals(ClusterMode.REVERSE, mode(Gear.R))
        assertEquals("Ready", ClusterModel.view(state(Gear.D), dark + (CarKeys.CHARGING to 1.0), null).stateText)
    }

    /** The Demo never drives faster than the limit it shows. */
    @Test fun theDemoKeepsToItsLimit() {
        for (u in Units.entries) {
            val limit = ClusterDemo.trip(ClusterDemo.TURN, 0, u).limit!!.toInt()
            val top = (0 until 1_200).mapNotNull { ClusterModel.view(ClusterDemo.frame(it / 10.0).state, emptyMap(), null, ClusterSettings(u)).speed }.max()
            assertTrue("$top in a $limit ${u.speed} zone", top in limit / 2..limit); assertTrue(ClusterDemo.still(ClusterSettings(u)).speed!! < limit)
        }
    }

    /** The ground of an arrow stays between its flashes, and goes a second after the last. */
    @Test fun anArrowsGround() {
        val g = FlashGround()
        assertFalse(g.update(false, 0)); assertTrue(g.update(true, 100)); assertTrue(g.update(false, 500)); assertTrue(g.update(false, 1_000)); assertTrue(g.update(true, 1_050))
        assertTrue(g.update(false, 2_000)); assertFalse(g.update(false, 2_050)); assertFalse(g.update(false, 9_000))
        assertTrue("60 flashes a minute, half of each dark", FlashGround.KEEP_MS > 500)
    }

    /** The arrows are the car's own lamps: they blink with them, a dark half of a blink included, and so do the hazard lights. */
    @Test fun arrowsFollowTheLamps() {
        fun arrows(vararg s: Pair<String, Double>) = ClusterModel.view(state(), dark + s, null).let { it.turnLeft to it.turnRight }
        assertEquals(true to false, arrows(CarKeys.TT_TURN_LEFT to 1.0)); assertEquals(false to false, arrows(CarKeys.TT_TURN_LEFT to 0.0))
        assertEquals("hazard, lit half", true to true, arrows(CarKeys.TT_HAZARD to 1.0, CarKeys.TT_TURN_LEFT to 1.0, CarKeys.TT_TURN_RIGHT to 1.0))
        assertEquals("hazard, dark half", false to false, arrows(CarKeys.TT_HAZARD to 1.0))
        val only = ClusterModel.view(state(), mapOf(CarKeys.TT_HAZARD to 1.0), null)
        assertTrue("the lamps themselves not read: both", only.turnLeft && only.turnRight)
        // the Demo's lamp blinks as a car's does: 60 to 120 times a minute
        val flips = (0 until 600).count { ClusterDemo.lit(it / 10.0) != ClusterDemo.lit((it + 1) / 10.0) }
        assertTrue("$flips", flips / 2 in 60..120)
    }

    @Test fun aDoorCountsOutOfParkWhereNoSpeedIsRead() {
        fun door(g: Gear, kmh: Double, sent: Boolean) = Telltale.DOOR_OPEN in ClusterModel.view(state(g, kmh), dark + (CarKeys.DOOR_OPEN to 1.0), null, speedSent = sent).lights
        assertTrue(door(Gear.D, 20.0, true)); assertFalse(door(Gear.D, 0.0, true)); assertFalse(door(Gear.P, 0.0, false)); assertTrue(door(Gear.D, 0.0, false))
    }

    @Test fun aSignalThatStopsIsForgotten() {
        val s = Signals(listOf(Signal("a", 1, 0x10, 0, 8, staleMs = 2_000), Signal("b", 1, 0x20, 0, 8, staleMs = 500)))
        fun frame(id: Long, v: Int) = CanFrame(1, 0, id, 0, byteArrayOf(v.toByte()))
        assertTrue(s.feed(listOf(frame(0x10, 7), frame(0x20, 1)), 1_000))
        assertFalse(s.expire(1_400)); assertTrue(s.expire(1_600)); assertNull("b wasn't heard for its half second", s["b"]); assertEquals(7.0, s["a"]!!, 0.0)
        assertFalse("the same value again: nothing new on screen, but heard", s.feed(listOf(frame(0x10, 7)), 2_900))
        assertFalse(s.expire(4_800)); assertTrue(s.expire(5_000)); assertTrue(s.snapshot().isEmpty())
        assertFalse(s.expire(9_000)); assertTrue("back", s.feed(listOf(frame(0x20, 1)), 9_100)); assertEquals(setOf("b"), s.snapshot().keys)
    }

    @Test fun theWords() {
        assertEquals("", WarningWords.of(emptyList()).text)
        // red first, whatever the order they came in
        val two = WarningWords.of(listOf(Telltale.TPMS, Telltale.BRAKE_FAULT))
        assertEquals(listOf("Brake fault: stop safely", "Check tire pressure"), two.words.map { it.text }); assertEquals(0, two.more)
        val many = WarningWords.of(listOf(Telltale.ABS_FAULT, Telltale.ESC_FAULT, Telltale.SEAT_BELT, Telltale.HIGH_BEAM, Telltale.AIRBAG))
        assertEquals(listOf(TelltaleColor.RED, TelltaleColor.RED), many.words.map { it.color }); assertEquals("the high beam is no warning", 2, many.more)
        assertEquals("Can't be read: ABS fault", WarningWords.of(emptyList(), listOf(Telltale.ABS_FAULT)).text)
        assertEquals("Airbag fault · 2 warning lights can't be read", WarningWords.of(listOf(Telltale.AIRBAG), listOf(Telltale.ABS_FAULT, Telltale.TPMS)).text)
        for (t in Telltales.MANDATORY) {
            val says = t.color in setOf(TelltaleColor.RED, TelltaleColor.AMBER) && t !in setOf(Telltale.HAZARD, Telltale.REAR_FOG)
            assertEquals("${t.label}: a warning has its words", says, t.words != null)
        }
        // two of the longest fit the line (some 870 units at 24, half a unit of width a letter)
        val longest = Telltale.entries.mapNotNull { it.words?.length }.sortedDescending()
        assertTrue("$longest", (longest[0] + longest[1]) * 12.6 + 60 < ClusterPlaces.of(ClusterLayout.CALM, 1920f, 720f).words.w)
    }

    /** On the flat display the line is as wide as the middle: first two warnings, then one, the rest counted; nothing is dropped silently. */
    @Test fun theWordsInLessRoom() {
        val lit = listOf(Telltale.TPMS, Telltale.POWERTRAIN_FAULT, Telltale.ESC_FAULT); val dark = listOf(Telltale.ABS_FAULT, Telltale.AIRBAG)
        val ways = WarningWords.ways(lit, dark)
        assertEquals(WarningWords.of(lit, dark), ways.first())
        assertEquals("Drive system fault: stop safely · 2 more · 2 not read", ways[ways.size - 2].text)
        assertEquals("and where not even that has room", "Drive system fault · 2 more · 2 not read", ways.last().text)
        for (w in ways) { assertEquals(lit.size, w.words.size + w.more); assertEquals("red first", TelltaleColor.RED, w.words[0].color); assertNotNull(w.unread) }
        assertEquals(1, WarningWords.ways(emptyList()).size); assertEquals("", WarningWords.ways(emptyList()).first().text)
        assertEquals("one light alone has a short way too", "Brake fault: stop safely · 1 not read", WarningWords.ways(listOf(Telltale.BRAKE_FAULT), listOf(Telltale.AEB_FAULT))[1].text)
        assertEquals("alone it has room", "2 warning lights can't be read", WarningWords.ways(emptyList(), dark).last().text)
        // the shortest way of the longest warning fits: 24 high, half as wide a letter, in Nunito Sans or Inter
        val longest = Telltale.entries.mapNotNull { it.words?.length }.max()
        assertTrue("$longest", longest * 11.6 + 9 * 12 + 60 < ClusterPlaces.of(ClusterLayout.THIRDS, 1920f, 360f).words.w)
    }

    /** The charge: only what the car gives, never a guess; shown after a moment in Park, gone at once. */
    @Test fun theCharge() {
        val c = ClusterCharge.of(-48.0, 12.4, 80.0, 1_000L, planned = true)
        assertEquals(ClusterCharge(48.0, 12.4, 80, 1_000L, true), c)
        assertEquals(ClusterCharge(), ClusterCharge.of(null, null, null, null, false))
        assertEquals("power out of the battery is no charging power; a limit of 0 or 255 is no reading", ClusterCharge(), ClusterCharge.of(1.4, 0.0, 255.0, null, false))
        assertNull(ClusterCharge.of(-7.0, Double.NaN, 0.0, null, false).addedKwh); assertNull(ClusterCharge.of(-7.0, null, 0.0, null, false).limitPct)
        val f = ChargeFace(3_000)
        assertFalse(f.show(true, Gear.P, 0)); assertFalse(f.show(true, Gear.P, 2_900)); assertTrue(f.show(true, Gear.P, 3_000)); assertTrue(f.show(true, Gear.P, 60_000))
        assertFalse("the charge ends", f.show(false, Gear.P, 60_100)); assertFalse("and must last again", f.show(true, Gear.P, 60_200)); assertTrue(f.show(true, Gear.P, 63_200))
        assertFalse("out of Park", f.show(true, Gear.D, 63_300)); assertFalse("no gear read", f.show(true, null, 70_000)); assertFalse(f.show(true, Gear.P, 70_100))
    }

    @Test fun theLightsAreCheckedAfterSwitchingOn() {
        val c = LampCheck()
        assertFalse("Driftwood starts with the car on already", c.update(ignition = true, parked = true, nowMs = 0))
        assertFalse(c.update(false, true, 1_000))
        assertTrue(c.update(true, true, 2_000)); assertEquals(LampCheck.FOR_MS, c.msUntilChange(2_000))
        assertTrue(c.update(true, true, 4_000)); assertFalse(c.update(true, true, 2_000 + LampCheck.FOR_MS)); assertNull(c.msUntilChange(9_000))
        c.update(false, true, 10_000); assertTrue(c.update(true, true, 11_000))
        assertFalse("driving off ends it: only real warnings on the road", c.update(true, false, 11_200)); assertFalse(c.update(true, true, 11_400))
        assertFalse("never on the road", LampCheck().run { update(false, false, 0); update(true, false, 100) })
        // a link that was gone for a moment says nothing about the ignition: no check, and none is lost either
        assertFalse(LampCheck().run { update(true, true, 0); update(null, true, 1_000); update(true, true, 2_000) })
        assertFalse(LampCheck().run { update(null, true, 0); update(true, true, 100) })
        assertTrue(LampCheck().run { update(false, true, 0); update(null, true, 1_000); update(true, true, 2_000) })
        assertNull("the model tells the two apart", ClusterModel.view(NovaState(linkUp = true), dark, null).ignition); assertEquals(true, ClusterModel.view(state(), dark, null).ignition)
    }

    /** 7:1 or more for every light on its ground, in every look, by day and at night: the colours don't change with them. */
    @Test fun lightsStandOut() {
        for (c in TelltaleColor.entries) {
            val r = MapColor.contrast(c.argb, TelltaleColor.GROUND)
            assertTrue("$c %.2f".format(r), r >= 7.0)
        }
        fun hue(c: TelltaleColor) = MapColor.toLch(c.argb).h
        assertTrue("red ${hue(TelltaleColor.RED)}", hue(TelltaleColor.RED) in 15.0..40.0)
        assertTrue("amber ${hue(TelltaleColor.AMBER)}", hue(TelltaleColor.AMBER) in 65.0..95.0)
        assertTrue("green ${hue(TelltaleColor.GREEN)}", hue(TelltaleColor.GREEN) in 130.0..160.0)
        assertTrue("blue ${hue(TelltaleColor.BLUE)}", hue(TelltaleColor.BLUE) in 235.0..275.0)
    }

    /** Speed, unit, gear and battery percent: 7:1 or more on the ground and on the card, in every look by day and at night. */
    @Test fun numbersStandOutInEveryLook() {
        for (l in NovaLooks.all) for (night in listOf(false, true)) {
            val i = BoardInk.of(l.after(night)); val n = "${l.name} ${if (night) "night" else "day"}"
            for ((bg, where) in listOf(i.ground to "ground", i.card to "card")) {
                val b = MapColor.over(bg.toArgb(), 0xFF000000.toInt())
                assertTrue("$n ink on the $where ${MapColor.contrast(i.ink.toArgb(), b)}", MapColor.contrast(i.ink.toArgb(), b) >= 7.0)
                assertTrue("$n quiet words on the $where ${MapColor.contrast(i.quiet.toArgb(), b)}", MapColor.contrast(i.quiet.toArgb(), b) >= 4.5)
            }
            assertTrue("$n: the unit ${MapColor.contrast(i.unit.toArgb(), i.ground.toArgb())}", MapColor.contrast(i.unit.toArgb(), i.ground.toArgb()) >= 7.0)
            // the letter of the gear that is in stands on the accent, which gives way to the ground for it
            assertTrue("$n the gear on its bar ${MapColor.contrast(i.ink.toArgb(), i.pill.toArgb())}", MapColor.contrast(i.ink.toArgb(), i.pill.toArgb()) >= 7.0)
            assertEquals("$n: the ground isn't see-through", 1f, i.ground.alpha); assertEquals(n, 1f, i.card.alpha)
        }
        assertNotNull(NovaLooks.Stock.nightPalette)
    }
}
