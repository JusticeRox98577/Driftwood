package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CarProfileModel.Vent as At
import org.oceanlive.nova.icc.StockClimate.Vent

/** "Open the vents again when the car starts" (icc/VentsAtStart.kt) against a car whose climate computer counts its motors' steps. */
class VentsAtStartTest {
    private val shut = At(null, ClimateControl.VENT_CLOSED)

    /** [says]: what it reads. A vent is where it was sent at once, or goes there one place every [slow] ms. */
    private inner class Car(val says: LinkedHashMap<Vent, At>, val slow: Long = 0) : VentsAtStart.Io {
        /** Moved by a finger since this last wrote to it. */
        val touched = HashSet<Vent>()
        private val on = HashMap<Vent, Triple<At, At, Long>>()
        var t = 0L; var owed: String? = null; var answers = true; var keeps = true
        val did = ArrayList<Pair<Vent, At>>(); val at = ArrayList<Long>()
        var onSleep: () -> Unit = {}
        override fun now() = t
        override fun sleep(ms: Long) { t += ms; onSleep() }
        override fun read(): Map<Vent, At> {
            for ((v, w) in on) says[v] = w.let { (from, to, since) ->
                val left = to.leftRight - from.leftRight; val went = ((t - since) / slow).toInt().coerceAtMost(Math.abs(left))
                if (went == Math.abs(left)) to else At(to.upDown ?: from.upDown, from.leftRight + Integer.signum(left) * went)
            }
            return if (answers) LinkedHashMap(says) else emptyMap()
        }
        override fun write(v: Vent, at: At): String? {
            if (!answers) return VhalBridge.NOT_AVAILABLE
            assertTrue("written down before it is closed, and until it was opened", owed.orEmpty().contains(v.name))
            read(); touched -= v
            did += v to at; this.at += t
            if (slow == 0L) says[v] = at else on[v] = Triple(says.getValue(v), at, t)
            return null
        }
        override fun moved(v: Vent) = v in touched
        fun finger(v: Vent, at: At) { says[v] = at; on -= v; touched += v }
        override fun owe(record: String?): Boolean { if (keeps) owed = record; return keeps }
    }

    private fun car() = Car(linkedMapOf(Vent.LEFT to At(5, 7), Vent.MID_LEFT to At(6, 6), Vent.MID_RIGHT to shut, Vent.RIGHT to At(1, 11)))

    @Test fun closedThenOpenAsItWas() {
        val c = car(); val before = LinkedHashMap(c.says)
        VentsAtStart.run(Vent.entries.toSet(), c)
        assertEquals("the same places again", before, c.says)
        assertEquals("the one the driver closed stays closed", listOf(Vent.LEFT, Vent.MID_LEFT, Vent.RIGHT), c.did.take(3).map { it.first })
        assertTrue(c.did.take(3).all { it.second.closed }); assertEquals(6, c.did.size)
        assertTrue("never two motors at once", c.at.zipWithNext().all { (a, b) -> b - a >= VentsAtStart.GAP_MS })
        assertTrue("time to close", c.at[3] - c.at[2] >= VentsAtStart.CLOSE_MS)
        assertEquals(null, c.owed)
    }

    @Test fun onlyTheOnesChosen() {
        val c = car(); VentsAtStart.run(setOf(Vent.LEFT), c)
        assertEquals(listOf(Vent.LEFT to shut, Vent.LEFT to At(5, 7)), c.did)
        val d = car(); VentsAtStart.run(setOf(Vent.MID_RIGHT), d); assertEquals("it says it is closed", 0, d.did.size)
        val e = car(); VentsAtStart.run(emptySet(), e); assertEquals(0, e.did.size)
        val n = Car(linkedMapOf()); assertTrue(VentsAtStart.run(Vent.entries.toSet(), n).contains("not read")); assertEquals(0, n.did.size)
    }

    @Test fun nothingWithoutWritingItDown() {
        val c = car(); c.keeps = false; VentsAtStart.run(Vent.entries.toSet(), c); assertEquals(0, c.did.size)
    }

    /** The bridge goes while they are closed: what is still to be opened stays written down, and is opened later. */
    @Test fun noVentStaysShut() {
        val c = car(); var n = 0
        c.onSleep = { if (c.did.size == 3 && ++n == 1) c.answers = false }
        VentsAtStart.run(Vent.entries.toSet(), c)
        val left = VentsAtStart.decode(c.owed)
        assertEquals(mapOf(Vent.LEFT to At(5, 7), Vent.MID_LEFT to At(6, 6), Vent.RIGHT to At(1, 11)), left)
        c.answers = true; VentsAtStart.open(left, c)
        assertEquals("another place than the old one says nothing about a finger", 6, c.did.size)
        assertEquals(At(5, 7), c.says[Vent.LEFT]); assertEquals(At(1, 11), c.says[Vent.RIGHT]); assertEquals(null, c.owed)
    }

    /** The driver moved one while it was closed: theirs stays, also shut. */
    @Test fun aFingerWins() {
        for (theirs in listOf(At(9, 9), shut)) {
            val c = car(); c.onSleep = { if (c.did.size == 3) c.finger(Vent.LEFT, theirs) }
            val said = VentsAtStart.run(Vent.entries.toSet(), c)
            assertEquals(theirs, c.says[Vent.LEFT]); assertFalse(c.did.contains(Vent.LEFT to At(5, 7))); assertEquals(At(1, 11), c.says[Vent.RIGHT])
            assertEquals(null, c.owed); assertTrue(said, said.endsWith("opened as before; somebody else moved ${Vent.LEFT.label.lowercase()}"))
        }
        val c = car(); c.onSleep = { if (c.did.size == 1) c.finger(Vent.LEFT, At(9, 9)) }
        assertTrue(VentsAtStart.run(setOf(Vent.LEFT), c).contains("not opened; ")); assertEquals(1, c.did.size)
    }

    /** A slow or sticking vent is anywhere between open and shut when the time is over: it gets its old place back all the same. */
    @Test fun aVentStillOnItsWayIsOpenedAgain() {
        for (slow in listOf(1_000L, 4_000L, 7_000L, 60_000L)) {
            val c = Car(linkedMapOf(Vent.LEFT to At(5, 7)), slow)
            var there: At? = null; c.onSleep = { if (c.did.size == 1) there = c.read()[Vent.LEFT] }
            VentsAtStart.run(setOf(Vent.LEFT), c)
            if (slow > 3_000) assertFalse("it never got there", there!!.closed)
            assertEquals("$slow", listOf(Vent.LEFT to shut, Vent.LEFT to At(5, 7)), c.did); assertEquals(null, c.owed)
            assertTrue(c.at[1] - c.at[0] <= VentsAtStart.CLOSE_MAX_MS + 2_000)
            c.t += 11 * slow; assertEquals(At(5, 7), c.read()[Vent.LEFT])
        }
    }

    /** One reading that is missing isn't a vent that is shut: it gets its time. */
    @Test fun aMissedReadingEndsNothing() {
        val c = Car(linkedMapOf(Vent.LEFT to At(5, 7)), 2_000)
        c.onSleep = { c.answers = c.did.size != 1 || c.t !in 5_500L..6_500L }
        VentsAtStart.run(setOf(Vent.LEFT), c)
        assertTrue("${c.at}", c.at[1] - c.at[0] >= 10_000)
    }

    /** Who moved a vent last, as the bridge keeps it: a finger's command that the car took. */
    @Test fun whoMovedIt() {
        val car = FakeCar(); car.install()
        try {
            val v = Vent.LEFT.control
            fun ok(r: VhalBridge.Result) = assertTrue("$r", r is VhalBridge.Result.Ok)
            assertFalse(VhalBridge.ventMoved(v))
            ok(VhalBridge.writeVent(v, 5, 7)); assertTrue(VhalBridge.ventMoved(v)); assertFalse(VhalBridge.ventMoved(Vent.RIGHT.control))
            car.clock += 1_000; ok(VhalBridge.writeVent(v, null, ClimateControl.VENT_CLOSED, again = true)); assertFalse(VhalBridge.ventMoved(v))
            // a driver's own climate counts as well
            car.clock += 1_000; ok(VhalBridge.byItself { VhalBridge.writeVent(v, 9, 9) }); assertTrue(VhalBridge.ventMoved(v))
            // refused: nothing moved
            car.clock += 1_000; ok(VhalBridge.writeVent(v, null, ClimateControl.VENT_CLOSED, again = true))
            assertTrue(VhalBridge.writeVent(v, 5, 99) is VhalBridge.Result.Err); assertFalse(VhalBridge.ventMoved(v))
        } finally { car.uninstall() }
    }

    // ---- when the car's start gets it ----

    private val all = Vent.entries.toSet()
    /** The runner's looks every three seconds from [from] on, until the start got it (when that was) or [ms] are over. */
    private fun VentsAtStart.Start.looks(from: Long, ms: Long, on: (Long) -> Boolean = { true }, read: (Long) -> Set<Vent>): Long? {
        for (t in from..from + ms step 3_000) if (ready(on(t), t) && due && goes(all, read(t), t)) return t
        return null
    }

    @Test fun theStartGetsItOnce() {
        val s = VentsAtStart.Start(true, 0)
        assertEquals("not before the climate computer is up", VentsAtStart.READY_MS, s.looks(0, 600_000) { all })
        assertFalse(s.due); assertEquals(null, s.looks(15_000, 600_000) { all })
        assertEquals("an update, a crash", null, VentsAtStart.Start(false, 0).looks(0, 600_000) { all })
        // left for a while: getting in again is a start; a short dark screen isn't
        assertEquals(null, s.looks(618_000, 200_000, on = { it > 618_000 + VentsAtStart.LEFT_MS - 10_000 }) { all })
        s.looks(900_000, 30_000) { all }
        assertEquals(940_000 + VentsAtStart.LEFT_MS + VentsAtStart.READY_MS, s.looks(940_000 + VentsAtStart.LEFT_MS, 60_000) { all })
    }

    /** The one reading at the start that gets no answer, or not from every vent chosen, doesn't use the start up. */
    @Test fun aMissedReadingAtTheStartIsTriedAgain() {
        assertEquals(24_000L, VentsAtStart.Start(true, 0).looks(0, 600_000) { if (it < 24_000) emptySet() else all })
        assertEquals(60_000L, VentsAtStart.Start(true, 0).looks(0, 600_000) { if (it < 60_000) all - Vent.LEFT else all })
        val s = VentsAtStart.Start(true, 0)
        assertEquals("then it does those it can read", VentsAtStart.READY_MS + VentsAtStart.GIVE_UP_MS, s.looks(0, 600_000) { all - Vent.LEFT }); assertFalse(s.due)
        // and says which it couldn't
        val c = car(); c.says -= Vent.LEFT
        val said = VentsAtStart.run(all, c); assertTrue(said, said.endsWith("opened as before (not read: ${Vent.LEFT.label.lowercase()})")); assertEquals(4, c.did.size)
        // the car went off meanwhile: from the beginning, with all its time
        val o = VentsAtStart.Start(true, 0)
        assertEquals(63_000 + VentsAtStart.READY_MS + VentsAtStart.GIVE_UP_MS, o.looks(0, 600_000, on = { it !in 60_000L..62_000L }) { emptySet() })
    }

    /** Vents that were just sent somewhere (a finger, a driver's own climate, this itself) are on their way: where they are now isn't where they belong. */
    @Test fun notWhileTheyMove() {
        val car = FakeCar(); car.install()
        try {
            assertTrue(VhalBridge.ventsStill(VentsAtStart.STILL_MS))
            VhalBridge.writeVent(Vent.LEFT.control, 5, 7); assertFalse(VhalBridge.ventsStill(VentsAtStart.STILL_MS))
            car.clock += VentsAtStart.STILL_MS - 1; assertFalse(VhalBridge.ventsStill(VentsAtStart.STILL_MS)); car.clock += 1; assertTrue(VhalBridge.ventsStill(VentsAtStart.STILL_MS))
            // both ways it begins ask for that
            val code = java.io.File("src/main/java/org/oceanlive/nova/icc/VentsAtStart.kt").readText()
            assertTrue("while (!VhalBridge.ventsStill(VentsAtStart.STILL_MS)) Thread.sleep" in code && "|| !VhalBridge.ventsStill(VentsAtStart.STILL_MS)) continue" in code)
        } finally { car.uninstall() }
    }

    @Test fun whatIsWrittenDown() {
        val m = mapOf(Vent.LEFT to At(5, 7), Vent.RIGHT to At(1, 11))
        assertEquals(m, VentsAtStart.decode(VentsAtStart.encode(m)))
        assertEquals(null, VentsAtStart.encode(mapOf(Vent.LEFT to shut)))
        for (s in listOf(null, "", "LEFT", "LEFT=", "LEFT=5", "LEFT=0/7", "LEFT=5/12", "UP=5/5", "LEFT=a/b")) assertTrue("$s", VentsAtStart.decode(s).isEmpty())
    }
}
