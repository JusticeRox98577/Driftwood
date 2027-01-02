package org.oceanlive.nova.icc

import org.junit.Assert.*
import org.junit.Test
import org.oceanlive.nova.icc.RearPanel.Button
import org.oceanlive.nova.icc.RearPanel.Out

/** The rear passengers' climate panel: what counts as a press there, what it is given to show, and that nothing else goes out. */
class RearPanelTest {
    private val n = Button.entries.size
    private fun raw(vararg p: Pair<Button, Int>) = IntArray(n).also { a -> for ((b, v) in p) a[b.ordinal] = v }

    @Test fun aTapIsOnePressAndAHoldGoesOn() {
        val p = RearPanel.Presses(); val got = ArrayList<Pair<Button, Boolean>>()
        fun tick(t: Long, vararg v: Pair<Button, Int>) = p.tick(raw(*v), t) { b, r -> got += b to r }
        tick(0); tick(110, Button.WARMER to 1); tick(220, Button.WARMER to 1); tick(330)
        assertEquals(listOf(Button.WARMER to false), got); got.clear()
        // as read in the car: 1, then 2 after half a second, for as long as it is held
        tick(1_000, Button.FAN_DOWN to 1); tick(1_500, Button.FAN_DOWN to 2); tick(1_700, Button.FAN_DOWN to 2); tick(1_800, Button.FAN_DOWN to 2); tick(2_100, Button.FAN_DOWN to 2); tick(2_200)
        assertEquals(listOf(Button.FAN_DOWN to false, Button.FAN_DOWN to true, Button.FAN_DOWN to true), got); got.clear()
        // a seat and the air direction change once, however long
        for (t in 3_000L..6_000L step 100) tick(t, Button.SEAT_RIGHT to 2, Button.AIR_LEFT to 2)
        assertEquals(setOf(Button.SEAT_RIGHT to false, Button.AIR_LEFT to false), got.toSet()); assertEquals(2, got.size); got.clear()
        // one that hangs doesn't turn the volume up for ever
        tick(9_900); for (t in 10_000L..60_000L step 100) tick(t, Button.LOUDER to 2)
        assertTrue("${got.size}", got.size in 10..25)
    }

    @Test fun alreadyDownIsNoPress() {
        val p = RearPanel.Presses(); val got = ArrayList<Button>()
        for (t in 0L..5_000L step 100) p.tick(raw(Button.LOUDER to 2), t) { b, _ -> got += b }
        p.tick(IntArray(n) { CarButtons.UNREAD }, 5_100) { b, _ -> got += b }; p.tick(raw(Button.LOUDER to 1), 5_200) { b, _ -> got += b }
        assertEquals(emptyList<Button>(), got)
        p.tick(raw(), 5_300) { b, _ -> got += b }; p.tick(raw(Button.LOUDER to 1), 5_400) { b, _ -> got += b }
        assertEquals(listOf(Button.LOUDER), got)
        p.reset(); p.tick(raw(Button.LOUDER to 1), 5_500) { b, _ -> got += b }; assertEquals(1, got.size)
    }

    /** The car as it was read on 2026-12-30: 24.5 °C, fan 2, both rear seats off. */
    @Test fun itShowsTheCarsClimate() {
        val r = RearPanel.readings(listOf(0.0, 1.0, 1.0, 24.5, 2.0, 1.0, 4.0, 4.0, 1.0))
        assertTrue(r.answers)
        assertEquals(mapOf(Out.TEMP to 24.5, Out.FAN to 2.0, Out.SEAT_LEFT to 4.0, Out.SEAT_RIGHT to 4.0, Out.UNIT to 0.0), RearPanel.shows(r, false))
        assertEquals(1.0, RearPanel.shows(r, true)[Out.UNIT])
        assertEquals("the climate is off", 15.0, RearPanel.shows(r.copy(power = false), false)[Out.FAN]); assertEquals(15.0, RearPanel.shows(r.copy(fan = 0), false)[Out.FAN])
        assertEquals("LO", 18.0, RearPanel.shows(r.copy(temp = 17.5), false)[Out.TEMP]); assertEquals("HI", 32.0, RearPanel.shows(r.copy(temp = 32.5), false)[Out.TEMP])
        assertEquals("nothing read, nothing claimed", setOf(Out.UNIT), RearPanel.shows(RearPanel.Readings(), false).keys)
        // locked, off, or silent: its buttons do nothing
        for (raw in listOf(listOf(0.0, 1.0, 0.0), listOf(0.0, 0.0, 1.0), listOf(1.0, 1.0, 1.0), listOf(null, null, null))) assertFalse(RearPanel.readings(raw).answers)
        for (rhd in listOf(true, false)) for (p in RearPanel.readProps(rhd)) assertNotNull(p, VhalProps.byName[p])
        assertTrue(ClimateControl.Temp.DRIVER.status in RearPanel.readProps(false)); assertTrue(ClimateControl.Temp.PASSENGER.status in RearPanel.readProps(true))
    }

    @Test fun theAirGoesRound() {
        assertEquals(listOf(2, 3, 1), (0..2).map { RearPanel.nextAir(it, +1) }); assertEquals(listOf(3, 1, 2), (0..2).map { RearPanel.nextAir(it, -1) })
        assertEquals("shut: opens to the face", 1, RearPanel.nextAir(3, +1)); assertNull(RearPanel.nextAir(null, +1))
    }

    /** Six numbers with their few values; the rear air is never shut from here, and each is a command of the head unit's own. */
    @Test fun nothingElseGoesOut() {
        val all = Out.entries.flatMap { o -> (-80..600).map { it / 4.0 }.filter(o::takes).map(o::command) }.toSet()
        val want = (36..64).map { "SETF 559940987 ${ClimateControl.tempText(it / 2.0)}" } + ((1..7) + 15).map { "SETI 557843846 $it" } +
            (1..4).flatMap { listOf("SETI 557843837 $it", "SETI 557843841 $it") } + (0..1).map { "SETI 557843854 $it" } + (1..3).map { "SETI 557843896 $it" }
        assertEquals(want.toSet(), all)
        for (o in Out.entries) { assertTrue(o.name, VhalBridge.WriteRules.writable(VhalProps.byName.getValue(o.prop))); assertFalse(o.takes(Double.NaN)) }
        for (b in Button.entries) assertFalse(VhalBridge.WriteRules.writable(VhalProps.byName.getValue(b.prop)))
    }

    /** The buttons are read over one connection that stays, opened anew when it breaks; not where it would keep everybody else out. */
    @Test(timeout = 20_000) fun oneConnectionStaysOpen() {
        val connections = java.util.concurrent.atomic.AtomicInteger(); val clients = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val takes = kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) server.accept().let { s -> connections.incrementAndGet(); clients += s
            kotlin.concurrent.thread(isDaemon = true) { runCatching { s.getInputStream().bufferedReader().forEachLine { l -> s.getOutputStream().write((if (l.endsWith("557843033")) "OK 1\n" else "OK 0\n").toByteArray()) } } } } } }
        val port = VhalBridge.port; val now = VhalBridge.now; var t = 1_000_000L
        try {
            VhalBridge.resetForTest(); VhalBridge.port = server.localPort; VhalBridge.now = { t }; VhalBridge.onMainThread = { false }
            assertTrue(VhalBridge.available())
            val batch = VhalBridge.prepareBatch(Button.entries.map { VhalProps.byName.getValue(it.prop) })!!
            val replies = arrayOfNulls<String>(n); val raw = IntArray(n); val k = VhalBridge.Kept()
            assertEquals(n, k.read(batch, replies, raw)); val before = connections.get()
            repeat(20) { t += 100; assertEquals(n, k.read(batch, replies, raw)) }
            assertEquals("no new connection", before, connections.get())
            assertEquals(1, raw[Button.FAN_DOWN.ordinal]); assertEquals(1, raw.sum())
            clients.forEach { it.close() }
            assertTrue(k.read(batch, replies, raw) <= 0); assertEquals("opened again", n, k.read(batch, replies, raw)); assertTrue(k.works)
            // nobody else asked for a while: another connection is tried, and it answers
            t += VhalBridge.ALONE_MS + 1
            assertEquals(n, k.read(batch, replies, raw)); assertTrue(k.works)
            // now it doesn't: a bridge for one at a time
            // (one that is just being taken would still be answered: wait until nobody takes any)
            server.close(); takes.join(5_000); assertFalse(takes.isAlive); t += VhalBridge.ALONE_MS + 1
            assertTrue(k.read(batch, replies, raw) <= 0); assertFalse(k.works)
        } finally { VhalBridge.port = port; VhalBridge.now = now; VhalBridge.resetForTest(); server.close() }
    }

    /** A press counts only where the panel, its power and its lock were read in the same look. */
    @org.junit.Test fun aLockedPanelTakesNoPress() {
        org.junit.Assert.assertTrue(RearPanel.mayPress(0, 1, 1))
        val unread = CarButtons.UNREAD
        for ((s, o, l) in listOf(Triple(1, 1, 1), Triple(0, 0, 1), Triple(0, 1, 0), Triple(unread, 1, 1), Triple(0, unread, 1), Triple(0, 1, unread)))
            org.junit.Assert.assertFalse("$s $o $l", RearPanel.mayPress(s, o, l))
    }
}
