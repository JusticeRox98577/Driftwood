package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CarButtons.Action
import java.util.PriorityQueue

/**
 * One press, one act, whichever way it comes. A small car: it hands each key event to the focused window (as the ICC
 * does) and writes it to its log, each a moment later; Driftwood's side is the real CarKeyOnce, CarKeys.Path and
 * CarKeyLog, wired as CarButtonsRunner wires them. All in one thread, as on the car (the main one).
 */
class CarKeyOnceTest {
    /** Who has the key focus, as the car's window manager has it. */
    private enum class Focus { DRIFTWOOD, OTHER }

    private inner class Car(
        val eventMs: Long = 8, val logMs: Long = 25,
        /** How long Driftwood hears of a focus change after it happened. */
        val focusMs: Long = 30,
        /** What the event says its time is. */
        val eventTime: (Long) -> Long = { it },
        var cfg: CarKeys.Config = CarKeys.Config(),
    ) {
        var now = 1_000_000L
        private var seq = 0L
        private val todo = PriorityQueue<Triple<Long, Long, () -> Unit>>(compareBy({ it.first }, { it.second }))
        fun later(ms: Long, what: () -> Unit) { todo += Triple(now + ms, seq++, what) }
        fun run(ms: Long) {
            val end = now + ms
            while (todo.isNotEmpty() && todo.peek()!!.first <= end) { val (t, _, f) = todo.poll()!!; now = t; f() }
            now = end
        }

        // ---- the car
        var focus = Focus.OTHER
            private set
        var log = true
        fun focus(f: Focus) { focus = f; later(focusMs) { val h = f == Focus.DRIFTWOOD; if (h != held) { held = h; changedAt = now } } }
        /** One event of the car's key handling: to the focused window now, and into the log. */
        fun send(code: Int, down: Boolean, repeat: Int = 0) {
            val sent = now
            held5s?.let { it += { window(code, down, repeat, sent) } }
            if (focus == Focus.DRIFTWOOD) later(eventMs) { window(code, down, repeat, sent) }
            if (log) later(logMs) { line(code, down, repeat, sent) }
        }
        /** Driftwood's page is opening: no window has the focus, and Android keeps the events until one has (5 s at most). */
        private var held5s: ArrayList<() -> Unit>? = null
        fun opening() { focus(Focus.OTHER); held5s = ArrayList() }
        fun opened() { val all = held5s!!; held5s = null; focus(Focus.DRIFTWOOD); later(eventMs) { all.forEach { it() } } }
        /** The left wheel's notch, as in the excerpt: down, 120 ms, up; the next one 250 ms later. */
        fun notch(code: Int, repeat: Int = 0) { send(code, true, repeat); run(120); send(code, false, repeat); run(250) }

        // ---- Driftwood
        var held = false; var changedAt = 0L
        var scope = CarKeyLog.Scope.ALL
        var enabled = true
        var steering = false
        val fired = ArrayList<Pair<Action, Boolean>>()
        val firedAt = ArrayList<Long>()
        val steered = ArrayList<Int>()
        /** What Driftwood's window answered each event (true: taken). */
        val answers = ArrayList<Boolean>()
        private val path = CarKeys.Path({ enabled }, { cfg }, { false }, {}, { _, a, r -> fired += a to r; firedAt += now },
            steering = { code, down, r -> (steering && code in SteeringAdjust.KEYS).also { if (it && down) steered += r } })
        private val once = CarKeyOnce()
        fun window(code: Int, down: Boolean, repeat: Int, sent: Long) {
            val (at, near) = CarKeyOnce.sentAt(eventTime(sent), now, now)
            answers += once.window(code, down, repeat, at, near) { r -> path.on("window", code, down, r, repeat) }
        }
        private fun line(code: Int, down: Boolean, repeat: Int, sent: Long) {
            val p = once.log(code, down, repeat, sent, held, { CarKeyLog.takes(scope, code, cfg.action(code)) }) { r -> path.on("log", code, down, r, repeat) } ?: return
            later(CarKeyOnce.WAIT_MS) { once.settle(code, p, CarKeyOnce.actsAlone(held, changedAt, sent)) { d, r -> path.on("log", code, d, r, repeat) } }
        }
        val actions get() = fired.map { it.first }
    }

    private fun car(f: Focus, eventMs: Long = 8, logMs: Long = 25, eventTime: (Long) -> Long = { it }) =
        Car(eventMs, logMs, eventTime = eventTime).apply { focus(f); run(5_000) }

    @Test fun overAnotherAppEveryPressActsOnceAndQuickly() {
        val c = car(Focus.OTHER)
        val at = c.now
        c.notch(287); c.notch(288); c.notch(289); c.notch(286)
        assertEquals(listOf(Action.VOLUME_UP, Action.VOLUME_DOWN, Action.PLAY_PAUSE, Action.NEXT_TRACK), c.actions)
        assertEquals(25L, c.firedAt.first() - at)                 // as soon as the line is read: nothing to wait for
        assertTrue(c.fired.none { it.second })
    }

    @Test fun inDriftwoodTheEventActsAndTheLineDoesnt() {
        for ((eventMs, logMs) in listOf(8L to 25L, 60L to 5L, 140L to 5L)) {        // the event first, or a busy window behind its line
            val c = car(Focus.DRIFTWOOD, eventMs, logMs)
            repeat(5) { c.notch(291) }
            assertEquals(List(5) { Action.VOLUME_UP }, c.actions)
            assertEquals(eventMs, c.firedAt.first() - 1_005_000)     // no later than without the log
            assertTrue(c.answers.isNotEmpty() && c.answers.all { it }) // down and up taken: nobody else sees half a key
        }
    }

    /** Without the log (no permission, switched off) Driftwood's own window works as it always did. */
    @Test fun withoutTheLogNothingChanges() {
        val c = car(Focus.DRIFTWOOD); c.log = false
        c.notch(287); c.notch(290)
        assertEquals(listOf(Action.VOLUME_UP), c.actions)
        assertEquals(listOf(true, true, false, false), c.answers)
    }

    /** An event whose own time makes no sense: in front only the event acts, whatever the line says. */
    @Test fun anUnreadableEventTimeNeverDoubles() {
        for (t in listOf<(Long) -> Long>({ 0L }, { it - 9_000_000 }, { it + 60_000 })) for (eventMs in listOf(8L, 90L, 400L)) {
            val c = car(Focus.DRIFTWOOD, eventMs = eventMs, eventTime = t)
            repeat(4) { c.notch(287) }; c.run(2_000)
            assertEquals("event after $eventMs ms", List(4) { Action.VOLUME_UP }, c.actions)
        }
    }

    /** The focus moves at any moment around a press, to Driftwood or away, with any order of what is heard first. */
    @Test fun aFocusChangeAtAnyMomentStillActsOnce() {
        for (to in Focus.entries) for (eventMs in listOf(2L, 40L, 160L)) for (logMs in listOf(3L, 30L, 120L)) for (heard in listOf(1L, 30L, 200L)) for (move in -300L..300L step 10) {
            val c = Car(eventMs, logMs, heard)
            c.focus(if (to == Focus.DRIFTWOOD) Focus.OTHER else Focus.DRIFTWOOD); c.run(5_000)
            c.later(400 + move) { c.focus(to) }
            c.later(400) { c.send(287, true) }
            c.later(520) { c.send(287, false) }
            c.run(3_000)
            assertEquals("to $to at $move, event $eventMs log $logMs heard $heard", listOf(Action.VOLUME_UP to false), c.fired)
            // and the next press, wherever it goes, too
            c.notch(287); c.run(1_000)
            assertEquals(2, c.fired.size)
        }
    }

    /** Many quick notches while Driftwood's page opens: the log's lines act, then all the events come at once. */
    @Test fun manyNotchesWhileDriftwoodOpensActOnceEach() {
        for (n in listOf(1, 8, 9, 20, 36)) for (gap in listOf(130L, 200L, 330L)) for (heard in listOf(1L, 30L, 200L)) {
            if (n * gap > 5_000) continue                             // Android drops what it kept longer
            val c = Car(8, 25, heard); c.focus(Focus.OTHER); c.run(5_000)
            c.opening()
            repeat(n) { c.send(287, true); c.run(gap / 2); c.send(287, false); c.run(gap - gap / 2) }
            c.opened(); c.run(2_000)
            assertEquals("$n notches, $gap ms apart, heard after $heard", List(n) { Action.VOLUME_UP to false }, c.fired)
            assertTrue(c.answers.size == 2 * n && c.answers.all { it })
            c.notch(287); c.run(500)
            assertEquals(n + 1, c.fired.size)
        }
        // the same with the last notches after the page came up, and the event's time by the car's other clock
        val c = Car(8, 25, 30); c.focus(Focus.OTHER); c.run(5_000); c.opening()
        repeat(20) { c.notch(291) }; c.opened(); repeat(5) { c.notch(291) }; c.run(1_000)
        assertEquals(25, c.fired.size)
    }

    /** An event is known again for as long as the press is remembered. */
    @Test fun aLateEventIsStillTheSamePress() {
        val now = 1_000_000L
        for (age in listOf(0L, 4_999L, 5_001L, CarKeyOnce.KEPT_MS)) assertEquals(now - age to CarKeyOnce.MATCH_MS, CarKeyOnce.sentAt(now - age, uptime = now, sinceBoot = now))
        assertEquals(now to CarKeyOnce.LATE_MS, CarKeyOnce.sentAt(now - CarKeyOnce.KEPT_MS - 1, uptime = now, sinceBoot = now))
    }

    /** Held over one window and let go over the other: the repeats come from one way only. */
    @Test fun aHeldKeyRepeatsOnce() {
        for (first in Focus.entries) for (move in listOf(60L, 210L, 330L)) {
            val c = car(first)
            c.later(move) { c.focus(Focus.entries.first { it != first }) }
            c.send(287, true, 0)
            for (r in 1..6) { c.run(100); c.send(287, true, r) }
            c.run(100); c.send(287, false); c.run(1_000)
            assertEquals("one press", 1, c.fired.count { !it.second })
            assertTrue("$first $move: ${c.fired.size}", c.fired.size in 1..7)
            // over another app all of them, once each
            if (first == Focus.OTHER) assertEquals(7, c.fired.size)
        }
        val c = car(Focus.DRIFTWOOD)
        c.send(287, true); for (r in 1..3) { c.run(100); c.send(287, true, r) }; c.run(100); c.send(287, false); c.run(1_000)
        assertEquals(4, c.fired.size)
        // a track never repeats
        val t = car(Focus.OTHER)
        t.send(286, true); for (r in 1..3) { t.run(100); t.send(286, true, r) }; t.run(100); t.send(286, false); t.run(1_000)
        assertEquals(listOf(Action.NEXT_TRACK to false), t.fired)
    }

    /** This car counts a quick notch as "repeat:1" of the one before, though that one was let go (the excerpt, 10:20:18.781). */
    @Test fun aQuickNotchIsAPressOfItsOwn() {
        for (f in Focus.entries) for (log in listOf(true, false)) {
            val c = car(f); c.log = log
            c.notch(292); c.notch(292); c.notch(292, repeat = 1); c.run(500)
            assertEquals("$f log=$log", if (f == Focus.OTHER && !log) 0 else 3, c.fired.count { it == Action.VOLUME_DOWN to false })
            assertEquals(if (f == Focus.OTHER && !log) 0 else 3, c.fired.size)
        }
        // the steering column still gets the count the car sent (a notch of two)
        val s = car(Focus.DRIFTWOOD); s.steering = true
        s.notch(292); s.notch(292, repeat = 1)
        assertEquals(listOf(0, 1), s.steered); assertTrue(s.fired.isEmpty())
        // a hold that began elsewhere isn't one: its repeats pass, as ever
        val h = car(Focus.DRIFTWOOD); h.log = false
        h.window(287, true, 4, h.now); h.window(287, false, 0, h.now + 100)
        assertTrue(h.fired.isEmpty()); assertEquals(listOf(false, false), h.answers)
    }

    /** The excerpt as it was driven, over another app and in Driftwood: every notch and the press, once each. */
    @Test fun theRealExcerptActsOnceEach() {
        val events = CarKeyLogTest.EXCERPT.filter { "CAR.INPUT" in it }.map { l ->
            val k = CarKeyLog.parse(l)!!; val (s, ms) = Regex("""10:20:(\d\d)\.(\d\d\d)""").find(l)!!.destructured
            (s.toLong() * 1000 + ms.toLong()) to k
        }
        val want = List(3) { Action.VOLUME_UP } + List(3) { Action.VOLUME_DOWN } + List(4) { Action.VOLUME_UP } + List(3) { Action.VOLUME_DOWN } + Action.PLAY_PAUSE
        for (f in Focus.entries) {
            val c = car(f)
            for ((t, k) in events) c.later(t - events.first().first) { c.send(k.code, k.down, k.repeat) }
            c.run(20_000)
            assertEquals("$f", want, c.actions)
        }
    }

    @Test fun whatIsNotDriftwoodsIsLeftAlone() {
        val c = car(Focus.OTHER)
        c.scope = CarKeyLog.Scope.NONE                                // Fisker's launcher shown, or the log isn't read
        c.notch(287); c.notch(286)
        assertTrue(c.fired.isEmpty())
        c.scope = CarKeyLog.Scope.NOT_TRACKS                          // CoastPlay on screen
        c.notch(287); c.notch(286); c.notch(289); c.notch(291)
        assertEquals(listOf(Action.VOLUME_UP, Action.VOLUME_UP), c.actions)
        // the switch off: nothing, held or not
        c.enabled = false; c.scope = CarKeyLog.Scope.ALL; c.notch(287)
        assertEquals(2, c.fired.size)
        // a press that was left alone isn't kept: the event of the next one in Driftwood acts
        c.enabled = true; c.scope = CarKeyLog.Scope.NONE; c.focus(Focus.DRIFTWOOD); c.run(2_000); c.notch(287)
        assertEquals(3, c.fired.size)
    }

    /** HOME given to a key: Driftwood comes up under the finger, and the up arrives in its window. */
    @Test fun aPressThatBringsDriftwoodUpActsOnce() {
        val c = car(Focus.OTHER)
        c.cfg = c.cfg.with(290, Action.HOME)
        c.send(290, true); c.run(60); c.focus(Focus.DRIFTWOOD); c.run(60); c.send(290, false); c.run(1_000)
        assertEquals(listOf(Action.HOME), c.actions)
        assertEquals(1, c.answers.size)
    }

    @Test fun theEventsOwnTime() {
        // Android's clock for it stops while the car sleeps: 100 s asleep since the start
        assertEquals(1_000_000L - 12 to CarKeyOnce.MATCH_MS, CarKeyOnce.sentAt(900_000 - 12, uptime = 900_000, sinceBoot = 1_000_000))
        assertEquals(1_000_000L - 12 to CarKeyOnce.MATCH_MS, CarKeyOnce.sentAt(1_000_000 - 12, uptime = 900_000, sinceBoot = 1_000_000))
        assertEquals(1_000_000L to CarKeyOnce.LATE_MS, CarKeyOnce.sentAt(0, uptime = 900_000, sinceBoot = 1_000_000))
        assertFalse(CarKeyOnce.actsAlone(focusedNow = true, changedAt = 10_000, pressAt = 20_000))
        assertTrue(CarKeyOnce.actsAlone(focusedNow = false, changedAt = 10_000, pressAt = 20_000))
        assertTrue(CarKeyOnce.actsAlone(focusedNow = true, changedAt = 20_020, pressAt = 20_000))
    }
}
