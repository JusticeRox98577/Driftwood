package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.GatedWrites.Target
import org.oceanlive.nova.icc.SideCamera.By
import org.oceanlive.nova.icc.SideCamera.Side
import org.oceanlive.nova.link.Gear
import java.io.File

/** The side camera with the turn signal: every gate, both sides, its timing, and that what it opened is closed. */
class TurnCameraTest {
    private companion object {
        const val P = 1; const val N = 2; const val R = 3; const val D = 4
        const val VIEW = "SETI 557844372"
        val LEFT = TurnCamera.PROPS[0]; val RIGHT = TurnCamera.PROPS[1]; val HAZARD = TurnCamera.PROPS[2]; val OFFERS_L = TurnCamera.PROPS[5]; val OFFERS_R = TurnCamera.PROPS[6]
    }
    private lateinit var car: FakeCar
    private var side: Side? = null; private var hazards = false; private var lampsFrom = 0L
    private var screen = true; private var call = false; private var carOn = true; private var slept = 0L; private var bridge = true
    private var hand = false; private var page: Side? = null
    /** How long the car takes to send a view it is asked for; null: never. */
    private var takes: Long? = 400; private var askedAt = 0L; private var asked = 0
    private var reading = 0L
    private val said = ArrayList<String>(); private val logged = ArrayList<String>()
    /** SideCamera's own watch looks too, as in the car. */
    private var watches = false; private var watchedAt = 0L
    private lateinit var turns: TurnCamera.Turns

    private val io = object : TurnCamera.Turns.Io {
        override fun now() = car.clock
        override fun clock() = car.clock + slept
        override fun carOn() = this@TurnCameraTest.carOn
        override fun bridgeUp() = bridge
        override fun read() = GatedWrites.readWith(TurnCamera.PROPS).also { car.clock += reading }
        override fun onScreen() = screen
        override fun inCall() = call
        override fun byHand() = hand
        override fun pageUp() = page != null && !hand
        override fun ask(s: GatedWrites.Signal) = SideCamera.pressTurn(s)
        override fun mine() = SideCamera.by == By.SIGNAL
        override fun stuck() = SideCamera.stuck(By.SIGNAL)
        override fun show(side: Side) { page = side }
        override fun hide() { if (!hand) page = null }
        override fun close(why: String) = SideCamera.close(By.SIGNAL, why)
        override fun say(line: String, log: String) { said += line; logged += log }
    }

    @Before fun setUp() {
        car = FakeCar().install(); SideCamera.resetForTest(); turns = TurnCamera.Turns(io)
        for (p in TurnCamera.PROPS) car.values[p] = "0"
        car.values[OFFERS_L] = "1"; car.values[OFFERS_R] = "1"
        VhalBridge.gear = { null }; drive(D, 8.0)
        car.onSet = { n, v -> if (n.endsWith("ICC_VIEWREQ")) { asked = v.toInt(); askedAt = car.clock; if (asked == 0) sends(0) } }
    }
    /** A new car, with nothing left of the last one. */
    private fun again() { tearDown(); screen = true; call = false; hand = false; page = null; reading = 0; bridge = true; carOn = true; slept = 0; takes = 400; asked = 0; watches = false; setUp(); signal(null) }
    @After fun tearDown() { car.uninstall(); SideCamera.resetForTest() }

    private fun drive(sig: Int, kmh: Double) { car.values[GatedWrites.GEAR_SIG] = "$sig"; car.values[GatedWrites.SPEED] = "$kmh" }
    private fun sends(v: Int) { car.values[GatedWrites.VIEW_SHOWN] = if (v == 0) "0" else "1"; car.values[GatedWrites.VIEW_STATUS] = "$v" }
    private fun signal(s: Side?) { side = s; hazards = false; lampsFrom = car.clock }
    /** Lets [ms] go by: the lamps flash, 350 ms lit and 350 ms dark, and the car sends what it was asked for. */
    private fun run(ms: Long) {
        val until = car.clock + ms
        while (car.clock < until) {
            val lit = (car.clock - lampsFrom) % 700 < 350
            car.values[LEFT] = if (lit && (hazards || side == Side.LEFT)) "1" else "0"; car.values[RIGHT] = if (lit && (hazards || side == Side.RIGHT)) "1" else "0"
            if (asked != 0 && takes.let { it != null && car.clock - askedAt >= it }) sends(asked)
            if (watches && car.clock >= watchedAt) { SideCamera.look(); watchedAt = car.clock + SideCamera.pause() }
            val began = car.clock; val wait = turns.tick(); car.clock = maxOf(car.clock, minOf(began + wait, until))
        }
    }
    private fun ready() { run(6_000); assertTrue("nothing without a signal", car.sets.isEmpty()) }
    private val sets get() = car.sets.filter { it.startsWith(VIEW) }
    private fun opens() = sets.filter { !it.endsWith(" 0") }

    @Test fun signallingOpensThatSideAndTheEndClosesIt() {
        for (s in Side.entries) {
            car.sent.clear(); signal(null); run(6_000); signal(s); run(400)
            assertEquals("$s: asked for within half a second", listOf("$VIEW ${s.value}"), sets)
            run(800); assertEquals(s, page); assertEquals(By.SIGNAL, SideCamera.by)
            run(30_000); assertEquals("nothing more while it flashes", 1, sets.size); assertEquals(s, page)
            // the lamp's last flash ends 350 ms after the lamp came on; the view closes 2 s after it was last seen lit
            run(700 - (car.clock - lampsFrom) % 700); run(340); signal(null); val dark = car.clock
            run(1_500); assertEquals("not yet", 1, sets.size)
            while (sets.size == 1 && car.clock - dark < 5_000) run(100)
            assertTrue("${car.clock - dark}", car.clock - dark in 1_700..2_200); assertEquals("$VIEW 0", sets.last()); assertNull(page); assertFalse(SideCamera.open)
        }
    }

    /** The page comes when the car says that it sends the view, not before: nothing goes black for nothing. */
    @Test fun thePageComesWithThePicture() {
        ready(); takes = 1_000; signal(Side.LEFT); run(900); assertEquals(1, sets.size); assertNull(page); run(700); assertEquals(Side.LEFT, page)
    }

    /** Each gate alone keeps it shut, for either side. */
    @Test fun everyGate() {
        val gates = listOf<Pair<String, () -> Unit>>(
            "P" to { drive(P, 0.0) }, "N" to { drive(N, 5.0) }, "reverse" to { drive(R, 2.0) }, "gear 0" to { drive(0, 5.0) }, "gear 5" to { drive(5, 5.0) },
            "gear not valid" to { car.values[GatedWrites.GEAR_SIG_VLD] = "0" }, "gear not read" to { car.values.remove(GatedWrites.GEAR_SIG) },
            "only the head unit's gear" to { car.values.remove(GatedWrites.GEAR_SIG); car.values.remove(GatedWrites.GEAR_SIG_VLD); VhalBridge.gear = { Gear.D } },
            "14 km/h" to { drive(D, 14.0) }, "fast" to { drive(D, 60.0) }, "speed not valid" to { car.values[GatedWrites.SPEED_VLD] = "0" }, "speed not read" to { car.values.remove(GatedWrites.SPEED) },
            "hazard switch" to { car.values[HAZARD] = "1" }, "hazard switch not read" to { car.values.remove(HAZARD) }, "both lamps" to { hazards = true },
            "a view is up" to { sends(8) }, "the view not read" to { car.values.remove(GatedWrites.VIEW_STATUS) },
            "not offered" to { car.values[OFFERS_L] = "0"; car.values[OFFERS_R] = "0" }, "the offer not read" to { car.values.remove(OFFERS_L); car.values.remove(OFFERS_R) },
            "another app in front" to { screen = false }, "a phone call" to { call = true }, "opened by hand" to { hand = true; page = Side.LEFT },
            "Demo" to { VhalBridge.demo = { true } }, "reads too slowly" to { reading = 501 }, "no bridge" to { bridge = false },
            "the screen is off" to { carOn = false }, "not the owner's build" to { GatedWrites.ownerBuild = { false } },
        )
        for (s in Side.entries) for ((why, shut) in gates) {
            again(); ready(); signal(s); shut(); run(8_000)
            assertTrue("$why, $s: $sets", sets.isEmpty())
        }
        // the lamps can't be read: neither side
        for (lamp in listOf(LEFT, RIGHT)) {
            tearDown(); setUp(); val real = VhalBridge.transport; val line = "GETI ${VhalProps.byName.getValue(lamp).id}"
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == line) "ERR not available" else real.exchange(l) }
            signal(null); run(6_000); signal(Side.LEFT); run(5_000); signal(Side.RIGHT); run(5_000); assertTrue(lamp, sets.isEmpty())
        }
    }

    @Test fun everyForwardGear() { for (g in listOf(4, 6, 7)) { tearDown(); setUp(); signal(null); drive(g, 13.9); ready(); signal(Side.RIGHT); run(500); assertEquals("$g", 1, opens().size) } }

    /** Whatever stops holding closes it at the next look, and nothing opens it again by itself but the car getting slow again. */
    @Test fun everyGateClosesIt() {
        for ((why, shut) in listOf<Pair<String, () -> Unit>>(
            "P" to { drive(P, 0.0) }, "N" to { drive(N, 5.0) }, "gear not valid" to { car.values[GatedWrites.GEAR_SIG_VLD] = "2" }, "above 16" to { drive(D, 16.1) },
            "speed not read" to { car.values.remove(GatedWrites.SPEED) }, "the hazard switch not read" to { car.values.remove(HAZARD) }, "another app" to { screen = false },
            "a phone call" to { call = true }, "too slow a reading" to { reading = 600 }, "the bridge is gone" to { bridge = false }, "the screen is off" to { carOn = false },
        )) {
            again(); ready(); signal(Side.LEFT); run(1_500); assertEquals(why, Side.LEFT, page); shut(); run(600)
            assertEquals(why, listOf("$VIEW 2", "$VIEW 0"), sets); assertNull(why, page); run(4_000); assertEquals(why, 1, opens().size)
        }
    }

    @Test fun betweenFourteenAndSixteenItStaysButDoesntOpen() {
        ready(); signal(Side.LEFT); run(1_500); drive(D, 16.0); run(5_000); assertEquals("stays", 1, sets.size)
        drive(D, 16.1); run(300); assertEquals("$VIEW 0", sets.last())
        drive(D, 15.0); run(6_000); assertEquals("not again at 15", 1, opens().size)
        drive(D, 13.0); run(1_500); assertEquals("not before 2 s below 14", 1, opens().size); run(900); assertEquals("the same signal, slow again", 2, opens().size)
    }

    /** Reverse: the page goes at once and nothing at all is written, until the car is out of it. */
    @Test fun reverseWritesNothing() {
        for (shows in listOf(4, 0, 3)) {                         // whatever the car says about its camera meanwhile
            tearDown(); page = null; setUp(); signal(null)
            ready(); signal(Side.RIGHT); run(1_500); assertEquals(Side.RIGHT, page); car.sent.clear()
            drive(R, 1.0); asked = 0; sends(shows); run(200); assertNull(page); run(20_000); SideCamera.look()
            assertTrue("$shows", car.sets.isEmpty()); assertTrue("still owed", SideCamera.open)
            drive(D, 1.0); sends(0); SideCamera.look(); assertEquals(listOf("$VIEW 0"), car.sets); assertFalse(SideCamera.open)
        }
    }

    @Test fun hazardLightsEndASignalToo() {
        ready(); signal(Side.LEFT); run(1_500); hazards = true; run(2_600); assertEquals("$VIEW 0", sets.last()); run(20_000); assertEquals(1, opens().size)
        // the very first look falls into the moment they go on and sees one lamp alone: still no signal
        for (lamp in listOf(LEFT, RIGHT)) {
            tearDown(); setUp(); signal(null); ready(); val real = VhalBridge.transport; var n = 0
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == "GETI ${VhalProps.byName.getValue(lamp).id}" && ++n == 1) "OK 0" else real.exchange(l) }
            signal(null); hazards = true; run(20_000); assertTrue("$sets", sets.isEmpty())
        }
    }

    @Test fun theOtherSideClosesFirstAndWaits() {
        ready(); signal(Side.LEFT); run(3_000); signal(Side.RIGHT); val t = car.clock; run(400); assertEquals(listOf("$VIEW 2", "$VIEW 0"), sets)
        run(1_500); assertEquals(1, opens().size); run(1_000); assertEquals(listOf("$VIEW 2", "$VIEW 0", "$VIEW 3"), sets); assertTrue(car.clock - t <= 3_000)
    }

    /** Closed by hand: not again with this signal, but with the next one. */
    @Test fun closedByHandStaysClosedUntilTheNextSignal() {
        ready(); signal(Side.LEFT); run(1_500); page = null; run(200); assertEquals(listOf("$VIEW 2", "$VIEW 0"), sets)
        run(60_000); assertEquals(1, opens().size)
        signal(null); run(2_000); signal(Side.LEFT); run(1_000); assertEquals("the next one", 2, opens().size)
    }

    /** The same, whatever goes wrong while that signal is still on: a missed look, a missing reading, a long gap, too fast. */
    @Test fun closedByHandStaysClosedThroughAHiccup() {
        fun later(what: String) { run(12_000); assertEquals("$what: the same signal", 1, opens().size); signal(null); run(2_500); signal(Side.LEFT); run(6_000); assertEquals("$what: the next one", 2, opens().size) }
        for ((why, hiccup) in listOf<Pair<String, () -> Unit>>(
            "the bridge for a moment" to { bridge = false; run(3_500); bridge = true }, "a reading" to { car.values.remove(GatedWrites.SPEED); run(400); drive(D, 5.0) },
            "the lamps" to { val was = car.values.remove(OFFERS_L); run(200); car.values[OFFERS_L] = was!! }, "a long gap" to { car.clock += 9_000 }, "faster for a while" to { drive(D, 40.0); run(20_000); drive(D, 5.0) },
            "the hazard lights" to { hazards = true; run(3_000); hazards = false }, "another app" to { screen = false; run(9_000); screen = true },
        )) {
            again(); ready(); signal(Side.LEFT); run(1_500); page = null; run(3_000); hiccup(); later(why)
            // and in the very look that sees the page gone
            again(); ready(); signal(Side.LEFT); run(1_500); page = null; hiccup(); run(300); assertEquals(why, "$VIEW 0", sets.last()); later("at once, $why")
        }
        // one the car didn't send isn't asked for again either
        again(); ready(); takes = null; signal(Side.LEFT); run(3_000); bridge = false; run(3_500); bridge = true; takes = 400; run(12_000); assertEquals(1, opens().size)
        // the other side is another signal
        again(); ready(); signal(Side.LEFT); run(1_500); page = null; run(3_000); signal(Side.RIGHT); run(600); assertEquals("$VIEW 3", sets.last())
    }

    /** A tap on a camera makes the page the driver's: the signal neither closes it nor opens anything while it is open, nor with the signal it had. */
    @Test fun theDriversOwnPageIsLeftAlone() {
        ready(); signal(Side.LEFT); run(1_500); hand = true; run(200); assertEquals("a moment for the page's own thread", 1, sets.size)
        SideCamera.takeOver(); run(500); signal(null); run(10_000); assertEquals("not the signal's any more", 1, sets.size); assertEquals(By.PAGE, SideCamera.by)
        signal(Side.RIGHT); run(5_000); assertEquals(1, sets.size)
        SideCamera.close(By.PAGE, "t"); hand = false; page = null; run(10_000); assertEquals("signalled while it was open", 1, opens().size)
        signal(null); run(2_000); signal(Side.RIGHT); run(500); assertEquals(2, opens().size)
        // the page never took it over: the view isn't left behind
        tearDown(); hand = false; page = null; setUp(); signal(null); ready(); signal(Side.LEFT); run(1_500); hand = true; run(2_600); assertEquals("$VIEW 0", sets.last())
    }

    /** The car doesn't send it: closed after 1.5 s, not again with this signal, and after three of them not before the car was parked or the switch turned off and on. */
    @Test fun aCarThatDoesntSendIt() {
        ready(); takes = null
        repeat(3) { i -> signal(Side.LEFT); run(1_500); assertEquals(i + 1, opens().size); run(800); assertEquals("$VIEW 0", sets.last()); run(10_000); assertEquals("once a signal", i + 1, opens().size); signal(null); run(9_000) }
        assertNull(page)
        fun stopped() { val n = opens().size; repeat(3) { signal(Side.RIGHT); run(4_000); signal(null); run(4_000) }; assertEquals("no more", n, opens().size); assertTrue(said.last(), "Turn this off and on" in said.last()) }
        fun works(why: String) { val n = opens().size; takes = 400; run(6_000); signal(Side.LEFT); run(1_500); assertEquals(why, n + 1, opens().size); assertEquals(Side.LEFT, page); signal(null); run(4_000) }
        fun fails() { takes = null; repeat(3) { signal(Side.LEFT); run(4_000); signal(null); run(6_000) }; stopped() }
        stopped(); carOn = false; run(1_500); carOn = true; works("the screens were off")
        fails(); slept += 8 * 3_600_000L; works("the head unit slept")
        fails(); turns.again(); works("switched off and on")
    }

    /** A three-point turn with the signal on: closed once out of reverse, and only two seconds later the next request. */
    @Test fun outOfReverseWithTheSignalStillOn() {
        watches = true; ready(); signal(Side.LEFT); run(1_500); val when0 = ArrayList<Pair<Long, String>>(); val took = car.onSet; car.onSet = { n, v -> when0 += car.clock to v; took(n, v) }
        drive(R, 2.0); asked = 0; sends(4); run(8_000); assertTrue(when0.isEmpty()); drive(D, 2.0); sends(0); run(6_000)
        assertEquals(listOf("0", "2"), when0.map { it.second }); assertTrue("$when0", when0[1].first - when0[0].first in SideCamera.PAUSE_MS..SideCamera.PAUSE_MS + 700); assertEquals(Side.LEFT, page)
    }

    /** The end that doesn't get through, or changes nothing, is said in Settings until the picture is gone. */
    @Test fun aPictureThatStaysIsSaid() {
        watches = true; ready(); signal(Side.LEFT); run(1_500); val took = car.onSet; car.onSet = { n, v -> if (v != "0") took(n, v) }
        signal(null); run(6_000); assertEquals("left: closed, but the car still shows it", said.last()); assertEquals("one more 0, no third", 2, sets.count { it.endsWith(" 0") })
        asked = 0; sends(0); run(3_000); assertEquals("left: closed", said.last())
        car.onSet = took; signal(Side.LEFT); run(1_500); assertEquals("left: opened", said.last())
        // the bridge dies with the view open
        val real = VhalBridge.transport; bridge = false; VhalBridge.transport = VhalBridge.Transport { throw java.io.IOException("gone") }
        run(1_000); assertNull(page); assertEquals("left: ended, the car data bridge doesn't answer", said.last()); run(9_000); assertEquals("left: not closed yet, Driftwood can't reach the car", said.last())
        car.sent.clear(); bridge = true; VhalBridge.transport = real; car.clock += VhalBridge.PROBE_DOWN_TTL_MS; run(4_000); assertEquals(listOf("$VIEW 0"), sets); assertEquals("left: closed", said.last())
    }

    /** Settings gets plain words; the numbers are for the Drive log. */
    @Test fun theWords() {
        for ((change, end) in listOf<Pair<() -> Unit, Pair<String, String>>>(
            { drive(D, 20.0) } to ("faster than 16 km/h (10 mph)" to "faster"), { drive(P, 0.0) } to ("the car isn't in a forward gear" to "only in a forward gear"),
            { car.values.remove(GatedWrites.SPEED); Unit } to ("the car didn't say everything Driftwood needs" to "(speed)"), { asked = 0; sends(8) } to ("the car shows another camera" to "view 8"),
            { asked = 0; sends(0) } to ("the car closed it" to "view 0"), { page = null } to ("you closed it" to "you closed it"), { drive(R, 0.0) } to ("the car is in reverse" to "reverse"),
        )) { again(); ready(); signal(Side.LEFT); run(1_500); said.clear(); logged.clear(); change(); run(250); assertEquals("left: closed, ${end.first}", said.first()); assertTrue(logged.first(), end.second in logged.first()) }
        again(); ready(); sends(8); signal(Side.RIGHT); run(600); assertEquals("right: not opened, the car shows another camera", said.last()); assertTrue("view 8" in logged.last())
        for (l in said) assertTrue(l, listOf("VHAL", "ICC", "its rule", "refused", "view ").none { it in l })
    }

    /** The car closes it, or shows a view of its own: let go of, and nothing of the car's is closed. */
    @Test fun theCarsOwnViewIsLeftAlone() {
        ready(); signal(Side.LEFT); run(1_500); car.sent.clear(); asked = 0; sends(8); run(300); assertNull(page); run(20_000); SideCamera.look()
        assertTrue("$sets", car.sets.isEmpty())
        sends(0); SideCamera.look(); assertEquals("its own request ends once that is over", listOf("$VIEW 0"), car.sets); run(20_000); assertEquals(1, car.sets.size)
    }

    @Test fun notMoreThanSixTimesAMinute() {
        ready(); val began = car.clock
        while (car.clock - began < 50_000) { signal(Side.LEFT); run(600); signal(null); run(3_800) }
        assertEquals(6, opens().size)
        run(60_000); signal(Side.LEFT); run(600); assertEquals(7, opens().size)
    }

    /** Nothing before every reading was there for five seconds, also after a gap; and a signal that was on before counts then. */
    @Test fun waitsForGoodReadings() {
        signal(Side.LEFT); run(4_800); assertTrue(sets.isEmpty()); run(900); assertEquals(1, opens().size)
        car.values.remove(GatedWrites.SPEED); run(400); drive(D, 5.0); run(4_600); assertEquals(1, opens().size); run(900); assertEquals(2, opens().size)
        signal(null); run(3_000); car.clock += 60_000; signal(Side.LEFT); run(4_500); assertEquals("it slept", 2, opens().size)
    }

    /** Looks often only where a signal could open something. */
    @Test fun looksSeldomElsewhere() {
        assertEquals(TurnRule.LOOK_MS, turns.tick())
        for ((why, change) in listOf<Pair<String, () -> Unit>>("fast" to { drive(D, 50.0) }, "P" to { drive(P, 0.0) }, "R" to { drive(R, 0.0) }, "another app" to { drive(D, 5.0); screen = false })) { change(); assertEquals(why, TurnRule.IDLE_MS, turns.tick()) }
        bridge = false; assertEquals(TurnRule.NO_BRIDGE_MS, turns.tick())
        assertTrue("one batch", TurnCamera.PROPS.size + 6 <= VhalBridge.MAX_BATCH); for (p in TurnCamera.PROPS) assertNotNull(p, VhalProps.byName[p])
    }

    /** Driftwood ends with the view open: the next one closes it. Switched off: at once. */
    @Test fun aRestartAndTheSwitch() {
        var record: String? = null
        SideCamera.save = { record = it; true }
        ready(); signal(Side.RIGHT); run(1_500); assertEquals("3s", record)
        SideCamera.resetForTest(); car.sent.clear(); SideCamera.save = { record = it; true }; SideCamera.restore(record)
        turns = TurnCamera.Turns(io); run(8_000); assertTrue("never over one that is still to be closed", opens().isEmpty())
        SideCamera.look(); assertEquals(listOf("$VIEW 0"), car.sets); assertNull(record)
        signal(null); run(6_000); car.sent.clear(); signal(Side.LEFT); run(1_500); turns.stop("switched off"); assertEquals(listOf("$VIEW 2", "$VIEW 0"), sets); assertNull(page)
    }

    // ---- the gated writer ----

    /** With a signal only its own side's view goes out, only while it counts; without one nothing changes. */
    @Test fun theWritersOwnRule() {
        val now = car.clock; val r = GatedWrites.read()
        fun check(t: Target, v: Int, s: GatedWrites.Signal?, with: GatedWrites.Readings = r, locked: String? = null) =
            GatedWrites.check(t, v, with, null, "locked", null, now, null, signal = s, turnLocked = locked)
        val s = GatedWrites.signal(Side.LEFT, now)
        assertNull(check(Target.VIEW_REQ, 2, s)); assertNotNull("the other side", check(Target.VIEW_REQ, 3, s)); assertNotNull("no signal, no tap", check(Target.VIEW_REQ, 2, null))
        assertNull(check(Target.VIEW_REQ, 2, GatedWrites.signal(Side.LEFT, now - GatedWrites.SIGNAL_TTL_MS)))
        for (at in listOf(now - GatedWrites.SIGNAL_TTL_MS - 1, now + 1)) assertNotNull("$at", check(Target.VIEW_REQ, 2, GatedWrites.signal(Side.LEFT, at)))
        assertNotNull("another build", check(Target.VIEW_REQ, 2, s, locked = "only in the owner's build"))
        for (t in Target.entries) if (t != Target.VIEW_REQ) for (v in t.values.take(20)) if (v !in t.releases) assertNotNull("$t=$v", check(t, v, s))
        for (bad in listOf(r.copy(gearSig = R), r.copy(gearSig = P), r.copy(gearSig = N), r.copy(gearSigValid = null), r.copy(gearSig = null, headUnitGear = Gear.D), r.copy(speedKmh = 14.0), r.copy(speedKmh = null), r.copy(speedValid = 0), r.copy(demo = true)))
            assertNotNull("$bad", check(Target.VIEW_REQ, 2, s, bad))
        // a car whose update flag idles at something else: it is being driven, so nothing is installed
        assertNull(check(Target.VIEW_REQ, 2, s, r.copy(flashFlag = 1)))
    }

    /** One switch, off by default, and only in the owner's build until it was seen to work. */
    @Test fun onlyTheOwnersAndOffAtFirst() {
        assertFalse(TurnCamera.CONFIRMED); assertEquals(OwnerPreview.untriedCommands, TurnCamera.offeredHere)
        val src = File("src/main/java/org/oceanlive/nova")
        val code = File(src, "icc/TurnCamera.kt").readText()
        assertTrue("getBoolean(KEY, false)" in code); assertTrue("offeredHere && runCatching" in code)
        // proof of a signal is made there and nowhere else
        for (f in src.walkTopDown().filter { it.extension == "kt" && it.name != "GatedWrites.kt" }) assertEquals(f.name, f.name == "TurnCamera.kt", "GatedWrites.signal(" in f.readText())
        assertTrue("if (TurnCamera.CONFIRMED || ownerBuild()) null" in File(src, "icc/GatedWrites.kt").readText())
        assertFalse(org.oceanlive.nova.ui.SettingsSections.shown(TurnCamera.TITLE, hardware = false, icc = false, platformTabs = emptyList()))
        assertEquals(TurnCamera.offeredHere, org.oceanlive.nova.ui.SettingsSections.shown(TurnCamera.TITLE, hardware = false, icc = true, platformTabs = emptyList()))
    }
}
