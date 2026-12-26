package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.LowTire.Wheel
import org.oceanlive.nova.icc.OpenParts.Kind
import org.oceanlive.nova.icc.OpenParts.Part
import org.oceanlive.nova.icc.OpenParts.Seen

/** What is open on the car, and which tire it means (icc/OpenParts.kt). */
class OpenPartsTest {
    private val all = Seen(Part.entries.toSet(), Part.entries.toSet())
    /** What a closed car says. */
    private fun shut(p: Part) = when (p) { Part.SMALL_LEFT, Part.SMALL_RIGHT, Part.REAR_WINDOW -> "127.5"; else -> if (p.kind == Kind.WINDOW) "0.0" else "0" }
    private fun open(p: Part) = when (p.kind) { Kind.DOOR, Kind.TRUNK -> "1"; Kind.ROOF -> "40"; else -> "48.0" }
    /** The doggy windows count on the owner's car alone. */
    private val own = OwnerPreview.untriedCommands
    private val doggies = listOf(Part.SMALL_LEFT, Part.SMALL_RIGHT)
    private val windowsWord = if (own) "windows" else "door windows"
    private fun car(vararg open: Part): (Part) -> String? = { if (it in open) open(it) else shut(it) }
    private fun words(seen: Seen = all, raw: (Part) -> String?) = OpenParts.words(OpenParts.now(seen, raw))

    @Test fun oneRequestReadOnlyAndNoHood() {
        assertEquals(13, OpenParts.NAMES.toSet().size); assertTrue(OpenParts.NAMES.size <= VhalBridge.MAX_BATCH)
        for (n in OpenParts.NAMES) assertTrue(n, VhalProps.byName[n]?.let { VhalBridge.readable(it) && it.global } == true)
        assertTrue(VhalBridge.batchCommands(OpenParts.NAMES.map { VhalProps.byName.getValue(it) })!!.all { it.startsWith("GET") })
        // whether that signal is the hood is in doubt
        assertTrue(OpenParts.NAMES.none { "HOOD" in it }); assertTrue(Part.entries.none { "hood" in it.label })
    }

    /** In every build, and marked until they were compared with a car: in the owner's, where that is done, they aren't. */
    @Test fun aGuessUntilComparedWithTheCar() {
        assertFalse(OpenParts.CONFIRMED); assertEquals(!OwnerPreview.untriedCommands, OwnerPreview.tellsGuess(OpenParts.CONFIRMED))
        // the two rows on Car data are marked by themselves
        for (p in listOf(Part.TRUNK, Part.ROOF)) assertTrue(LiveCatalog.byProp.getValue(p.prop).unconfirmed)
    }

    @Test fun eachPartsOwnScale() {
        for (p in Part.entries) { assertEquals("$p", false, OpenParts.isOpen(p, shut(p))); assertEquals("$p", true, OpenParts.isOpen(p, open(p))) }
        // the door windows: 0 is up, 96.5 down; the small ones the other way round
        assertEquals(true, OpenParts.isOpen(Part.FRONT_LEFT, "96.5")); assertEquals(false, OpenParts.isOpen(Part.FRONT_LEFT, "0.3"))
        assertEquals(true, OpenParts.isOpen(Part.SMALL_LEFT, "0")); assertEquals(false, OpenParts.isOpen(Part.SMALL_LEFT, "127.0")); assertEquals(true, OpenParts.isOpen(Part.SMALL_RIGHT, "120"))
        // the same as the page that shows them in percent
        for (p in listOfNotNull(Part.FRONT_LEFT, Part.REAR_RIGHT, Part.SMALL_LEFT.takeIf { own })) for (v in listOf("0", "3.5", "48", "96.5", "127.5")) {
            val pc = LiveCatalog.convert(LiveCatalog.byProp.getValue(p.prop), v).number ?: continue
            assertEquals("$p $v", pc >= .5, OpenParts.isOpen(p, v))
        }
        // not read, or a value nobody knows, is neither
        for (p in Part.entries) for (v in listOf(null, "", "x", "NaN", "-1", "255")) assertNull("$p $v", OpenParts.isOpen(p, v))
        assertNull(OpenParts.isOpen(Part.TRUNK, "2")); assertNull(OpenParts.isOpen(Part.DRIVER_DOOR, "0.5"))
    }

    @Test fun aPartCountsOnceBothItsValuesWereSeen() {
        var seen = Seen()
        assertEquals("known already", listOf(Part.FRONT_LEFT) + if (own) doggies else emptyList(), Part.entries.filter { seen.both(it) })
        // open from the first reading on: not known, but said as what it is
        var n = OpenParts.now(seen, car(Part.REAR_RIGHT))
        assertTrue(n.open.isEmpty()); assertEquals(listOf(Part.REAR_RIGHT), n.maybe); assertEquals("Rear right window may be open", OpenParts.words(n))
        seen = seen.with(car(Part.REAR_RIGHT))
        // closed once: from then on its open counts
        seen = seen.with(car()); n = OpenParts.now(seen, car(Part.REAR_RIGHT))
        assertEquals(listOf(Part.REAR_RIGHT), n.open); assertEquals("Rear right window partly open", OpenParts.words(n))
        // a door the first time: closed before, open now
        seen = seen.with(car(Part.DRIVER_DOOR)); assertTrue(seen.both(Part.DRIVER_DOOR))
        assertSame("nothing new", seen, seen.with(car(Part.DRIVER_DOOR)))
        assertEquals(seen, Seen.of(seen.text())); assertEquals(Seen(), Seen.of(null)); assertEquals(Seen(), Seen.of("GONE;;x"))
    }

    /** Nobody knows which end of these is closed: having seen both of them doesn't tell, so they are never open and never closed. */
    @Test fun aGuessedScaleNeverCounts() {
        val guessed = (if (own) emptyList() else doggies) + listOf(Part.REAR_WINDOW, Part.ROOF)
        assertEquals(guessed, Part.entries.filter { it.guess })
        for (p in guessed) for (v in listOf("0", "40", "127.5")) for (seen in listOf(Seen(), all)) {
            val n = OpenParts.now(seen) { if (it == p) v else null }
            assertTrue(n.open.isEmpty() && n.maybe.isEmpty() && n.closed.isEmpty())
            assertNull("no word of the car's", OpenParts.words(n))
            // with all the rest shut: no word of these two, and never "all"
            assertEquals("Doors, $windowsWord and trunk closed", words(all) { if (it == p) v else shut(it) })
            assertTrue(OpenParts.left(OpenParts.now(all) { if (it == p) v else shut(it) }).isEmpty())
        }
    }

    @Test fun closedOnlyWhatWasReadAndCounts() {
        assertEquals("Doors, $windowsWord and trunk closed", words(raw = car()))
        for (p in Part.entries) {
            if (p in doggies && !own) continue
            val w = words { if (it == p) null else shut(it) }!!
            assertFalse("$p not read: $w", w == "All closed")
            assertFalse("$p: $w", when (p.kind) { Kind.DOOR -> "oors" in w; Kind.WINDOW -> "indows" in w; Kind.TRUNK -> "runk" in w; Kind.REAR_WINDOW -> "ear window" in w; Kind.ROOF -> "oof" in w })
        }
        assertEquals("${windowsWord.replaceFirstChar { it.uppercase() }} and trunk closed", words { if (it == Part.DRIVER_DOOR) null else shut(it) })
        assertEquals("a car nobody opened anything on yet", "Nothing open, as far as the car says", words(Seen(), car()))
        assertNull("nothing read", words { null })
    }

    @Test fun plainSentences() {
        assertEquals("Trunk open", words(raw = car(Part.TRUNK)))
        assertEquals("Driver door, trunk and rear left window open", words(raw = car(Part.DRIVER_DOOR, Part.TRUNK, Part.REAR_LEFT)))
        assertEquals("Trunk, rear left window and roof", OpenParts.names(listOf(Part.TRUNK, Part.REAR_LEFT, Part.ROOF)).replaceFirstChar { it.uppercase() })
        if (own) assertEquals("2 doors, trunk and front left window open, both doggy windows partly open", words(raw = car(Part.DRIVER_DOOR, Part.REAR_LEFT_DOOR, Part.TRUNK, Part.FRONT_LEFT, Part.SMALL_LEFT, Part.SMALL_RIGHT)))
        assertEquals("The rear left window is still open", OpenParts.stillOpen(listOf(Part.REAR_LEFT)))
        assertEquals("The trunk and 2 windows are still open", OpenParts.stillOpen(listOf(Part.TRUNK, Part.REAR_LEFT, Part.FRONT_LEFT)))
        assertEquals("doors stand open because people get out", listOf(Part.TRUNK, Part.REAR_LEFT), OpenParts.left(OpenParts.now(all, car(Part.DRIVER_DOOR, Part.REAR_RIGHT_DOOR, Part.TRUNK, Part.REAR_LEFT, Part.ROOF))))
    }

    /** How far down: the doggy windows above all, which run the other way round. */
    @Test fun partOrAllTheWayDown() {
        if (!own) return theOthersSayNothingOfThem()
        fun doggy(l: String, r: String) = words { when (it) { Part.SMALL_LEFT -> l; Part.SMALL_RIGHT -> r; else -> shut(it) } }
        assertEquals("Doors, windows and trunk closed", doggy("127.5", "127.5"))
        assertEquals("Left doggy window partly open", doggy("64", "127.5")); assertEquals("Right doggy window all the way down", doggy("127.5", "0"))
        assertEquals("Both doggy windows partly open", doggy("100", "20")); assertEquals("Both doggy windows all the way down", doggy("0", "2"))
        assertEquals("Left doggy window all the way down, right one partly open", doggy("0", "64"))
        assertEquals("Front left window all the way down", words { if (it == Part.FRONT_LEFT) "96.5" else shut(it) })
        assertEquals("Trunk open, left doggy window partly open", words(raw = car(Part.TRUNK, Part.SMALL_LEFT)))
        assertEquals(.5f, OpenParts.amount(Part.SMALL_LEFT, "63.75")!!, .001f); assertEquals(1f, OpenParts.amount(Part.SMALL_RIGHT, "0")!!, 0f); assertEquals(0f, OpenParts.amount(Part.SMALL_LEFT, "127.5")!!, 0f)
        for (p in Part.entries) for (v in listOf(null, "x", "-1", "255")) assertNull(OpenParts.amount(p, v))
        for (p in listOf(Part.ROOF, Part.REAR_WINDOW, Part.TRUNK, Part.DRIVER_DOOR)) assertNull("$p", OpenParts.amount(p, "1"))
        assertEquals("Both doggy windows are still all the way down", OpenParts.stillOpen(listOf(Part.SMALL_LEFT, Part.SMALL_RIGHT), mapOf(Part.SMALL_LEFT to 1f, Part.SMALL_RIGHT to 1f)))
        assertEquals("Both doggy windows are still open", OpenParts.stillOpen(listOf(Part.SMALL_LEFT, Part.SMALL_RIGHT), mapOf(Part.SMALL_LEFT to 1f, Part.SMALL_RIGHT to .4f)))
        assertEquals("The left doggy window is still partly open", OpenParts.stillOpen(listOf(Part.SMALL_LEFT), mapOf(Part.SMALL_LEFT to .4f)))
    }

    /** Whatever another car says of its doggy windows, closed or open: no word, no light, no card. */
    private fun theOthersSayNothingOfThem() {
        for (v in listOf("0", "3", "64", "96.5", "100", "127.5", null)) for (seen in listOf(Seen(), all)) {
            val n = OpenParts.now(seen) { if (it in doggies) v else shut(it) }
            assertTrue("$v", n.open.isEmpty() && n.maybe.isEmpty() && n.amount.isEmpty() && OpenParts.left(n).isEmpty()); assertTrue("$v", doggies.none { it in n.closed })
            if (seen == all) assertEquals("Doors, door windows and trunk closed", OpenParts.words(n))
        }
        assertEquals("Front left window all the way down", words { if (it == Part.FRONT_LEFT) "96.5" else shut(it) })
        // and Car data has the car's own number, not a percent
        for (p in doggies) { val r = LiveCatalog.byProp.getValue(p.prop); assertTrue(r.unconfirmed); assertEquals("", r.unit); assertEquals(64.0, LiveCatalog.convert(r, "64").number!!, 0.0) }
    }

    // ---- the tires ----

    @Test fun whichTire() {
        assertEquals(listOf("FL", "FR", "RL", "RR"), BackgroundCar.TIRE_LAMPS.map { it.takeLast(2) })
        assertEquals(listOf(Wheel.REAR_LEFT), LowTire.of(listOf("0", "0", "1", "0")).wheels)
        assertEquals(listOf(Wheel.FRONT_LEFT, Wheel.REAR_RIGHT), LowTire.of(listOf("1", "0", "0", "2")).wheels)
        assertEquals("all four: it doesn't say which", LowTire.Lamps(warns = true), LowTire.of(listOf("1", "1", "1", "1")))
        assertEquals(LowTire.Lamps(dark = true), LowTire.of(listOf("0", "0", "0", "0")))
        for (bad in listOf(listOf("0", "0", "1", null), listOf(null, null, null, null), listOf("0", "0", "1", "7"), emptyList())) assertEquals("$bad", LowTire.Lamps(), LowTire.of(bad))
        assertEquals("Rear left tire: check it", LowTire.words(listOf(Wheel.REAR_LEFT)))
        assertEquals("Front left and rear right tires: check them", LowTire.words(listOf(Wheel.FRONT_LEFT, Wheel.REAR_RIGHT)))
        assertNull(LowTire.words(emptyList()))
    }
}
