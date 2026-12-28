package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.BackgroundCar.Doing
import org.oceanlive.nova.icc.OpenParts.Kind
import org.oceanlive.nova.icc.OpenParts.Part
import org.oceanlive.nova.icc.OpenParts.Seen

/** When what is open is read, and the card as the driver gets out: once per stop (icc/OpenWatch.kt). */
class OpenWatchTest {
    private var now = 5_000_000L
    private var parked = false
    private var tells = true
    private var meant = false
    private var doing = Doing.DRIVING
    private val open = mutableSetOf<Part>()
    private val cards = mutableListOf<List<Part>>()
    private val kept = mutableListOf<Seen>()
    private var reads = 0
    private var silent = false
    private val engine = OpenWatch.Engine(Seen(Part.entries.toSet(), Part.entries.toSet()), { now }, { parked }, { tells }, { meant }, { kept += it }, { cards += it })

    private fun says(p: Part) = when { p in open && (p.kind == Kind.WINDOW || p.kind == Kind.REAR_WINDOW) -> "50"; p in open -> "1"
        p == Part.SMALL_LEFT || p == Part.SMALL_RIGHT || p == Part.REAR_WINDOW -> "127.5"; else -> "0" }

    /** As the reader does it, every 2 s at the most. */
    private fun run(ms: Long) {
        val end = now + ms; var asked = now - 60_000
        while (now < end) {
            engine.every(doing)?.let { if (now - asked >= it) { asked = now; reads++; engine.got(if (silent) emptyMap() else Part.entries.associate { p -> p.prop to says(p) }) } }
            now += 1_000
        }
    }
    private fun drive() { doing = Doing.DRIVING; parked = false; run(10_000); reads = 0; cards.clear() }
    private fun park() { doing = Doing.PARKED; parked = true }

    @Test fun theCardNamesWhatIsLeftOpenOncePerStop() {
        open += Part.REAR_LEFT
        drive(); park(); run(10_000)
        assertTrue("not before the door opens", cards.isEmpty())
        open += Part.DRIVER_DOOR; run(4_000)
        assertEquals(listOf(listOf(Part.REAR_LEFT)), cards)
        // the door closed again: gone a little later, and no second one at this stop
        open -= Part.DRIVER_DOOR; run(4_000); assertEquals(1, cards.size)
        run(8_000); assertEquals(listOf(listOf(Part.REAR_LEFT), emptyList()), cards)
        val n = reads; open += Part.DRIVER_DOOR; run(60_000)
        assertEquals(2, cards.size); assertEquals("nothing more to wait for: not read any more", n, reads)
        // the next stop
        open -= Part.DRIVER_DOOR; drive(); park(); run(10_000); open += Part.DRIVER_DOOR; run(4_000)
        assertEquals(listOf(listOf(Part.REAR_LEFT)), cards)
    }

    @Test fun itFollowsWhatIsClosedAndGoesWithTheLast() {
        open += listOf(Part.REAR_LEFT, Part.TRUNK); drive(); park(); run(4_000)
        open += Part.DRIVER_DOOR; run(4_000); open -= Part.TRUNK; run(4_000); open -= Part.REAR_LEFT; run(4_000)
        assertEquals(listOf(listOf(Part.TRUNK, Part.REAR_LEFT), listOf(Part.REAR_LEFT), emptyList()), cards)
    }

    @Test fun nothingLeftOpenNoCard() {
        drive(); park(); run(4_000)
        // the others get out too: their doors aren't forgotten windows
        open += listOf(Part.DRIVER_DOOR, Part.PASSENGER_DOOR, Part.REAR_LEFT_DOOR); run(30_000)
        assertTrue(cards.isEmpty())
    }

    @Test fun notAtAStartNotOnPurposeNotWhenSwitchedOff() {
        // Driftwood starts with the car in Park: whoever opens the door gets in
        open += Part.REAR_LEFT; park(); run(10_000); open += Part.DRIVER_DOOR; run(30_000)
        assertEquals(0, reads); assertTrue(cards.isEmpty())
        // camping or dog mode: the windows are meant to be open
        open -= Part.DRIVER_DOOR; drive(); park(); meant = true; run(4_000); open += Part.DRIVER_DOOR; run(10_000)
        assertTrue(cards.isEmpty())
        meant = false; open -= Part.DRIVER_DOOR; drive(); park(); tells = false; run(4_000); open += Part.DRIVER_DOOR; run(10_000)
        assertTrue(cards.isEmpty()); assertEquals("and nothing is read for it", 0, reads)
    }

    @Test fun itGoesByItselfWithOkAndOnTheRoad() {
        open += Part.TRUNK; drive(); park(); run(4_000); open += Part.DRIVER_DOOR; run(90_000)
        assertEquals("a minute at the most", listOf(listOf(Part.TRUNK), emptyList()), cards)
        open -= Part.DRIVER_DOOR; drive(); park(); run(4_000); open += Part.DRIVER_DOOR; run(4_000); engine.dismiss(); run(20_000)
        assertEquals(listOf(listOf(Part.TRUNK), emptyList()), cards)
        open -= Part.DRIVER_DOOR; drive(); park(); run(4_000); open += Part.DRIVER_DOOR; run(4_000); doing = Doing.DRIVING; run(2_000)
        assertEquals(listOf(listOf(Part.TRUNK), emptyList()), cards)
        // a request without an answer says nothing: the card stands
        open -= Part.DRIVER_DOOR; drive(); park(); run(4_000); open += Part.DRIVER_DOOR; run(4_000); silent = true; run(10_000)
        assertEquals(listOf(listOf(Part.TRUNK)), cards)
    }

    /** The camera shows in R: the card goes with the gear, whenever the reader looks next. */
    @Test fun theCardGoesTheMomentAnotherGearIsIn() {
        val p = org.oceanlive.nova.link.Vehicle(org.oceanlive.nova.link.Gear.P, 0, true)
        assertTrue(OpenCard.mayStand(p, reversing = false)); assertFalse("R behind the Demo car's P", OpenCard.mayStand(p, reversing = true))
        for (g in org.oceanlive.nova.link.Gear.entries - org.oceanlive.nova.link.Gear.P) assertFalse("$g", OpenCard.mayStand(p.copy(gear = g), reversing = false))
        assertFalse("not read", OpenCard.mayStand(null, reversing = false))
        val hub = org.oceanlive.nova.Hub; val was = hub.state.value; val page = LiveCamera.page
        try {
            var away = 0; var under = 0
            LiveCamera.page = LivePage({ _, _ -> }) { }
            hub.setState(org.oceanlive.nova.link.NovaState(linkUp = true, vehicle = p))
            val job = OpenCard.whileItMay(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), camera = { under++ }) { away++ }
            assertEquals(0, under); LiveCamera.openBySignal(LiveCamera.View.LEFT); assertEquals("a side camera opens: the card makes room", 1, under); LiveCamera.leaveSignal()
            hub.setState(org.oceanlive.nova.link.NovaState(linkUp = true, vehicle = p.copy(speedCentiKmh = 1))); assertEquals(0, away)
            hub.setState(org.oceanlive.nova.link.NovaState(linkUp = true, vehicle = p.copy(gear = org.oceanlive.nova.link.Gear.R))); assertEquals("at once", 1, away)
            assertTrue(job.isCompleted); hub.setState(org.oceanlive.nova.link.NovaState(linkUp = true, vehicle = p)); assertEquals(1, away)
        } finally { hub.setState(was); LiveCamera.leaveSignal(); LiveCamera.page = page }
        // and it is asked right before the window goes up
        val show = java.io.File("src/main/java/org/oceanlive/nova/icc/OpenCard.kt").readText().substringAfter("fun show(").substringBefore("private fun detach")
        assertTrue(show.indexOf("!mayStand(") in 0 until show.indexOf("CampingWindows.add(")); assertTrue("whileItMay(" in show)
    }

    /** The car draws a side camera's picture above every app: the card stands wholly under it, not behind it. */
    @Test fun underTheSideCamerasPicture() {
        assertNull("in the middle else", OpenCard.top(camera = false)); assertTrue(OpenCard.top(camera = true)!! > CameraPlace.onScreen(rhd = false).bottom)
        val show = java.io.File("src/main/java/org/oceanlive/nova/icc/OpenCard.kt").readText().substringAfter("fun show(").substringBefore("private fun detach")
        assertTrue("stand((LiveCamera.open.value || SideCamera.open) && LiveCamera.upright(c))" in show); assertTrue("CampingWindows.moved(v)" in show)
    }

    /** A card that couldn't stand on the screen was read by nobody: it comes again at this stop. */
    @Test fun aCardNobodySawIsNotTold() {
        open += Part.REAR_LEFT; drive(); park(); run(4_000); open += Part.DRIVER_DOOR; run(2_000); assertEquals(listOf(listOf(Part.REAR_LEFT)), cards)
        engine.notSeen(); run(2_000); assertEquals(listOf(listOf(Part.REAR_LEFT), emptyList(), listOf(Part.REAR_LEFT)), cards)
        engine.dismiss(); run(20_000); assertEquals("OK is OK", 4, cards.size); engine.notSeen(); run(10_000); assertEquals(4, cards.size)
    }

    /** Somebody got in or out since the screen went dark (profile/Profiles.kt). */
    @Test fun remembersTheDriversDoor() {
        drive(); park(); run(4_000); assertFalse(engine.doorSince(0)); open += Part.DRIVER_DOOR; run(4_000)
        assertTrue(engine.doorSince(now - 10_000)); assertFalse(engine.doorSince(now + 1))
    }

    @Test fun howOftenItIsRead() {
        drive(); park(); run(60_000)
        assertEquals("every 2 s for the first minute", 30, reads); reads = 0
        run(9 * 60_000L); assertEquals("then every 5 s", 108, reads); reads = 0
        run(3_600_000L); assertEquals("then not any more", 0, reads)
        // the Car page in front: every 2 s in Park, 5 s on the road
        engine.pages = 1; run(20_000); assertEquals(10, reads); reads = 0
        doing = Doing.DRIVING; run(20_000); assertEquals(4, reads)
        engine.pages = 0; assertNull(engine.every(Doing.DRIVING))
        assertNull("not in Park for sure: no stop", OpenWatch.Engine(Seen(), { now }, { false }, { true }, { false }, {}, {}).let { it.every(Doing.DRIVING); it.every(Doing.PARKED) })
    }

    @Test fun oldReadingsGoAndWhatWasSeenIsKept() {
        engine.pages = 1; run(3_000)
        assertEquals("0", engine.raws.value[Part.DRIVER_DOOR]); engine.pages = 0
        now += OpenWatch.FRESH_MS + 1; engine.trim(); assertTrue(engine.raws.value.isEmpty())
        val fresh = OpenWatch.Engine(Seen(), { now }, { true }, { true }, { false }, { kept += it }, {})
        fresh.learn { says(it) }; open += Part.TRUNK; fresh.learn { says(it) }
        assertTrue(fresh.seen.value.both(Part.TRUNK)); assertFalse(fresh.seen.value.both(Part.REAR_LEFT_DOOR)); assertEquals(fresh.seen.value, kept.last())
        val n = kept.size; fresh.learn { says(it) }; assertEquals("written down only when there is something new", n, kept.size)
        // after a restart
        val next = OpenWatch.Engine(Seen(), { now }, { true }, { true }, { false }, {}, {}); next.recall(Seen.of(kept.last().text()))
        assertTrue(next.seen.value.both(Part.TRUNK))
    }
}
