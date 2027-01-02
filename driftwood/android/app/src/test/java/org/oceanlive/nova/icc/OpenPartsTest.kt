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
    private val all = Seen(Part.entries.toSet(), Part.entries.toSet(), mapOf(Part.SMALL_LEFT to OpenParts.Scale.HIGH, Part.SMALL_RIGHT to OpenParts.Scale.HIGH))
    /** What a closed car says. */
    private fun shut(p: Part) = when (p) { Part.SMALL_LEFT, Part.SMALL_RIGHT -> "127.5/0"; Part.REAR_WINDOW -> "127.5"; else -> if (p.kind == Kind.WINDOW) "0.0" else "0" }
    private fun open(p: Part) = when (p.kind) { Kind.DOOR, Kind.TRUNK -> "1"; Kind.ROOF -> "40"; else -> if (p in doggies) "48.0/1" else "48.0" }
    private val doggies = listOf(Part.SMALL_LEFT, Part.SMALL_RIGHT)
    private fun car(vararg open: Part): (Part) -> String? = { if (it in open) open(it) else shut(it) }
    private fun words(seen: Seen = all, raw: (Part) -> String?) = OpenParts.words(OpenParts.now(seen, raw))

    @Test fun oneRequestReadOnlyAndNoHood() {
        assertEquals(15, OpenParts.NAMES.toSet().size); assertTrue(OpenParts.NAMES.size <= VhalBridge.MAX_BATCH)
        for (n in OpenParts.NAMES) assertTrue(n, VhalProps.byName[n]?.let { VhalBridge.readable(it) && it.global } == true)
        assertTrue(VhalBridge.batchCommands(OpenParts.NAMES.map { VhalProps.byName.getValue(it) })!!.all { it.startsWith("GET") })
        // whether that signal is the hood is in doubt
        assertTrue(OpenParts.NAMES.none { "HOOD" in it }); assertTrue(Part.entries.none { "hood" in it.label })
    }

    /** The doors and windows were compared with a car; which tire it means wasn't, and is marked in every build but the owner's. */
    @Test fun aGuessUntilComparedWithTheCar() {
        assertTrue(OpenParts.CONFIRMED); assertFalse(OwnerPreview.tellsGuess(OpenParts.CONFIRMED))
        assertFalse(OpenParts.WHEELS_CONFIRMED); assertEquals(!OwnerPreview.untriedCommands, OwnerPreview.tellsGuess(OpenParts.WHEELS_CONFIRMED))
        // and so are their rows on Car data
        for (p in Part.entries) assertFalse("$p", LiveCatalog.byProp.getValue(p.prop).unconfirmed)
    }

    @Test fun eachPartsOwnScale() {
        for (p in Part.entries) { assertEquals("$p", false, OpenParts.isOpen(p, shut(p))); assertEquals("$p", true, OpenParts.isOpen(p, open(p))) }
        // the door windows: 0 is up, 96.5 down; the small ones the other way round
        assertEquals(true, OpenParts.isOpen(Part.FRONT_LEFT, "96.5")); assertEquals(false, OpenParts.isOpen(Part.FRONT_LEFT, "0.3"))
        assertEquals(false, OpenParts.isOpen(Part.SMALL_LEFT, "127.0/0")); assertEquals(true, OpenParts.isOpen(Part.SMALL_RIGHT, "120/1", OpenParts.Scale.HIGH))
        // the same as the page that shows them in percent
        for (p in listOf(Part.FRONT_LEFT, Part.REAR_RIGHT)) for (v in listOf("0", "3.5", "48", "96.5", "127.5")) {
            val pc = LiveCatalog.convert(LiveCatalog.byProp.getValue(p.prop), v).number ?: continue
            assertEquals("$p $v", pc >= .5, OpenParts.isOpen(p, v))
        }
        // not read, or a value nobody knows, is neither
        for (p in Part.entries) for (v in listOf(null, "", "x", "NaN", "-1", "255")) assertNull("$p $v", OpenParts.isOpen(p, v))
        assertNull(OpenParts.isOpen(Part.TRUNK, "2")); assertNull(OpenParts.isOpen(Part.DRIVER_DOOR, "0.5"))
    }

    @Test fun aPartCountsOnceBothItsValuesWereSeen() {
        var seen = Seen()
        assertEquals("known already", listOf(Part.FRONT_LEFT), Part.entries.filter { seen.both(it) })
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

    /** Nobody knows which end of the rear window's is closed: having seen both doesn't tell, so it is never open and never closed. */
    @Test fun aGuessedScaleNeverCounts() {
        val guessed = listOf(Part.REAR_WINDOW)
        assertEquals(guessed, Part.entries.filter { it.guess })
        for (p in guessed) for (v in listOf("0", "40", "127.5")) for (seen in listOf(Seen(), all)) {
            val n = OpenParts.now(seen) { if (it == p) v else null }
            assertTrue(n.open.isEmpty() && n.maybe.isEmpty() && n.closed.isEmpty())
            assertNull("no word of the car's", OpenParts.words(n))
            // with all the rest shut: no word of it, and never "all"
            assertEquals("Doors, windows, trunk and roof closed", words(all) { if (it == p) v else shut(it) })
            assertTrue(OpenParts.left(OpenParts.now(all) { if (it == p) v else shut(it) }).isEmpty())
        }
    }

    @Test fun closedOnlyWhatWasReadAndCounts() {
        assertEquals("Doors, windows, trunk and roof closed", words(raw = car()))
        for (p in Part.entries) {
            val w = words { if (it == p) null else shut(it) }!!
            assertFalse("$p not read: $w", w == "All closed")
            assertFalse("$p: $w", when (p.kind) { Kind.DOOR -> "oors" in w; Kind.WINDOW -> if (p in doggies) "indows" in w && "door windows" !in w else "indows" in w; Kind.TRUNK -> "runk" in w; Kind.REAR_WINDOW -> "ear window" in w; Kind.ROOF -> "oof" in w })
        }
        assertEquals("Windows, trunk and roof closed", words { if (it == Part.DRIVER_DOOR) null else shut(it) })
        assertEquals("a car nobody opened anything on yet", "Nothing open, as far as the car says", words(Seen(), car()))
        assertNull("nothing read", words { null })
    }

    @Test fun plainSentences() {
        assertEquals("Trunk open", words(raw = car(Part.TRUNK)))
        assertEquals("Driver door, trunk and rear left window open", words(raw = car(Part.DRIVER_DOOR, Part.TRUNK, Part.REAR_LEFT)))
        assertEquals("Trunk, rear left window and roof", OpenParts.names(listOf(Part.TRUNK, Part.REAR_LEFT, Part.ROOF)).replaceFirstChar { it.uppercase() })
        assertEquals("2 doors, trunk and front left window open, both doggy windows partly open", words(raw = car(Part.DRIVER_DOOR, Part.REAR_LEFT_DOOR, Part.TRUNK, Part.FRONT_LEFT, Part.SMALL_LEFT, Part.SMALL_RIGHT)))
        assertEquals("The rear left window is still open", OpenParts.stillOpen(listOf(Part.REAR_LEFT)))
        assertEquals("The trunk and 2 windows are still open", OpenParts.stillOpen(listOf(Part.TRUNK, Part.REAR_LEFT, Part.FRONT_LEFT)))
        assertEquals("doors stand open because people get out", listOf(Part.TRUNK, Part.REAR_LEFT, Part.ROOF), OpenParts.left(OpenParts.now(all, car(Part.DRIVER_DOOR, Part.REAR_RIGHT_DOOR, Part.TRUNK, Part.REAR_LEFT, Part.ROOF))))
    }

    /** The roof counts once it was seen closed and open, as a door does; in percent, and never "down". */
    @Test fun theRoof() {
        assertEquals("Roof may be open", words(Seen()) { if (it == Part.ROOF) "40" else null })
        val seen = Seen().with(car()).with(car(Part.ROOF)); assertTrue(seen.both(Part.ROOF))
        assertEquals("Roof partly open", words(seen, car(Part.ROOF)))
        assertEquals("Roof open", words { if (it == Part.ROOF) "100" else shut(it) })
        assertEquals(.4f, OpenParts.amount(Part.ROOF, "40")!!, 0f)
        assertEquals("The roof is still open", OpenParts.stillOpen(listOf(Part.ROOF), mapOf(Part.ROOF to 1f)))
        assertEquals("The roof is still partly open", OpenParts.stillOpen(listOf(Part.ROOF), mapOf(Part.ROOF to .4f)))
        // 127 is no reading
        assertNull(words { if (it == Part.ROOF) "127" else null })
    }

    /** How far down: the doggy windows above all, which run the other way round. */
    @Test fun partOrAllTheWayDown() {
        fun st(v: String) = v + if (v == "127.5") "/0" else "/1"
        fun doggy(l: String, r: String) = words { when (it) { Part.SMALL_LEFT -> st(l); Part.SMALL_RIGHT -> st(r); else -> shut(it) } }
        assertEquals("Doors, windows, trunk and roof closed", doggy("127.5", "127.5"))
        assertEquals("Left doggy window partly open", doggy("64", "127.5")); assertEquals("Right doggy window all the way down", doggy("127.5", "0"))
        assertEquals("Both doggy windows partly open", doggy("100", "20")); assertEquals("Both doggy windows all the way down", doggy("0", "2"))
        assertEquals("Left doggy window all the way down, right one partly open", doggy("0", "64"))
        assertEquals("Front left window all the way down", words { if (it == Part.FRONT_LEFT) "96.5" else shut(it) })
        assertEquals("Trunk open, left doggy window partly open", words(raw = car(Part.TRUNK, Part.SMALL_LEFT)))
        assertEquals(0f, OpenParts.amount(Part.SMALL_LEFT, "127.5/0")!!, 0f)
        for (p in Part.entries) for (v in listOf(null, "x", "-1", "255")) assertNull(OpenParts.amount(p, v))
        for (p in listOf(Part.REAR_WINDOW, Part.TRUNK, Part.DRIVER_DOOR)) assertNull("$p", OpenParts.amount(p, "1"))
        assertEquals("Both doggy windows are still all the way down", OpenParts.stillOpen(listOf(Part.SMALL_LEFT, Part.SMALL_RIGHT), mapOf(Part.SMALL_LEFT to 1f, Part.SMALL_RIGHT to 1f)))
        assertEquals("Both doggy windows are still open", OpenParts.stillOpen(listOf(Part.SMALL_LEFT, Part.SMALL_RIGHT), mapOf(Part.SMALL_LEFT to 1f, Part.SMALL_RIGHT to .4f)))
        assertEquals("The left doggy window is still partly open", OpenParts.stillOpen(listOf(Part.SMALL_LEFT), mapOf(Part.SMALL_LEFT to .4f)))
    }

    // ---- the doggy windows' two scales ----
    /** The tailgate's glass counts on a car whose doggy windows read 0 closed, as it was followed there; on the others it stays unsaid. */
    @Test fun theTailgateGlassGoesByTheDoggyWindowsScale() {
        fun now(s: OpenParts.Scale?, glass: String) = OpenParts.now(Seen(scales = if (s == null) emptyMap() else mapOf(Part.SMALL_LEFT to s, Part.SMALL_RIGHT to s))) { if (it == Part.REAR_WINDOW) glass else null }
        assertTrue(Part.REAR_WINDOW in now(OpenParts.Scale.ZERO, "0.0").closed); assertEquals(listOf(Part.REAR_WINDOW), now(OpenParts.Scale.ZERO, "47.0").open); assertEquals(listOf(Part.REAR_WINDOW), now(OpenParts.Scale.ZERO, "98.0").open)
        for (s in listOf(OpenParts.Scale.HIGH, null)) for (v in listOf("0.0", "47.0", "127.5")) now(s, v).let { assertTrue("$s $v", it.open.isEmpty() && Part.REAR_WINDOW !in it.closed) }
    }


    /** The car of issue 24, reading by reading: 0 closed, 92.5 down; the status says 1 until it is shut. */
    @Test fun aCarThatReadsZeroWhenClosed() {
        for (p in doggies) {
            val rows = listOf("0.0/0" to 0f, "92.5/1" to 1f, "77.0/1" to .832f, "65.5/1" to .708f, "41.0/1" to .443f, "24.0/1" to .259f, "0.0/0" to 0f)
            var seen = Seen()
            for ((raw, a) in rows) {
                seen = seen.with { if (it == p) raw else null }
                val n = OpenParts.now(seen) { if (it == p) raw else null }
                assertEquals(raw, if (a > 0) listOf(p) else emptyList<Part>(), n.open); assertEquals(raw, a == 0f, p in n.closed)
                if (a > 0) assertEquals(raw, a, n.amount.getValue(p), .001f)
            }
            assertEquals(OpenParts.Scale.ZERO, seen.scales[p]); assertEquals(seen, Seen.of(seen.text()))
        }
        val shutOnce = Seen().with { if (it in doggies) "0.0/0" else null }
        fun said(l: String, r: String) = OpenParts.words(OpenParts.now(shutOnce) { when (it) { Part.SMALL_LEFT -> l; Part.SMALL_RIGHT -> r; else -> null } })
        assertEquals("Both doggy windows all the way down", said("92.5/1", "92.5/1")); assertEquals("Left doggy window partly open", said("41.0/1", "0.0/0"))
    }

    /** The other scale, told by the same status. */
    @Test fun aCarThatReads127WhenClosed() {
        val p = Part.SMALL_LEFT; val seen = Seen().with { if (it == p) "127.5/0" else null }
        assertEquals(OpenParts.Scale.HIGH, seen.scales[p]); assertEquals(seen, Seen.of(seen.text()))
        for (owners in listOf(true, false)) {
            assertEquals(false, OpenParts.isOpen(p, "127.5/0", OpenParts.Scale.HIGH, owners))
            assertEquals(1f, OpenParts.amount(p, "0/1", OpenParts.Scale.HIGH, owners)!!, 0f); assertEquals(.5f, OpenParts.amount(p, "63.75/1", OpenParts.Scale.HIGH, owners)!!, .001f)
        }
    }

    /** Before the scale is known, or where the two disagree: never a false "open", and never "closed". */
    @Test fun neverOpenOnAGuess() {
        val p = Part.SMALL_LEFT
        fun at(raw: String?, scale: OpenParts.Scale? = OpenParts.scale(p, raw, false)) = OpenParts.isOpen(p, raw, scale, owners = false)
        // the position alone, without the status: what 2.8.2 got wrong
        for (v in listOf("0", "64", "92.5", "127.5")) for (s in listOf(null) + OpenParts.Scale.entries) assertNull("$v $s", at(v, s))
        // both ends with a status that says open, no scale yet; and what nobody knows
        for (v in listOf("0/1", "127.5/1", "64/0", "110/0", "64/2", "-1/1", "255/1", "x/1", null)) assertNull("$v", at(v))
        assertEquals("only one scale goes so far, and it is open there", true, at("110/1")); assertEquals("open on either scale", true, at("64/1")); assertNull("but how far isn't known", OpenParts.amount(p, "64/1", null, false))
        val n = OpenParts.now(Seen()) { if (it == p) "64/1" else null }; assertEquals(listOf(p), n.maybe); assertTrue(n.open.isEmpty())
        // the status and the scale disagree
        assertNull(at("64/0", OpenParts.Scale.ZERO)); assertNull(at("0/1", OpenParts.Scale.ZERO)); assertNull(at("127.5/1", OpenParts.Scale.HIGH)); assertNull(at("127.5/0", OpenParts.Scale.ZERO))
        // the owner's car goes by the position alone at that end, as it was looked at there
        assertEquals(OpenParts.Scale.HIGH, OpenParts.scale(p, "127.5", owners = true)); assertNull(OpenParts.scale(p, "127.5", owners = false)); assertNull(OpenParts.scale(p, "0", owners = true))
    }

    /** Down at 0 beside a status that is never filled in, on a car known by its 127.5: not closed, and not open either. */
    @Test fun aStatusThatNeverMovesClosesNothing() {
        val p = Part.SMALL_LEFT; fun one(v: String): (Part) -> String? = { if (it == p) v else null }
        var s = Seen().with(one("127.5/0")); s = s.with(one("0/0")); assertEquals(OpenParts.Scale.HIGH, s.scales[p])
        val n = OpenParts.now(s, one("0/0")); assertTrue(p !in n.closed && n.open.isEmpty() && n.maybe.isEmpty())
        // one that was seen at 1 works: then 0 and 0 is closed, also after a stray 127.5 from the wake-up
        s = s.with(one("41/1")); assertEquals(s, Seen.of(s.text())); assertTrue(p in OpenParts.now(s, one("0/0")).closed); s = s.with(one("0/0")); assertEquals(OpenParts.Scale.ZERO, s.scales[p])
        // turned round, 1 at the closed end: that isn't a status that works
        assertTrue(Seen().with(one("127.5/1")).works.isEmpty())
    }

    /** Its status says open and nobody can tell yet: then not "nothing open" either. */
    @Test fun notNothingOpenWhileOneSaysSo() {
        fun says(v: String) = OpenParts.words(OpenParts.now(Seen()) { when (it) { Part.SMALL_LEFT -> v; in doggies -> null; else -> shut(it) } })
        assertNull(says("0/1")); assertEquals("Left doggy window may be open", says("110/1")); assertEquals("Nothing open, as far as the car says", says("0/0"))
    }

    /** Zeros from before the car was awake teach the wrong scale only until the next reading. */
    @Test fun theNewestScaleCounts() {
        val p = Part.SMALL_RIGHT; var s = Seen().with { if (it == p) "0/0" else null }; assertEquals(OpenParts.Scale.ZERO, s.scales[p])
        s = s.with { if (it == p) "127.5/0" else null }; assertEquals(OpenParts.Scale.HIGH, s.scales[p]); assertSame(s, s.with { if (it == p) "127.5/0" else null })
        assertEquals("what an older Driftwood kept says nothing of them", emptyMap<Part, OpenParts.Scale>(), Seen.of("SMALL_LEFT,TRUNK;SMALL_LEFT").scales)
        assertEquals(setOf(Part.TRUNK), Seen.of("SMALL_LEFT,TRUNK;SMALL_LEFT").closed)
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
