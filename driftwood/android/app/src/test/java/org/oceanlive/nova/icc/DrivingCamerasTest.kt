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
import org.oceanlive.nova.icc.SideCamera.By
import org.oceanlive.nova.icc.SideCamera.Side
import org.oceanlive.nova.icc.Watched.Rule
import java.io.File

/** "Side cameras while driving": the limit it lifts and for whom, what closes a view at speed, and that nothing changes without it. */
class DrivingCamerasTest {
    private companion object {
        const val P = 1; const val N = 2; const val R = 3; const val D = 4
        const val VIEW = "SETI 557844372"
        val LEFT = TurnCamera.PROPS[0]; val RIGHT = TurnCamera.PROPS[1]
        val GUARD = Watched.GUARD; val SAME = GUARD.filter { it.rule == Rule.SAME }; val QUIET = GUARD.filter { it.rule == Rule.QUIET }
    }

    // ---- one view, without a car ----

    private val usual: Map<Watched, Int> = Watched.entries.associateWith { if (it.rule == Rule.QUIET) 0 else 2 }
    private fun guard(kmh: Double = 50.0, by: By = By.SIGNAL, before: Map<Watched, Int> = usual) = DriveGuard(Side.LEFT, by, before, 0, kmh)
    /** Looks every 400 ms until [ms]; the first end, with its moment. */
    private fun DriveGuard.run(ms: Long, from: Long = 400, kmh: (Long) -> Double? = { 50.0 }, view: (Long) -> Int? = { 2 }, now: (Long) -> Map<Watched, Int> = { usual }): Pair<Long, DriveGuard.End>? {
        for (t in from..ms step 400) look(t, kmh(t), now(t), view(t))?.let { return t to it }
        return null
    }

    /** Whatever changes, whatever its number: closed at that very look, and shut until Park. */
    @Test fun anyChangeAtSpeedShutsIt() {
        for (w in SAME) for (to in if (w == Watched.BLIND_SPOT) listOf(0, 4, 7) else listOf(0, 1, 3)) {
            val (t, end) = guard().run(10_000) { if (it >= 2_000) usual + (w to to) else usual }!!
            assertEquals("$w", 2_000L, t); assertTrue("$w", end.shuts); assertEquals(w.about!!.words, end.line)
            assertTrue(end.page!!, w.about!!.words in end.page!! && "in Park" in end.page!! && "km/h" in end.page!! && "mph" in end.page!!); assertTrue(end.log, "${w.log} 2 to $to" in end.log)
        }
        for (w in Watched.NOTED) assertNull("$w is only written down", guard().run(10_000) { usual + (w to 7) })
        assertNull("nothing changed", guard().run(14_000))
    }

    /** Standby, available and active: the blind spot warning goes between them all the time. Off and an error are not that. */
    @Test fun theBlindSpotWarningAtWork() {
        val w = Watched.BLIND_SPOT
        for (was in 0..4) for (to in 1..3) assertNull("$was to $to", guard(before = usual + (w to was)).run(10_000) { usual + (w to if (it >= 2_000) to else was) })
        for (was in 1..3) for (to in listOf(0, 4)) assertTrue("$was to $to", guard(before = usual + (w to was)).run(10_000) { usual + (w to if (it >= 2_000) to else was) }!!.second.shuts)
        assertNull("off all along", guard(before = usual + (w to 0)).run(10_000) { usual + (w to 0) })
        val g = guard(); g.look(400, 50.0, usual + (w to 3), 2); assertTrue(g.different.isEmpty()); g.look(800, 50.0, usual + (w to 4), 2); assertEquals(mapOf(w to 2), g.different)
        for (o in SAME - w) assertFalse("$o", o.asBefore(2, 1))
    }

    @Test fun aWarningShutsItToo() {
        for (w in QUIET) for (n in listOf(1, 5)) { val (t, end) = guard().run(10_000) { if (it >= 1_200) usual + (w to n) else usual }!!; assertEquals(1_200L, t); assertTrue("$w", end.shuts); assertTrue(end.log, "${w.log} $n" in end.log); assertNull("nothing to read now", end.page) }
        // it was on before already, and is still
        assertTrue(guard(before = usual + (Watched.BRAKING_WARNS to 1)).run(1_000) { usual + (Watched.BRAKING_WARNS to 1) }!!.second.shuts)
    }

    /** One missed answer is nothing, the second in a row closes; it isn't the car's fault, so the switch stays. */
    @Test fun aReadingThatIsMissing() {
        for (w in GUARD) {
            assertNull("$w once", guard().run(8_000) { if (it == 2_000L) usual - w else usual })
            val (t, end) = guard().run(8_000) { if (it >= 2_000) usual - w else usual }!!
            assertEquals("$w", 2_400L, t); assertFalse(end.shuts)
        }
        assertEquals("nothing at all", 800L, guard().run(8_000) { emptyMap() }!!.first)
        // one the car never said isn't waited for; the emergency braking and something about faults have to be there
        assertNull(guard(before = usual - Watched.CRUISE).run(8_000) { usual - Watched.CRUISE })
        for (none in listOf(listOf(Watched.BRAKING), listOf(Watched.BRAKING_WARNS), listOf(Watched.LIMITED, Watched.FAULT, Watched.FAULT_LAMP), GUARD)) {
            assertFalse(Watched.enough(usual - none.toSet())); assertEquals("$none", 400L, guard(before = usual - none.toSet()).run(8_000) { usual - none.toSet() }!!.first)
        }
    }

    /** Up to 16 km/h a view is what it always was; what it was before counts again as soon as the car is faster. */
    @Test fun atParkingSpeedItOnlyTakesNotes() {
        for (kmh in listOf(0.0, 13.0, 16.0)) {
            val g = guard(minOf(kmh, 13.0)); assertNull("$kmh", g.run(120_000, kmh = { kmh }, view = { if (it > 60_000) 0 else 2 }) { if (it > 9_000) usual + (Watched.BRAKING to 1) + (Watched.TAKE_OVER to 1) else usual })
            assertTrue("written down all the same", "emergency braking 2 to 1" in g.note(120_000, "t"))
        }
        // it drives off with the view up and something switched over: closed, without a word when nobody tapped it, but the switch stays
        for (by in By.entries) {
            val g = guard(5.0, by); val (t, end) = g.run(20_000, kmh = { if (it >= 4_000) 17.0 else 9.0 }) { if (it >= 2_000) usual + (Watched.BRAKING to 1) else usual }!!
            assertEquals(4_000L, t); assertFalse(end.shuts); assertEquals("$by", by == By.PAGE, end.page != null); assertEquals(mapOf(Watched.BRAKING to 2), g.different)
        }
        assertNull("nothing had: it stays", guard(5.0).run(10_000, kmh = { if (it >= 4_000) 40.0 else 9.0 }))
        assertTrue("after that a change is a change", guard(5.0).run(20_000, kmh = { if (it >= 4_000) 17.0 else 9.0 }) { if (it >= 6_000) usual + (Watched.BRAKING to 1) else usual }!!.second.shuts)
        assertTrue("a warning as it drives off", guard(5.0).run(20_000, kmh = { 17.0 }) { usual + (Watched.BRAKING_WARNS to 1) }!!.second.shuts)
        assertTrue("backwards readings count too", guard(5.0).run(2_000, kmh = { -30.0 }) { usual + (Watched.TAKE_OVER to 1) }!!.second.shuts)
    }

    /** A warning light that wasn't so in Park: no view stays up with it at speed, also when it was so before the view already. */
    @Test fun whatItWasInParkCounts() {
        assertEquals(5, Watched.FAULTS.size); assertTrue(Watched.FAULTS.all { it.rule == Rule.SAME })
        for (w in Watched.FAULTS) for (by in By.entries) {
            val now = usual + (w to 1); val g = DriveGuard(Side.LEFT, by, now, 0, 8.0, parked = usual.filterKeys { it in Watched.FAULTS })
            val (t, end) = g.run(20_000, kmh = { if (it >= 4_000) 30.0 else 9.0 }) { now }!!
            assertEquals("$w", 4_000L, t); assertFalse(end.shuts); assertTrue(end.line, "since you turned on Side cameras while driving" in end.line && w.about!!.words in end.line); assertTrue("not the view's doing", g.different.isEmpty())
        }
    }

    @Test fun neverLongerThanItsTime() {
        for ((by, most) in listOf(By.SIGNAL to 15_000L, By.PAGE to 30_000L)) {
            val (t, end) = guard(by = by).run(60_000)!!; assertTrue("$by $t", t in most - 1_000..most); assertFalse(end.shuts); assertEquals("the page says it to whoever opened it", by == By.PAGE, end.page != null)
        }
        // the time counts from when it got fast, and starts over only below 14
        assertTrue(guard(5.0).run(60_000, kmh = { if (it >= 20_000) 30.0 else 10.0 })!!.first in 34_000..35_000)
        assertTrue("16 now and then is still fast", guard().run(60_000, kmh = { if (it % 800 == 0L) 15.0 else 20.0 })!!.first <= 15_000)
        assertNull("slow again", guard().run(25_000, kmh = { if (it in 10_000..14_000) 13.0 else 20.0 }))
        // a tap made it the driver's
        val g = guard(); g.run(10_000); g.by = By.PAGE; assertTrue(g.run(60_000, from = 10_400)!!.first in 29_000..30_000)
    }

    /** The car's own no: how fast it was is said and written down. */
    @Test fun theCarClosesItByItself() {
        val g = guard(); val (t, end) = g.run(9_000, kmh = { 43.0 }, view = { if (it >= 3_000) 0 else 2 })!!
        assertEquals(3_200L, t); assertEquals("the car closed it at 43 km/h (27 mph)", end.line); assertEquals("The car closed its camera at 43 km/h (27 mph).", end.page); assertFalse(end.shuts)
        assertEquals("not on its way yet", null, guard().run(9_000, view = { 0 }))
        val late = guard(by = By.PAGE).run(9_000, view = { 0 })!!; assertEquals(4_000L, late.first); assertEquals("The car didn't send this camera at 50 km/h (31 mph).", late.second.page)
        assertNull("not read is no answer", guard(by = By.PAGE).run(9_000, view = { null }))
    }

    @Test fun theNoteForTheDriveLog() {
        val g = guard(47.6); g.run(4_000, kmh = { 60.0 }) { if (it >= 2_000) usual + (Watched.LANE to 0) else usual }; g.look(4_400, 55.2, usual, 2)
        val n = g.note(4_600, "the signal ended")
        assertEquals("left, signal: opened at 48 km/h (30 mph), closed at 55 km/h (34 mph), up to 60 km/h (37 mph) after 4.6 s, the signal ended; changed: lane keeping 2 to 0 (2.0 s, 60 km/h (37 mph)); lane keeping 0 to 2 (4.4 s, 55 km/h (34 mph))", n)
        assertTrue("none of ${Watched.entries.size} readings changed" in guard().note(1_000, "t")); assertTrue("by hand" in guard(by = By.PAGE).note(1_000, "t"))
        val long = guard(); for (i in 0..99) long.look(400L * i, 10.0, usual + (Watched.TEXT to i), 2); assertTrue("not endless", long.note(1, "t").let { it.endsWith("and more") && it.length < 900 })
        val q = QuietDrive(); assertNull(q.line()); q.add(20.0, usual); q.add(80.0, usual + (Watched.BRAKING to 3)); q.line()!!.let { assertTrue(it, "20 km/h (12 mph) to 80 km/h (50 mph), 2 looks: emergency braking was 2 and 3; always " in it) }; assertNull("and starts over", q.line())
    }

    // ---- the limit ----

    private fun readings(sig: Int? = D, kmh: Double? = 60.0, valid: Int? = 1, fast: Boolean = true) = GatedWrites.Readings(0, sig, valid, kmh, 1, null, false, fast = fast)

    /** Only with the switch, only in a forward gear the car itself says; the limit of everyone else is untouched. */
    @Test fun whatItLifts() {
        for (kmh in listOf(0.0, 13.9, 14.0, 15.0, 16.0, 16.1, 60.0, 200.0)) for (opening in listOf(true, false)) for (g in GatedWrites.FORWARD) {
            assertNull("$kmh", GatedWrites.liveReason(readings(g, kmh), opening)); assertNull("$kmh", GatedWrites.turnReason(readings(g, kmh), opening))
            val limit = if (opening) kmh >= 14.0 else kmh > 16.0
            assertEquals("$kmh as ever", GatedWrites.LIVE_TOO_FAST.takeIf { limit }, GatedWrites.liveReason(readings(g, kmh, fast = false), opening))
            assertEquals("$kmh as ever", GatedWrites.LIVE_TOO_FAST.takeIf { limit }, GatedWrites.turnReason(readings(g, kmh, fast = false), opening))
        }
        for (opening in listOf(true, false)) {
            assertEquals(GatedWrites.LIVE_REVERSE, GatedWrites.liveReason(readings(R), opening)); assertEquals(GatedWrites.LIVE_REVERSE, GatedWrites.turnReason(readings(R), opening))
            for (bad in listOf(readings(N), readings(valid = 0), readings(null, valid = null), readings(5), readings(kmh = null), readings(kmh = Double.NaN))) { assertNotNull("$bad", GatedWrites.liveReason(bad, opening)); assertNotNull("$bad", GatedWrites.turnReason(bad, opening)) }
            assertEquals("only the head unit says D", GatedWrites.LIVE_TOO_FAST, GatedWrites.liveReason(GatedWrites.Readings(0, null, null, 60.0, 1, org.oceanlive.nova.link.Gear.D, false, fast = true), opening))
        }
        assertEquals(14.0, GatedWrites.LIVE_OPEN_KMH, 0.0); assertEquals(16.0, SideCamera.CLOSE_KMH, 0.0)
    }

    /** What is read is only ever read. */
    @Test fun readOnly() {
        assertEquals(VhalBridge.MAX_BATCH, GUARD.size); assertTrue(Watched.NOTED.size + 6 <= VhalBridge.MAX_BATCH)
        for (w in Watched.entries) { val p = VhalProps.byName.getValue(w.prop); assertTrue(w.prop, p.id in VhalProps.READ_ONLY_IDS); assertFalse(w.prop, VhalBridge.WriteRules.writable(p)); assertNull(w.prop, GatedWrites.Target.byId(p.id)); assertEquals(w.rule != Rule.NOTED, w.about != null) }
        val src = File("src/main/java/org/oceanlive/nova/icc")
        for (f in listOf("DrivingCameras.kt", "DriveGuard.kt")) for (bad in listOf("sendGated", "cameraLive", "cameraTurn", "cameraAutoClose", "writeProp", "SETI")) assertFalse("$f: $bad", bad in File(src, f).readText())
        // a view is asked for from one place, behind [DrivingCameras.ready]
        for (f in src.walkTopDown().filter { it.extension == "kt" && it.name != "GatedWrites.kt" }) for (ask in listOf("GatedWrites.cameraLive(", "GatedWrites.cameraTurn(")) assertEquals("${f.name}: $ask", f.name == "SideCamera.kt", ask in f.readText())
        assertTrue(File(src, "SideCamera.kt").readText().substringAfter("private fun ask(").let { it.indexOf("DrivingCameras.ready(") in 1 until it.indexOf("write()") })
        // the limit is lifted in one place
        for (f in src.walkTopDown().filter { it.extension == "kt" && it.name != "GatedWrites.kt" }) assertFalse(f.name, "speedKmh!!) >= GatedWrites.LIVE_OPEN_KMH" in f.readText())
        assertEquals(1, Regex("""!\(r\.fast && """).findAll(File(src, "GatedWrites.kt").readText()).count())
    }

    // ---- in a car ----

    private lateinit var car: FakeCar
    private val log = ArrayList<String>()
    private var side: Side? = null; private var lampsFrom = 0L
    /** The page is Driftwood's own ([LiveCamera]), with its timers on the car's clock; [words]: each thing it said. */
    private val page: Side? get() = LiveCamera.state.value.view?.side?.takeIf { LiveCamera.bySignal }
    private val words = ArrayList<String>(); private val timers = ArrayList<Pair<Long, () -> Unit>>(); private val was = LiveCamera.page
    private var takes: Long? = 400; private var asked = 0; private var askedAt = 0L
    /** The car goes on sending its view, whatever 0 it is sent. */
    private var deaf = false
    private val said = ArrayList<String>()
    private lateinit var turns: TurnCamera.Turns
    private var watchedAt = 0L

    private val io = object : TurnCamera.Turns.Io {
        override fun now() = car.clock
        override fun clock() = car.clock
        override fun carOn() = true
        override fun bridgeUp() = true
        override fun read() = GatedWrites.readWith(TurnCamera.PROPS)
        override fun onScreen() = true
        override fun inCall() = false
        override fun byHand() = LiveCamera.byHand
        override fun pageUp() = LiveCamera.bySignal
        override fun ask(s: GatedWrites.Signal) = SideCamera.pressTurn(s)
        override fun mine() = SideCamera.by == By.SIGNAL
        override fun stuck() = SideCamera.stuck(By.SIGNAL)
        override fun show(side: Side) = LiveCamera.openBySignal(LiveCamera.View.of(side))
        override fun hide() = LiveCamera.leaveSignal()
        override fun says(words: String) = LiveCamera.leaveSignal(words)
        override fun close(why: String) = SideCamera.close(By.SIGNAL, why)
        override fun ended() = DrivingCameras.ended
        override fun quiet(r: GatedWrites.Readings, signals: Boolean) = DrivingCameras.quiet(r, signals)
        override fun say(line: String, log: String) { said += line }
    }

    @Before fun setUp() {
        car = FakeCar().install(); SideCamera.resetForTest(); DrivingCameras.resetForTest(on = true); turns = TurnCamera.Turns(io)
        GatedWrites.sink = { log += it }; log.clear(); said.clear(); words.clear(); side = null; takes = 400; asked = 0; watchedAt = 0; deaf = false; timers.clear()
        LiveCamera.page = LivePage({ ms, then -> timers += car.clock + ms to then }) { LiveCamera.leave() }; LiveCamera.page.on(this); SideCamera.onLeft = LiveCamera::left; SideCamera.onGone = LiveCamera::gone
        for (p in TurnCamera.PROPS) car.values[p] = "0"
        for ((w, v) in usual) car.values[w.prop] = "$v"
        VhalBridge.gear = { null }; drive(D, 52.0)
        car.onSet = { n, v -> if (n.endsWith("ICC_VIEWREQ")) { asked = v.toInt(); askedAt = car.clock; if (asked == 0 && !deaf) sends(0) } }
    }
    @After fun tearDown() { car.uninstall(); SideCamera.resetForTest(); LiveCamera.leave(); LiveCamera.page = was }

    private fun drive(sig: Int, kmh: Double) { car.values[GatedWrites.GEAR_SIG] = "$sig"; car.values[GatedWrites.SPEED] = "$kmh" }
    private fun sends(v: Int) { car.values[GatedWrites.VIEW_SHOWN] = if (v == 0) "0" else "1"; car.values[GatedWrites.VIEW_STATUS] = "$v" }
    private fun signal(s: Side?) { side = s; lampsFrom = car.clock }
    /** Lets [ms] go by, with the turn signal's thread ([signals]) and SideCamera's own watch, each at its own pace. */
    private fun run(ms: Long, signals: Boolean = true) {
        val until = car.clock + ms; var tickAt = 0L
        while (car.clock < until) {
            val lit = (car.clock - lampsFrom) % 700 < 350
            car.values[LEFT] = if (lit && side == Side.LEFT) "1" else "0"; car.values[RIGHT] = if (lit && side == Side.RIGHT) "1" else "0"
            if (asked != 0 && takes.let { it != null && car.clock - askedAt >= it }) sends(asked)
            if (car.clock >= watchedAt) { SideCamera.look(); watchedAt = car.clock + SideCamera.pause() }
            if (signals && car.clock >= tickAt) tickAt = car.clock + turns.tick()
            timers.filter { it.first <= car.clock }.also { timers -= it.toSet() }.forEach { it.second() }
            LiveCamera.state.value.let { if (it.passing && it.note != null && it.note != words.lastOrNull()) words += it.note!! }
            car.clock += 10
        }
    }
    private val sets get() = car.sets.filter { it.startsWith(VIEW) }
    private fun opens() = sets.filter { !it.endsWith(" 0") }
    private fun notes() = log.filter { it.startsWith("driving cameras: ") && "opened at" in it }
    private fun turnOnInPark() { drive(P, 0.0); DrivingCameras.turnOn(); assertNull(DrivingCameras.answer.value); assertTrue(DrivingCameras.on.value) }
    private fun set(w: Watched, v: Int?) { if (v == null) car.values.remove(w.prop) else car.values[w.prop] = "$v" }

    @Test fun theSignalAtSpeed() {
        for (s in Side.entries) {
            car.sent.clear(); log.clear(); run(6_000); signal(s); run(1_500)
            assertEquals("$s", listOf("$VIEW ${s.value}"), sets); assertEquals(s, page)
            run(4_000); signal(null); run(3_000); assertEquals("2 s after the signal", listOf("$VIEW ${s.value}", "$VIEW 0"), sets); assertNull(page)
            assertEquals(1, notes().size); notes()[0].let { assertTrue(it, "${s.name.lowercase()}, signal: opened at 52 km/h (32 mph), closed at 52 km/h (32 mph) after" in it && "the signal ended; none of 26 readings changed" in it) }
            assertTrue("what it was before is written down", log.any { "before ${s.name.lowercase()}: " in it && "emergency braking 2" in it })
        }
        assertTrue(DrivingCameras.on.value)
    }

    /** What was read before a view is from right before it, and while it is up every reading that can close it comes at least twice a second. */
    @Test fun readsBeforeAndTwiceASecond() {
        val at = ArrayList<Long>(); var openedAt = 0L; val real = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { l -> if (l == braking) at += car.clock; if (l == "$VIEW 2") openedAt = car.clock; real.exchange(l) }
        run(6_000); signal(Side.LEFT); run(9_000)
        assertTrue("$openedAt $at", openedAt - at.last { it <= openedAt } <= DrivingCameras.FRESH_MS)
        val up = at.filter { it >= openedAt }; assertTrue("${up.size}", up.size >= 16); (listOf(openedAt) + up).zipWithNext { a, b -> assertTrue("${b - a}", b - a <= 500) }
    }

    /** Without the switch: the limit as ever, not one more thing read, and nothing in the log. In another build the switch counts for nothing. */
    @Test fun withoutTheSwitchNothingIsDifferent() {
        val more = Watched.entries.filter { it.prop !in TurnCamera.PROPS }.map { "GETI ${VhalProps.byName.getValue(it.prop).id}" }
        for ((why, off) in listOf<Pair<String, () -> Unit>>("off" to { DrivingCameras.resetForTest(on = false) }, "a tester's or a public build" to { GatedWrites.ownerBuild = { false } })) {
            tearDown(); setUp(); off(); run(6_000); signal(Side.LEFT); run(6_000); assertTrue(why, sets.isEmpty())
            assertEquals(why, "refused: ${GatedWrites.LIVE_TOO_FAST}", SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t")))
            drive(D, 13.0); assertNull(why, SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); run(1_000); drive(D, 16.1); run(1_600); assertEquals(why, listOf("$VIEW 2", "$VIEW 0"), sets); run(5_000)
            for (l in more) assertFalse("$why: $l", l in car.sent)
            assertTrue(why, log.none { "driving cameras" in it }); assertFalse(why, DrivingCameras.allowed)
        }
    }

    @Test fun aChangeClosesItAndShutsIt() {
        for (w in GUARD) {
            tearDown(); setUp(); run(6_000); signal(Side.LEFT); run(2_000); assertEquals("$w", Side.LEFT, page)
            val to = if (w == Watched.BLIND_SPOT) 4 else 1; set(w, to); val t = car.clock; while (sets.size == 1 && car.clock - t < 3_000) run(50)
            assertTrue("$w after ${car.clock - t}", car.clock - t <= 600); assertEquals(listOf("$VIEW 2", "$VIEW 0"), sets); run(600); assertNull("$w", page)
            // a warning of the car's: nothing to read, and nothing over the map
            if (w.rule == Rule.QUIET) { assertTrue("$w: $words", words.isEmpty()); assertFalse(LiveCamera.open.value) } else assertTrue("$w: ${words.lastOrNull()}", words.single().let { w.about!!.words in it && "in Park" in it })
            assertEquals("left: closed, ${w.about!!.words}", said.last())
            assertFalse("$w", DrivingCameras.on.value); assertTrue(DrivingCameras.shut.value!!.let { it.startsWith("Side cameras while driving turned itself off at 52 km/h (32 mph): ") && w.about!!.words in it && it.endsWith("Turn it on again in Park.") })
            assertEquals(1, notes().size); assertTrue(notes()[0], "${w.log} ${usual[w]} to $to" in notes()[0])
            set(w, usual[w]); run(4_000); assertTrue("$w: once more after the close: $log", log.any { "after closing: ${w.log} ${usual[w]} again" in it })
            // not with this signal, not with the next one, not by hand; at parking speed as ever
            signal(null); run(3_000); signal(Side.RIGHT); run(5_000); assertEquals("$w", 1, opens().size); assertEquals("refused: ${GatedWrites.LIVE_TOO_FAST}", SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t")))
        }
        signal(null); run(3_000); drive(D, 10.0); run(6_000); signal(Side.LEFT); run(1_500); assertEquals("below 14 it works", 2, opens().size); drive(D, 17.0); run(700); assertEquals("and closes at 16", "$VIEW 0", sets.last())
    }

    /** Nothing is asked for at speed without the readings, or with a warning on. */
    @Test fun notAskedForWhenTheCarSaysNo() {
        for ((why, no) in listOf<Pair<String, () -> Unit>>(
            "a warning" to { set(Watched.BRAKING_WARNS, 1) }, "take over" to { set(Watched.TAKE_OVER, 2) }, "no emergency braking to read" to { set(Watched.BRAKING, null) },
            "a fault that wasn't there in Park" to { turnOnInPark(); drive(D, 52.0); set(Watched.FAULT_LAMP, 0) }, "one that was read in Park and isn't now" to { turnOnInPark(); drive(D, 52.0); set(Watched.ABS_LAMP, null) },
            "nothing about faults" to { listOf(Watched.LIMITED, Watched.FAULT, Watched.FAULT_LAMP).forEach { set(it, null) } },
        )) {
            tearDown(); setUp(); no(); run(6_000); signal(Side.LEFT); run(6_000); assertTrue("$why: $sets", sets.isEmpty()); assertTrue(DrivingCameras.on.value)
            signal(null); run(3_000); val err = SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t")); assertNotNull("$why by hand", err); assertTrue("$why: $err", err!!.startsWith("refused: ")); assertTrue(sets.isEmpty())
            assertTrue("$why is written down", log.any { "left not asked for at 52 km/h (32 mph)" in it })
            drive(D, 8.0); run(6_000); assertNull("$why: at parking speed as ever", SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t")))
        }
    }

    /** Reverse, a gear or a speed that isn't known, the other side, the hazard lights' rule: as strict at speed as anywhere. */
    @Test fun everyOtherRuleStays() {
        for ((why, shut) in listOf<Pair<String, () -> Unit>>(
            "N" to { drive(N, 50.0) }, "P" to { drive(P, 0.0) }, "gear not valid" to { car.values[GatedWrites.GEAR_SIG_VLD] = "0" }, "speed not read" to { car.values.remove(GatedWrites.SPEED) },
            "speed not valid" to { car.values[GatedWrites.SPEED_VLD] = "0" }, "the other side" to { signal(Side.RIGHT) },
        )) {
            tearDown(); setUp(); run(6_000); signal(Side.LEFT); run(2_000); assertEquals(why, Side.LEFT, page); shut(); run(700)
            assertEquals(why, listOf("$VIEW 2", "$VIEW 0"), sets.take(2)); assertNull(why, page); assertTrue("$why: the switch stays", DrivingCameras.on.value)
        }
        // reverse: nothing at all is written, and nothing is read for the guard
        tearDown(); setUp(); drive(D, 8.0); run(6_000); signal(Side.LEFT); run(2_000); car.sent.clear(); drive(R, 2.0); asked = 0; sends(4); set(Watched.BRAKING, 0); run(200); assertNull(page); run(10_000)
        assertEquals(0, car.sent.count { it == braking }); assertTrue(car.sets.isEmpty()); assertTrue("a change in reverse is no reason for anything", DrivingCameras.on.value)
        // a view opened by hand too: its 0 waits for no reading, and nothing is read after it either, with something to look at again or not
        for (changed in listOf(false, true)) {
            tearDown(); setUp(); drive(D, 8.0); run(3_000, signals = false); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); run(2_000, signals = false); if (changed) { set(Watched.BRAKING, 0); run(1_000, signals = false) }
            car.sent.clear(); val t = car.clock; drive(R, 2.0); while (car.sets.isEmpty() && car.clock - t < 3_000) run(10, signals = false)
            assertEquals(listOf("$VIEW 0"), sets); assertTrue("${car.clock - t}", car.clock - t <= 900); sends(4); run(10_000); assertEquals("$changed", 0, car.sent.count { it == braking }); assertEquals(1, car.sets.size)
        }
    }
    private val braking = "GETI ${VhalProps.byName.getValue(Watched.BRAKING.prop).id}"

    @Test fun fifteenSecondsWithTheSignalAndNotAgain() {
        run(6_000); signal(Side.LEFT); val t = car.clock; run(5_000); while (sets.size == 1 && car.clock - t < 30_000) run(50)
        assertTrue("${car.clock - t}", car.clock - t in 14_000..15_900); run(400); assertNull(page); assertTrue("the page just goes", words.isEmpty()); run(30_000); assertEquals("not again with this signal", 1, opens().size)
        signal(null); run(2_500); signal(Side.LEFT); run(1_000); assertEquals("with the next one", 2, opens().size)
    }

    /** The car's own limit, if it has one: the speed is said, one 0, and nothing more for this signal. */
    @Test fun theCarClosesItItself() {
        run(6_000); signal(Side.LEFT); run(2_000); drive(D, 64.0); asked = 0; sends(0); run(700)
        assertEquals("The car closed its camera at 64 km/h (40 mph).", words.single()); assertEquals("left: closed, the car closed it at 64 km/h (40 mph)", said.last()); run(20_000)
        assertEquals(listOf("$VIEW 2", "$VIEW 0"), sets); assertTrue(DrivingCameras.on.value); assertTrue(notes().single(), "closed at 64 km/h (40 mph)" in notes().single() && "the car closed it at 64" in notes().single())
        // and one it never sends
        signal(null); run(3_000); takes = null; signal(Side.RIGHT); run(20_000); assertEquals(listOf("$VIEW 2", "$VIEW 3"), opens()); assertEquals("right: closed, the car didn't send it at 64 km/h (40 mph)", said.last())
    }

    /** Never two requests within two seconds at speed, whatever is tapped or signalled. */
    @Test fun requestsStayApart() {
        val at = ArrayList<Pair<Long, String>>(); val took = car.onSet; car.onSet = { n, v -> if (n.endsWith("ICC_VIEWREQ") && v != "0") at += car.clock to v; took(n, v) }
        run(6_000, signals = false)
        repeat(60) { i -> SideCamera.pressLive(if (i % 2 == 0) Side.LEFT else Side.RIGHT, GatedWrites.tap("t")); if (i % 5 == 4) SideCamera.close(By.PAGE, "t"); run(300, signals = false) }
        assertTrue("${at.size}", at.size >= 5); at.zipWithNext { a, b -> assertTrue("${b.first - a.first}", b.first - a.first >= SideCamera.PAUSE_MS) }
        SideCamera.close(By.PAGE, "t"); run(5_000, signals = false); at.clear()
        repeat(12) { signal(if (it % 2 == 0) Side.LEFT else Side.RIGHT); run(1_300) }
        at.zipWithNext { a, b -> assertTrue("${b.first - a.first}", b.first - a.first >= SideCamera.PAUSE_MS) }
        // a car that is slow isn't held up: a tap on the other side goes out at once, as ever
        tearDown(); setUp(); drive(D, 5.0); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); assertNull(SideCamera.pressLive(Side.RIGHT, GatedWrites.tap("t"))); SideCamera.close(By.PAGE, "t"); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t")))
    }

    /** By hand: thirty seconds, the other side counts from the same readings, and one that was open before the switch closes. */
    @Test fun byHandAtSpeed() {
        run(3_000, signals = false); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); val t = car.clock
        while (SideCamera.open && car.clock - t < 60_000) run(50, signals = false)
        assertTrue("${car.clock - t}", car.clock - t in 29_000..30_000); assertTrue(DrivingCameras.ended!!.page!!, "30 seconds" in DrivingCameras.ended!!.page!!); assertTrue(DrivingCameras.on.value)
        run(3_000, signals = false); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); assertNull("a new view has no end yet", DrivingCameras.ended); run(2_500, signals = false); set(Watched.LANE, 9)
        assertNull(SideCamera.pressLive(Side.RIGHT, GatedWrites.tap("t"))); assertTrue(notes().last(), "the other camera was tapped" in notes().last()); set(Watched.BRAKING, 0); run(600, signals = false)
        assertFalse("compared with before the first one", SideCamera.open); assertFalse(DrivingCameras.on.value)
        // up in Park already: the switch doesn't go on then, and not right after it either, or what the view changed would count as usual
        tearDown(); setUp(); DrivingCameras.resetForTest(on = false); drive(P, 0.0); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); run(1_000, signals = false)
        fun not() { DrivingCameras.turnOn(); assertFalse(DrivingCameras.on.value); assertEquals(DrivingCameras.STILL_OPEN, DrivingCameras.answer.value) }
        not(); SideCamera.close(By.PAGE, "t"); run(1_000, signals = false); not(); run(3_000, signals = false); turnOnInPark()
        // and if it is on all the same
        tearDown(); setUp(); DrivingCameras.resetForTest(on = false); drive(P, 0.0); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); DrivingCameras.resetForTest(on = true); drive(D, 12.0); run(1_000, signals = false); assertTrue(SideCamera.open); drive(D, 20.0); run(700, signals = false); assertFalse("nothing is known from before it", SideCamera.open); assertTrue(DrivingCameras.on.value)
    }

    /** The driver drives off with the signal on: the view stays when nothing changed. Else it closes without a word, and nothing opens at speed until it reads as before. */
    @Test fun drivingOffWithTheSignalOn() {
        drive(D, 8.0); run(6_000); signal(Side.LEFT); run(2_000); drive(D, 30.0); run(3_000); assertEquals("stays", 1, sets.size); assertEquals(Side.LEFT, page)
        tearDown(); setUp(); drive(D, 8.0); run(6_000); signal(Side.LEFT); run(2_000); set(Watched.BRAKING, 3); run(1_000); assertEquals(1, sets.size); drive(D, 30.0); run(700); assertEquals("$VIEW 0", sets.last()); assertFalse(LiveCamera.open.value); assertTrue(words.isEmpty())
        run(8_000); assertEquals("3 may be the view's own doing", listOf("$VIEW 2", "$VIEW 0"), sets); assertTrue(DrivingCameras.on.value); assertTrue(DrivingCameras.waits.value!!, "the emergency braking changed what it reports" in DrivingCameras.waits.value!!)
        signal(null); run(3_000); signal(Side.RIGHT); run(6_000); assertEquals("the next signal neither", 1, opens().size); assertEquals("right: not opened, since the last picture, the emergency braking changed what it reports", said.last())
        // slow again, and it reads as before: from there on as ever
        signal(null); drive(D, 9.0); set(Watched.BRAKING, 2); run(8_000); assertNull(DrivingCameras.waits.value); assertTrue(DrivingCameras.on.value); drive(D, 60.0); run(3_000); signal(Side.LEFT); run(2_000); assertEquals(2, opens().size); assertEquals(Side.LEFT, page)
    }

    /** A fault comes up with the view at parking speed, and the view closes: whatever it reads next, that never counts as "before". */
    @Test fun aFaultWithTheViewAtParkingSpeed() {
        val faulty = listOf(Watched.FAULT_LAMP, Watched.ABS_LAMP, Watched.LIMITED)
        fun faults() { tearDown(); setUp(); drive(D, 8.0); run(6_000); signal(Side.LEFT); run(2_000); faulty.forEach { set(it, 1) }; run(1_000); signal(null); run(2_600); assertEquals(listOf("$VIEW 2", "$VIEW 0"), sets); assertTrue(DrivingCameras.on.value) }
        // it stays: nothing at speed, neither with a signal nor by hand, and the settings say why
        faults(); drive(D, 90.0); run(4_000); signal(Side.LEFT); run(6_000); assertEquals("$said", 1, opens().size); signal(null); run(3_000)
        val err = SideCamera.pressLive(Side.RIGHT, GatedWrites.tap("t")); assertEquals("refused: since the last picture, ${Watched.LIMITED.about!!.words}", err); assertTrue(DrivingCameras.waits.value!!.startsWith("Above 14 km/h (9 mph) the cameras stay shut for now: ")); assertEquals(1, opens().size)
        // only one of them as before isn't enough, all of them are
        set(Watched.LIMITED, 2); set(Watched.ABS_LAMP, 2); run(6_000); assertNotNull(DrivingCameras.waits.value); set(Watched.FAULT_LAMP, 2); run(6_000); assertNull(DrivingCameras.waits.value); assertTrue(DrivingCameras.on.value); signal(Side.LEFT); run(1_500); assertEquals(2, opens().size)
        // or turned on in Park again: what it reads there is what counts
        faults(); run(4_000); DrivingCameras.turnOff(); assertNull(DrivingCameras.waits.value); turnOnInPark(); assertNull(DrivingCameras.waits.value); drive(D, 90.0); run(6_000); signal(Side.LEFT); run(1_500); assertEquals(2, opens().size)
        // it goes back right after the close: the view looks like the reason
        for (after in listOf(200L, 1_800L)) { faults(); run(after); faulty.forEach { set(it, 2) }; run(4_000); assertFalse("$after", DrivingCameras.on.value); assertTrue(DrivingCameras.shut.value!!, "changed what it reports while the left camera was open, and went back once it closed" in DrivingCameras.shut.value!!); assertTrue(log.any { "off: " in it }) }
        // much later it is only as before again
        faults(); run(12_000); faulty.forEach { set(it, 2) }; run(6_000); assertTrue(DrivingCameras.on.value); assertNull(DrivingCameras.waits.value)
    }

    /** The next view opens before it was looked at again: at parking speed at once, as ever, and it isn't forgotten; at speed only after the look. */
    @Test fun theNextViewForgetsNothing() {
        fun changed() { tearDown(); setUp(); drive(D, 8.0); run(3_000, signals = false); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); run(2_000, signals = false); set(Watched.FAULT, 1); run(1_000, signals = false) }
        // another one a second later, and one tapped over the first: still different, so neither stays at speed
        for (over in listOf(false, true)) {
            changed(); if (!over) { SideCamera.close(By.PAGE, "t"); run(1_000, signals = false) }; assertNull(SideCamera.pressLive(Side.RIGHT, GatedWrites.tap("t"))); run(6_000, signals = false); assertTrue(SideCamera.open)
            drive(D, 40.0); run(700, signals = false); assertFalse("$over", SideCamera.open); assertTrue(DrivingCameras.on.value); run(4_000, signals = false); assertNotNull(DrivingCameras.waits.value); assertEquals("refused: since the last picture, ${Watched.FAULT.about!!.words}", SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t")))
            // it went back as the first one closed
            changed(); if (!over) { SideCamera.close(By.PAGE, "t"); run(600, signals = false) }; set(Watched.FAULT, 2); assertNull(SideCamera.pressLive(Side.RIGHT, GatedWrites.tap("t"))); run(600, signals = false); assertFalse("$over", DrivingCameras.on.value); assertTrue("at parking speed the view stays", SideCamera.open)
        }
        // at speed the next one waits for the look, whoever asks
        changed(); SideCamera.close(By.PAGE, "t"); drive(D, 50.0); run(2_300, signals = false); assertTrue(SideCamera.pressLive(Side.RIGHT, GatedWrites.tap("t"))!!.contains("too soon")); assertEquals(SideCamera.BUSY, SideCamera.pressTurn(GatedWrites.signal(Side.RIGHT, car.clock)))
        run(2_000, signals = false); assertTrue(SideCamera.pressTurn(GatedWrites.signal(Side.RIGHT, car.clock))!!.contains("since the last picture")); assertEquals(1, opens().size)
    }

    /** What the readings have to be outlives Driftwood; what can't be read there is nothing. */
    @Test fun keptOnTheCar() {
        val parked = Watched.FAULTS.associateWith { it.ordinal }; val held = mapOf(Watched.BRAKING to 3, Watched.CRUISE to -1)
        assertEquals(listOf(parked, held), DrivingCameras.decode(DrivingCameras.encode(parked, held))); assertEquals(listOf(emptyMap(), held), DrivingCameras.decode(DrivingCameras.encode(emptyMap(), held)))
        for (none in listOf(null, "", ";", "x", "FAULT=;NOPE=2")) assertEquals("$none", listOf<Map<Watched, Int>>(emptyMap(), emptyMap()), DrivingCameras.decode(none))
    }

    /** Opened again right after it closed: the same readings from before count, so it isn't closed for want of them. */
    @Test fun openedAgainAtOnce() {
        drive(D, 8.0); run(3_000, signals = false); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); run(2_000, signals = false); SideCamera.close(By.PAGE, "t"); run(1_000, signals = false); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t")))
        drive(D, 20.0); run(5_000, signals = false); assertTrue(SideCamera.open); assertNull(DrivingCameras.ended); SideCamera.close(By.PAGE, "t"); assertTrue(notes().last(), "opened at 8 km/h" in notes().last() && "none of 26 readings" in notes().last())
    }

    /** By hand to the other side at speed: what the car offers doesn't count: it says 0 in every forward gear, also where it sends the view, not what it did when the first one opened. */
    @Test fun changingSidesGoesByTheLatestReadings() {
        fun left() { tearDown(); setUp(); drive(D, 8.0); run(3_000, signals = false); assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); run(2_000, signals = false); drive(D, 60.0) }
        left(); run(5_000, signals = false); assertNull(SideCamera.pressLive(Side.RIGHT, GatedWrites.tap("t")))
        left(); set(Watched.OFFERS_LEFT, 0); set(Watched.OFFERS_RIGHT, 0); run(5_000, signals = false); assertNull(SideCamera.pressLive(Side.RIGHT, GatedWrites.tap("t")))
    }

    // ---- the car goes on sending its picture ----

    /** The guard closes and the car ignores the 0: the page says so as long as the picture is there, the 0 goes out again and again, and why it closed is said after it. */
    @Test fun aPictureThatStaysAfterTheGuardClosed() {
        run(6_000); signal(Side.LEFT); run(2_000); deaf = true; set(Watched.BLIND_SPOT, 4); run(700); assertEquals("$VIEW 0", sets.last())
        assertTrue("nothing is said under the picture", words.isEmpty()); assertEquals(LiveCamera.Phase.CLOSING, LiveCamera.state.value.phase); assertTrue(LiveCamera.open.value)
        signal(null); run(3_000); repeat(25) { assertTrue(LiveCamera.open.value); assertEquals(SideCamera.Left.STILL.words, LiveCamera.state.value.note); run(1_000) }
        val zeros = sets.count { it == "$VIEW 0" }; assertTrue("$zeros", zeros in 6..10); assertTrue(words.isEmpty())
        // Close, or a tap on a camera, sends one more at once, although it is too fast for a camera
        LiveCamera.close(); assertFalse(LiveCamera.open.value); Thread.getAllStackTraces().keys.filter { it.name == "camera-again" }.forEach { it.join(5_000) }; assertEquals(zeros + 1, sets.count { it == "$VIEW 0" })
        SideCamera.again(); assertEquals(zeros + 2, sets.count { it == "$VIEW 0" }); assertEquals(1, opens().size)
        // not in reverse, and not when the car shows something else
        val n = car.sets.size; drive(R, 1.0); SideCamera.again(); drive(D, 5.0); sends(4); SideCamera.again(); assertEquals(n, car.sets.size)
        // the picture goes at last: now it says why, for a moment
        tearDown(); setUp(); run(6_000); signal(Side.LEFT); run(2_000); deaf = true; set(Watched.BLIND_SPOT, 4); run(8_000); deaf = false; val t = car.clock; while (words.isEmpty() && car.clock - t < 7_000) run(100); assertTrue(words.single(), Watched.BLIND_SPOT.about!!.words in words.single()); assertTrue(LiveCamera.open.value); run(5_000); assertFalse(LiveCamera.open.value)
        // after a warning the page goes at once, and comes back only for a picture that stays
        tearDown(); setUp(); run(6_000); signal(Side.LEFT); run(2_000); deaf = true; set(Watched.BRAKING_WARNS, 1); run(700); assertFalse(LiveCamera.open.value); run(3_000); assertEquals(SideCamera.Left.STILL.words, LiveCamera.state.value.note); deaf = false; run(6_000); assertFalse(LiveCamera.open.value); assertTrue(words.isEmpty())
    }

    /** The bridge doesn't take the 0: said too, over what the page was about to say. */
    @Test fun aCloseThatIsntTakenIsSaid() {
        run(6_000); signal(Side.LEFT); run(2_000); val real = VhalBridge.transport; VhalBridge.transport = VhalBridge.Transport { l -> if (l == "$VIEW 0") "ERR busy" else real.exchange(l) }
        set(Watched.BLIND_SPOT, 4); run(3_000); assertEquals(SideCamera.Left.OWED.words, LiveCamera.state.value.note); run(10_000); assertTrue(LiveCamera.open.value); assertTrue(words.isEmpty())
        VhalBridge.transport = real; run(4_000); assertTrue(words.single(), Watched.BLIND_SPOT.about!!.words in words.single())
    }

    /** What the page says about one signal's view is nobody's page: the other side's signal opens its own over it. */
    @Test fun theNextSignalOpensOverTheMessage() {
        run(6_000); signal(Side.LEFT); run(2_000); asked = 0; sends(0); run(900); assertEquals("The car closed its camera at 52 km/h (32 mph).", words.single()); assertTrue(LiveCamera.open.value); assertFalse(LiveCamera.byHand || LiveCamera.bySignal)
        signal(Side.RIGHT); run(3_500); assertEquals(listOf("$VIEW 2", "$VIEW 3"), opens()); assertEquals(Side.RIGHT, page); run(5_000); assertEquals("and the message's end takes nothing away", Side.RIGHT, page)
    }

    /** Driftwood was killed with a view up at speed: the view is closed, and the switch is off until Park. At parking speed it stays. */
    @Test fun killedWithAViewAtSpeed() {
        for ((from, to) in listOf(52.0 to 52.0, 8.0 to 40.0, 8.0 to 8.0)) for (who in By.entries) {
            var record: String? = null; tearDown(); setUp(); SideCamera.save = { record = it; true }; val real = VhalBridge.transport; var first: String? = null
            VhalBridge.transport = VhalBridge.Transport { l -> if (l == "$VIEW 2") first = record; real.exchange(l) }
            drive(D, from); run(6_000); if (who == By.SIGNAL) signal(Side.LEFT) else assertNull(SideCamera.pressLive(Side.LEFT, GatedWrites.tap("t"))); run(1_500); assertEquals("saved before it is asked for", from > 14, SideCamera.atSpeed(first)); drive(D, to); run(1_500); assertTrue(SideCamera.open)
            val fast = to > 16; assertEquals("2${if (who == By.SIGNAL) "s" else ""}${if (fast) "f" else ""}", record)
            SideCamera.resetForTest(); DrivingCameras.resetForTest(on = true); car.sent.clear(); SideCamera.restore(record); assertTrue(SideCamera.open); assertEquals("$from $to $who", !fast, DrivingCameras.on.value)
            if (fast) assertEquals("Side cameras while driving turned itself off: Driftwood stopped while a camera was open. Turn it on again in Park.", DrivingCameras.shut.value); deaf = true; SideCamera.look(); assertEquals(listOf("$VIEW 0"), sets)
            sends(2); run(12_000, signals = false); assertTrue("$from $to: ${sets.size}", if (fast) sets.size in 3..5 else sets.size == 2)
        }
        for (side in Side.entries) for (c in listOf(false, true)) for (sig in listOf(false, true)) for (f in listOf(false, true)) SideCamera.encode(side, c, sig, f).let { assertEquals(Triple(side, c, sig), SideCamera.decode(it)); assertEquals(f, SideCamera.atSpeed(it)) }
    }

    /** On in Park only, off any time; what shut it goes when it is turned on again. */
    @Test fun theSwitchItself() {
        for ((why, not) in listOf<Pair<String, () -> Unit>>("D" to { drive(D, 0.0) }, "rolling" to { drive(P, 3.0) }, "no speed" to { drive(P, 0.0); car.values.remove(GatedWrites.SPEED) }, "R" to { drive(R, 0.0) }, "Demo" to { drive(P, 0.0); VhalBridge.demo = { true } })) {
            tearDown(); setUp(); DrivingCameras.resetForTest(on = false); not(); DrivingCameras.turnOn(); assertFalse(why, DrivingCameras.on.value); assertEquals(why, DrivingCameras.IN_PARK, DrivingCameras.answer.value)
        }
        tearDown(); setUp(); run(6_000); signal(Side.LEFT); run(2_000); set(Watched.FAULT, 1); run(700); assertNotNull(DrivingCameras.shut.value); run(3_500)
        drive(D, 0.0); DrivingCameras.turnOn(); assertFalse(DrivingCameras.on.value); assertNotNull("still says why", DrivingCameras.shut.value)
        signal(null); drive(P, 0.0); log.clear(); DrivingCameras.turnOn(); assertTrue(DrivingCameras.on.value); assertNull(DrivingCameras.shut.value); assertNull(DrivingCameras.answer.value); assertTrue(log.any { "on, in Park: " in it && "assistance fault 1" in it })
        DrivingCameras.turnOff(); assertFalse(DrivingCameras.on.value)
        set(Watched.BRAKING_WARNS, 1); DrivingCameras.turnOn(); assertEquals(DrivingCameras.WARNS_ALWAYS, DrivingCameras.answer.value); set(Watched.BRAKING_WARNS, 0)
        set(Watched.BRAKING, null); DrivingCameras.turnOn(); assertEquals(DrivingCameras.NOT_SAID, DrivingCameras.answer.value)
        car.values.clear(); DrivingCameras.turnOff(); DrivingCameras.turnOn(); assertEquals(DrivingCameras.NO_CAR, DrivingCameras.answer.value); assertFalse(DrivingCameras.on.value)
    }

    @Test fun offAtFirstAndTheOwnersOnly() {
        assertEquals(OwnerPreview.untriedCommands, DrivingCameras.offeredHere)
        val src = File("src/main/java/org/oceanlive/nova"); val code = File(src, "icc/DrivingCameras.kt").readText()
        assertTrue("getBoolean(KEY, false)" in code); assertTrue("if (save != null || !offeredHere) return" in code); assertTrue("onFlow.value && GatedWrites.ownerBuild()" in code)
        assertTrue("if (!DrivingCameras.offeredHere) return" in File(src, "ui/TurnCameraSettings.kt").readText().substringAfter("private fun DrivingCamerasSettings()"))
        DrivingCameras.resetForTest(); assertFalse(DrivingCameras.on.value)
    }

    /** A drive without a camera is one line, written in Park: what each reading was. */
    @Test fun aDriveWithoutACamera() {
        run(12_000); set(Watched.BRAKING, 3); drive(D, 83.0); run(12_000); assertTrue(log.none { "without a camera" in it }); drive(P, 0.0); run(2_000)
        val l = log.single { "without a camera" in it }; assertTrue(l, "52 km/h (32 mph) to 83 km/h (52 mph)" in l && "emergency braking was 2 and 3" in l && "blind spot 2" in l); assertTrue(sets.isEmpty())
    }

    // ---- the page by hand ----

    private class Fake(var kmh: Double = 50.0) : LiveSession.Io {
        var clock = 100_000L; var sent: Int? = 0; var has: Side? = null; var fast = true; @Volatile var end: DriveGuard.End? = null; var why: String? = null; val did = ArrayList<String>()
        override fun now() = clock
        override fun bridgeUp() = true
        override fun bridgeInstalled() = true
        override fun startBridge() = true
        override fun tapReason(token: GatedWrites.Token): String? = null
        override fun look() = GatedWrites.Readings(0, gear, 1, kmh, 1, null, false, fast = fast) to sent
        override fun upright() = true
        override fun inCall() = false
        override fun showing() = has
        override fun openSide(side: Side, token: GatedWrites.Token): String? { did += "view ${side.value}"; has = side; return null }
        override fun closeSide(why: String) { did += "view 0"; has = null }
        override fun left(): SideCamera.Left? = null
        var gear = D; var agains = 0
        override fun again() { agains++ }
        override fun ended() = end
        override fun shut() = why
        override fun log(line: String) {}
        override fun sleep(ms: Long) { clock += ms }
    }

    @Test fun whatThePageSays() {
        val io = Fake(); val s = LiveSession(io); val tap = GatedWrites.tap("t")
        assertNull(s.begin(LiveCamera.View.LEFT, tap, {}) { true }); assertEquals(listOf("view 2"), io.did)
        assertNull("tapped again while it is on its way: no second request", s.begin(LiveCamera.View.LEFT, tap, {}) { true }); assertEquals(1, io.did.size)
        io.sent = 2; assertNull(s.look({})); io.has = null; io.end = DriveGuard.byTheCar(50.0)
        s.look({})!!.let { assertEquals("The car closed its camera at 50 km/h (31 mph).", it.note); assertTrue("and goes by itself", it.passing) }
        // the switch is off again: as on every other car, but the page says why
        val off = Fake().apply { fast = false; why = "Turned off by itself" }; assertEquals("Turned off by itself", LiveSession(off).begin(LiveCamera.View.LEFT, tap, {}) { true }!!.note); assertTrue(off.did.isEmpty())
        val never = Fake().apply { fast = false }; assertEquals(LiveSession.TOO_FAST, LiveSession(never).begin(LiveCamera.View.LEFT, tap, {}) { true }!!.note); assertEquals("a tap that opens nothing tries to end what is left", 1, never.agains)
        // the switch is on and the gear is the reason
        val n = Fake().apply { gear = N }; assertEquals("While you drive, the cameras need a forward gear.", LiveSession(n).begin(LiveCamera.View.LEFT, tap, {}) { true }!!.note)
        val back = Fake().apply { gear = R }; assertTrue(LiveSession(back).begin(LiveCamera.View.LEFT, tap, {}) { true }!!.reverse); assertEquals("nothing in reverse", 0, back.agains)
        // the car warns the driver: no words, the page goes at once
        val warned = Fake().apply { fast = true }; val w = LiveSession(warned); w.begin(LiveCamera.View.LEFT, tap, {}) { true }; warned.end = guard(by = By.PAGE).look(400, 50.0, usual + (Watched.BRAKING_WARNS to 1), 2)
        w.look({})!!.let { assertNull(it.note); assertTrue(it.goes) }
        val all = Fake(); val states = java.util.concurrent.CopyOnWriteArrayList<LiveCamera.State>(); val loop = LiveLoop(all) { states += it }; loop.show(LiveCamera.View.LEFT, tap)
        fun until(ok: () -> Boolean) { val t = System.nanoTime() + 8_000_000_000; while (!ok()) { assertTrue("$states", System.nanoTime() < t); Thread.sleep(5) } }
        until { states.any { it.phase == LiveCamera.Phase.ASKED } }; all.end = warned.end; until { loop.idle }; assertTrue("$states", states.last().goes && states.none { it.phase == LiveCamera.Phase.CLOSING }); assertEquals(listOf("view 2", "view 0"), all.did)
    }
}
