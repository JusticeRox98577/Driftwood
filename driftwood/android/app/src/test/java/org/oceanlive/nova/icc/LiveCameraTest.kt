package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.GatedWrites.Readings
import org.oceanlive.nova.icc.LiveCamera.Phase
import org.oceanlive.nova.icc.LiveCamera.State
import org.oceanlive.nova.icc.LiveCamera.View
import org.oceanlive.nova.link.Gear

/** Driftwood's own Cameras page: when it may show, what it asks for and says, and that it always closes what it opened. */
class LiveCameraTest {
    @After fun tearDown() { VhalBridge.resetForTest(); GatedWrites.resetForTest(); SideCamera.resetForTest(); LiveCamera.leaveSignal() }

    private companion object { const val P = 1; const val N = 2; const val R = 3; const val D = 4 }
    private fun readings(sig: Int? = D, kmh: Double? = 5.0, valid: Int? = 1, speedValid: Int? = 1, hu: Gear? = null, flash: Int? = 0) =
        Readings(flash, sig, valid, kmh, speedValid, hu, false)

    // ---- the place ----

    /** 920 x 512 at the car's own place, on either side, wherever the page's window begins. */
    @Test fun thePlaceIsTheScreensOwn() {
        val left = CameraPlace.onScreen(rhd = false); val right = CameraPlace.onScreen(rhd = true)
        assertEquals(listOf(144, 576, 1064, 1088), listOf(left.left, left.top, left.right, left.bottom))
        assertEquals(listOf(17, 576, 937, 1088), listOf(right.left, right.top, right.right, right.bottom))
        for (rhd in listOf(false, true)) for ((x, y) in listOf(0 to 0, 0 to 24, 40 to 116, -10 to 0)) {
            val s = CameraPlace.from(x, y, rhd)
            assertEquals("the same pixels", CameraPlace.onScreen(rhd), CameraPlace.Spot(s.left + x, s.top + y))
        }
        assertTrue(CameraPlace.upright(1080, 1920)); assertFalse(CameraPlace.upright(1920, 1080))
    }

    /** A camera's own key asks for that camera alone, not first for the one used last. */
    @Test fun aKeyOpensItsOwnCameraAtOnce() {
        for (v in View.entries) for (last in listOf(null, "LEFT", "RIGHT", "REAR")) assertEquals(v, LiveCamera.firstView(v, last))
        assertEquals(View.LEFT, LiveCamera.firstView(null, null)); assertEquals(View.RIGHT, LiveCamera.firstView(null, "RIGHT"))
        assertEquals("one that is gone", View.LEFT, LiveCamera.firstView(null, "REAR"))
        val ui = java.io.File("src/main/java/org/oceanlive/nova/ui")
        for ((f, how) in listOf("StockCar.kt" to "LiveCamera.open(context, view)", "CamerasCard.kt" to "LiveCamera.open(context, v)", "StockMore.kt" to "LiveCamera.open(context, v)", "DockStrip.kt" to "LiveCamera.open(context, view)"))
            assertTrue(f, how in java.io.File(ui, f).readText())
    }

    /** "Take me home" with Navigate open already: the page lies over it, so a spoken page or trip takes it away, and Cancel is there. */
    @Test fun aSpokenPageOrTripIsSeen() = withPage {
        LiveCamera.opens(View.LEFT); assertTrue(LiveCamera.open.value)
        runCatching { org.oceanlive.nova.voice.VoiceActions.openTab(org.oceanlive.nova.ui.KeptSettings(android.content.ContextWrapper(null)), org.oceanlive.nova.ui.Tab.NAVIGATE) }
        assertFalse(LiveCamera.open.value)
    }

    // ---- the rule ----

    @Test fun anyGearButReverseAtParkingSpeed() {
        for (g in listOf(P, N, D, 6, 7)) {
            assertNull("$g", GatedWrites.liveReason(readings(g, 0.0), opening = true))
            assertNull("$g", GatedWrites.liveReason(readings(g, 0.0), opening = false))
        }
        assertEquals(GatedWrites.LIVE_REVERSE, GatedWrites.liveReason(readings(R, 0.0), opening = true))
        assertEquals("reverse wins over the speed", GatedWrites.LIVE_REVERSE, GatedWrites.liveReason(readings(R, 40.0), opening = false))
        assertNull(GatedWrites.liveReason(readings(kmh = 13.9), opening = true))
        assertEquals(GatedWrites.LIVE_TOO_FAST, GatedWrites.liveReason(readings(kmh = 14.0), opening = true))
        assertNull("an open one stays until 16", GatedWrites.liveReason(readings(kmh = 16.0), opening = false))
        assertEquals(GatedWrites.LIVE_TOO_FAST, GatedWrites.liveReason(readings(kmh = 16.1), opening = false))
    }

    @Test fun anUnknownGearOrSpeedIsANo() {
        for ((why, r) in listOf(
            "gear invalid" to readings(valid = 0), "no gear at all" to readings(null, valid = null),
            "gear undefined" to readings(0), "a P that rolls" to readings(P, 5.0),
            "speed invalid" to readings(speedValid = 0), "no speed" to readings(kmh = null), "not a number" to readings(kmh = Double.NaN),
        )) for (opening in listOf(true, false)) assertTrue("$why/$opening", GatedWrites.liveReason(r, opening) != null)
        assertNull("the head unit's gear when the signal isn't there", GatedWrites.liveReason(readings(null, 0.0, valid = null, hu = Gear.P), true))
    }

    // ---- the one write ----

    private val view = "SETI ${0x21400794}"
    private fun withCar(body: (FakeCar) -> Unit) { val car = FakeCar().install(); SideCamera.resetForTest(); try { body(car) } finally { car.uninstall() } }
    private fun FakeCar.drive(sig: Int, kmh: Double) { values[GatedWrites.GEAR_SIG] = "$sig"; values[GatedWrites.SPEED] = "$kmh"; VhalBridge.gear = { null } }

    @Test fun theViewRequestGoesOutWhileRollingButOnlyFromTheCamerasPage() = withCar { car ->
        car.drive(D, 8.0)
        assertTrue(GatedWrites.camera("ICC_VIEWREQ", 2, GatedWrites.tap("t"), "t") is VhalBridge.Result.Err)     // any other way: Park
        assertTrue(car.sets.isEmpty())
        assertTrue(GatedWrites.cameraLive(2, GatedWrites.tap("t"), "t").isOk)
        assertEquals(listOf("$view 2"), car.sets); car.sent.clear()
        for ((why, change) in listOf<Pair<String, () -> Unit>>(
            "reverse" to { car.drive(R, 2.0) }, "too fast" to { car.drive(D, 14.0) }, "no gear" to { car.values.remove(GatedWrites.GEAR_SIG); VhalBridge.gear = { null } },
        )) { change(); assertTrue(why, GatedWrites.cameraLive(3, GatedWrites.tap("t"), "t") is VhalBridge.Result.Err) }
        car.drive(D, 8.0)
        assertTrue("no tap", GatedWrites.cameraLive(3, null, "t") is VhalBridge.Result.Err)
        assertTrue("not on the list", GatedWrites.cameraLive(4, GatedWrites.tap("t"), "t") is VhalBridge.Result.Err)
        VhalBridge.demo = { true }; assertTrue("Demo", GatedWrites.cameraLive(3, GatedWrites.tap("t"), "t") is VhalBridge.Result.Err)
        assertTrue(car.sets.isEmpty())
    }

    /** The update flag stops it in Park; on the road some cars' flag idles at something else, and nothing is installed then. */
    @Test fun anUpdateBeingInstalledStopsIt() = withCar { car ->
        car.values[GatedWrites.FLASH_FLAG] = "1"
        assertTrue(GatedWrites.cameraLive(2, GatedWrites.tap("t"), "t") is VhalBridge.Result.Err); assertTrue(car.sets.isEmpty())
        car.drive(D, 8.0)
        assertTrue(GatedWrites.cameraLive(2, GatedWrites.tap("t"), "t").isOk)
    }

    /** The looser rule is for the view request alone. */
    @Test fun nothingElseBecomesLooser() {
        GatedWrites.now = { 1_000_000L }
        val tap = GatedWrites.tap("t")
        for (t in GatedWrites.Target.entries) for (v in t.values.take(20)) {
            val normal = GatedWrites.check(t, v, readings(D, 8.0), tap, null, null, 1_000_000L, 2)
            val live = GatedWrites.check(t, v, readings(D, 8.0), tap, null, null, 1_000_000L, 2, live = true)
            if (t != GatedWrites.Target.VIEW_REQ) assertEquals("$t=$v", normal, live)
        }
    }

    @Test fun whatTheCarSends() {
        assertEquals(2, GatedWrites.viewSent(1, 2)); assertEquals(0, GatedWrites.viewSent(0, 2)); assertEquals(0, GatedWrites.viewSent(1, 0)); assertEquals(0, GatedWrites.viewSent(1, 9))
        assertNull(GatedWrites.viewSent(null, 2)); assertNull(GatedWrites.viewSent(1, null))
        withCar { car ->
            assertNull("a car that doesn't say", GatedWrites.readCamera().second)
            car.values[GatedWrites.VIEW_SHOWN] = "1"; car.values[GatedWrites.VIEW_STATUS] = "3"; assertEquals(3, GatedWrites.readCamera().second)
        }
    }

    // ---- a view, step by step ----

    private class Fake : LiveSession.Io {
        val did = java.util.concurrent.CopyOnWriteArrayList<String>(); val said = java.util.concurrent.CopyOnWriteArrayList<State>(); val lines = ArrayList<String>()
        @Volatile var clock = 100_000L; @Volatile var up = true
        var installed = true; var starts = true; var real = false; @Volatile var upright = true; @Volatile var call = false
        @Volatile var gear = D; @Volatile var kmh = 5.0; @Volatile var sent: Int? = 0
        /** How long the car takes to send what it is asked for; null: it never does. */
        var takes: Long? = 600; @Volatile var askedAt = 0L
        var openSays: String? = null; var tapSays: String? = null
        @Volatile var has: SideCamera.Side? = null
        /** Runs inside a call, to change the car while the page waits for it. */
        var during: (String) -> Unit = {}
        override fun now() = if (real) System.nanoTime() / 1_000_000 else clock
        override fun bridgeUp() = up
        override fun bridgeInstalled() = installed
        override fun startBridge(): Boolean { did += "bridge"; during("bridge"); up = starts; return starts }
        override fun tapReason(token: GatedWrites.Token) = tapSays
        override fun look(): Pair<Readings, Int?> { has?.let { h -> if (takes != null && now() - askedAt >= takes!!) sent = h.value }; return Readings(0, gear, 1, kmh, 1, null, false) to sent }
        override fun upright() = upright
        override fun inCall() = call
        override fun showing() = has
        override fun openSide(side: SideCamera.Side, token: GatedWrites.Token): String? {
            did += "view ${side.value}"; during("view")
            if (openSays == null) { has = side; askedAt = now() }
            return openSays
        }
        /** Whether the car takes the 0 ([takes0]), and what it says after that. */
        @Volatile var takes0 = true; @Volatile var after: SideCamera.Left? = null
        override fun closeSide(why: String) { if (has == null || !takes0) return; did += "view 0"; has = null; sent = 0 }
        override fun left() = if (has != null) SideCamera.Left.OWED else after
        override fun log(line: String) { lines += line }
        override fun sleep(ms: Long) { if (real) Thread.sleep(ms) else clock += ms }
    }
    private class Page(val io: Fake = Fake()) {
        val s = LiveSession(io); var wanted = true
        fun begin(v: View) = s.begin(v, GatedWrites.tap("t"), { io.said += it }) { wanted }
        fun run(ms: Long): State? { for (i in 0 until ms / LiveSession.LOOK_MS) { io.clock += LiveSession.LOOK_MS; s.look({ io.said += it })?.let { return it } }; return null }
        val now get() = io.said.last()
    }

    /** With any bridge: one request, then whatever the car reports. */
    @Test fun askedForAtOnceThenShown() {
        val p = Page(); assertNull(p.begin(View.LEFT)); assertEquals(listOf("view 2"), p.io.did.toList()); assertEquals(State(View.LEFT, Phase.ASKED), p.now)
        assertNull(p.run(300)); assertEquals(Phase.ASKED, p.now.phase)
        assertNull(p.run(600)); assertEquals(State(View.LEFT, Phase.SHOWN), p.now)
        assertNull(p.run(60_000)); assertEquals(Phase.SHOWN, p.now.phase); assertEquals("nothing more is sent", 1, p.io.did.size)
        assertEquals(p.io.lines.toString(), 1, p.io.lines.size)
        assertNull(p.begin(View.RIGHT)); assertEquals("straight to the other side", listOf("view 2", "view 3"), p.io.did.toList())
    }

    @Test fun afterFourSecondsItSaysThatTheCarSendsNothing() {
        val p = Page(); p.io.takes = null; p.begin(View.RIGHT)
        assertNull(p.run(3_900)); assertEquals(Phase.ASKED, p.now.phase)
        assertNull(p.run(300)); assertEquals(State(View.RIGHT, Phase.MISSING), p.now)
        p.io.sent = null; assertNull(p.run(600)); assertEquals("a car that doesn't say", Phase.MISSING, p.now.phase)
        p.io.takes = 0; assertNull(p.run(300)); assertEquals("it comes late", Phase.SHOWN, p.now.phase)
        p.io.takes = null; p.io.sent = 0; assertNull(p.run(3_900)); assertEquals("it went away", Phase.ASKED, p.now.phase); p.run(600); assertEquals(Phase.MISSING, p.now.phase)
    }

    /** "Try again": closed first, or the car would see no change. The same button while the picture is up does nothing. */
    @Test fun tryAgain() {
        val p = Page(); p.io.takes = null; p.begin(View.LEFT); p.run(4_500); p.io.did.clear()
        val t = p.io.clock; assertNull(p.begin(View.LEFT)); assertEquals(listOf("view 0", "view 2"), p.io.did.toList()); assertEquals(LiveSession.AGAIN_MS, p.io.clock - t)
        p.io.takes = 0; p.run(300); p.io.did.clear(); assertNull(p.begin(View.LEFT)); assertTrue(p.io.did.isEmpty()); assertEquals(Phase.SHOWN, p.now.phase)
    }

    @Test fun theOtherSidesPictureIsNeverPassedOffAsThisOne() {
        val p = Page(); p.begin(View.LEFT); p.run(900); p.io.takes = null; p.io.said.clear()
        p.begin(View.RIGHT); p.io.sent = 2; p.run(1_800); assertTrue("it may still change over", p.io.said.none { it.phase == Phase.SHOWN })
        p.run(600); assertEquals(State(View.RIGHT, Phase.SHOWN, "Careful: the car says this is the left side", doubt = true), p.now)
        p.io.sent = 3; p.run(300); assertEquals(State(View.RIGHT, Phase.SHOWN), p.now)
    }

    @Test fun reverseEndsItAtTheNextLook() {
        val p = Page(); p.begin(View.LEFT); p.run(900); p.io.gear = R
        val end = p.run(LiveSession.LOOK_MS)!!; assertTrue(end.reverse); assertEquals(Phase.OFF, end.phase)
        val again = Page(); again.io.gear = R; assertTrue(again.begin(View.RIGHT)!!.reverse); assertTrue("not even asked for", again.io.did.isEmpty())
    }

    @Test fun tooFastEndsItAfterTwoLooks() {
        val p = Page(); p.begin(View.LEFT); p.run(900)
        p.io.kmh = 20.0; assertNull(p.run(300)); p.io.kmh = 5.0; assertNull("one odd reading", p.run(2_100))
        p.io.kmh = 20.0; assertEquals("the page goes by itself", State(View.LEFT, note = LiveSession.TOO_FAST, passing = true), p.run(600)!!)
        val fast = Page(); fast.io.kmh = 15.0; assertEquals("tapped while it is too fast: it stays", State(View.LEFT, note = LiveSession.TOO_FAST), fast.begin(View.LEFT)!!); assertTrue(fast.io.did.isEmpty())
        val blind = Page(); blind.begin(View.RIGHT); blind.run(600); blind.io.gear = 0; assertTrue(blind.run(900)!!.note!!.startsWith("The camera closed:"))
        // SideCamera's own watch closed it a moment earlier: the real reason, not "tap again"
        val watched = Page(); watched.begin(View.LEFT); watched.run(900); watched.io.kmh = 15.9; watched.io.has = null; watched.run(300)!!.let { assertEquals(LiveSession.TOO_FAST, it.note); assertTrue(it.passing) }
        val closed = Page(); closed.begin(View.LEFT); closed.io.has = null; assertEquals(LiveSession.VIEW_CLOSED, closed.run(300)!!.note)
    }

    /** Nobody has seen where the picture is on a turned screen: nothing is asked for, and what is open closes. */
    @Test fun aTurnedScreenHasNoCameras() {
        val p = Page(); p.io.upright = false; assertEquals(LiveSession.TURNED, p.begin(View.LEFT)!!.note); assertTrue(p.io.did.isEmpty())
        val t = Page(); t.begin(View.LEFT); t.run(900); t.io.upright = false; assertEquals(LiveSession.TURNED, t.run(300)!!.note)
    }

    @Test fun aCallHasNoSoundMeanwhile() {
        val p = Page(); p.io.call = true; p.begin(View.LEFT); p.run(900); assertEquals(LiveSession.IN_CALL, p.now.note)
        p.io.call = false; p.run(1_500); assertNull(p.now.note)
    }

    @Test fun theBridgeIsStartedWhenItIsntRunning() {
        val p = Page(); p.io.up = false; assertNull(p.begin(View.LEFT)); assertEquals(listOf("bridge", "view 2"), p.io.did.toList())
        val dead = Page(); dead.io.up = false; dead.io.starts = false; assertEquals(LiveSession.BRIDGE_DOWN, dead.begin(View.LEFT)!!.note)
        val none = Page(); none.io.up = false; none.io.installed = false; assertEquals(LiveSession.NO_BRIDGE, none.begin(View.LEFT)!!.note); assertTrue(none.io.did.isEmpty())
        val late = Page(); late.io.up = false; late.io.tapSays = "the tap is too old"                  // it took longer than a tap counts
        assertTrue(late.begin(View.LEFT)!!.note!!.startsWith("The bridge is ready now")); assertEquals(listOf("bridge"), late.io.did.toList())
        val left = Page(); left.io.up = false; left.io.during = { left.wanted = false }; assertNull(left.begin(View.LEFT)); assertEquals("left meanwhile", listOf("bridge"), left.io.did.toList())
    }

    @Test fun aRefusalIsSaid() {
        val p = Page(); p.io.openSays = VhalBridge.NO_REPLY; assertEquals("The camera didn't open: no reply from the car.", p.begin(View.LEFT)!!.note)
        val gone = Page(); gone.io.openSays = VhalBridge.NOT_AVAILABLE; assertEquals(LiveSession.BRIDGE_DOWN, gone.begin(View.LEFT)!!.note)
    }

    /** Park to Drive moves the page to the floating window: it is on neither for a moment. Longer than that, it was left. */
    @Test fun aPageMayMoveButNotStayAway() {
        val timers = ArrayList<Pair<Long, () -> Unit>>(); var gone = 0
        val page = LivePage({ ms, then -> timers += ms to then }) { gone++ }
        val app = Any(); val floating = Any()
        fun fire() { timers.toList().also { timers.clear() }.forEach { it.second() } }
        page.opened(); page.on(app); fire(); assertEquals(0, gone)
        page.off(app); page.on(floating); fire(); assertEquals("moved over", 0, gone)
        page.off(app); assertTrue("not its page any more", timers.isEmpty())
        page.off(floating); page.opened(); page.on(app); fire(); assertEquals("opened again right away", 0, gone)
        page.off(app); assertEquals(LivePage.MOVE_MS, timers.single().first); fire(); assertEquals("left", 1, gone)
        page.opened(); assertEquals(LivePage.OPEN_MS, timers.single().first); fire(); assertEquals("never came up", 2, gone)
        // too fast: gone by itself, unless something else was tapped meanwhile
        var other = false; page.unless(LivePage.READ_MS) { other }; assertEquals(LivePage.READ_MS, timers.single().first); fire(); assertEquals(3, gone)
        page.unless(LivePage.READ_MS) { other }; other = true; fire(); assertEquals(3, gone)
        assertFalse(page.shown); page.on(app); assertTrue(page.shown); page.off(app); assertFalse(page.shown)
    }

    // ---- the whole thing, with its own thread ----

    private class Running(val io: Fake = Fake().apply { real = true; takes = 0 }) {
        val loop = LiveLoop(io) { io.said += it }
        fun show(v: View) = loop.show(v, GatedWrites.tap("t"))
        fun await(what: String, ms: Long = 8_000, ok: () -> Boolean) {
            val until = System.nanoTime() + ms * 1_000_000
            while (!ok()) { assertTrue("never: $what; ${io.did}; ${io.said.takeLast(3)}", System.nanoTime() < until); Thread.sleep(5) }
        }
        fun shown(v: View) = await("shown $v") { io.said.lastOrNull().let { it?.phase == Phase.SHOWN && it.view == v } }
        fun over() { await("idle") { loop.idle }; assertNull("the view is closed", io.has) }
    }

    @Test fun closingThePageClosesTheView() {
        val r = Running(); r.show(View.LEFT); r.shown(View.LEFT); r.loop.close(); r.over()
        assertEquals(State(), r.io.said.last()); assertEquals(listOf("view 2", "view 0"), r.io.did.toList())
        r.io.said.clear(); r.loop.close(); assertTrue("nothing was open: nothing is said, the turn signal may have the page", r.io.said.isEmpty())
    }

    @Test fun closingItWhileItOpensToo() {
        for (at in listOf("bridge", "view")) {
            val r = Running(); r.io.up = false; r.io.during = { if (it == at) r.loop.close() }
            r.show(View.LEFT); r.over()
        }
    }

    /** The page hears of the reverse first; the view closes right behind it. */
    @Test fun reverseClosesThePageAndTheView() {
        val r = Running(); r.show(View.LEFT); r.shown(View.LEFT); r.io.gear = R; r.over(); assertTrue(r.io.said.last().reverse); assertEquals("view 0", r.io.did.last())
    }

    /** Too fast, or no answer: how it ended is said once the picture is gone, never under it. Until then, why it is still there. */
    @Test fun nothingIsSaidUnderAPictureThatIsStillUp() {
        val r = Running(); r.show(View.LEFT); r.shown(View.LEFT); r.io.said.clear(); r.io.takes0 = false; r.io.gear = 0
        r.await("why it is still up") { r.io.said.lastOrNull()?.note == SideCamera.Left.OWED.words }
        for (s in r.io.said) if (s.phase != Phase.SHOWN) assertEquals("$s", Phase.CLOSING, s.phase)
        assertEquals("a moment is normal", State(phase = Phase.CLOSING), r.io.said.first { it.phase == Phase.CLOSING })
        // the 0 is taken, then the car takes a while
        r.io.after = SideCamera.Left.GOING; r.io.takes0 = true; r.io.closeSide("SideCamera's own watch"); Thread.sleep(700); assertEquals(Phase.CLOSING, r.io.said.last().phase)
        r.io.after = SideCamera.Left.STILL; r.await("still") { r.io.said.last().note == SideCamera.Left.STILL.words }
        r.io.after = null; r.await("the end") { r.io.said.last().phase == Phase.OFF }; assertEquals("The camera closed: Driftwood can't read the gear.", r.io.said.last().note); r.over()
        // Close meanwhile: the page goes, and a new tap starts over
        val c = Running(); c.show(View.LEFT); c.shown(View.LEFT); c.io.takes0 = false; c.io.gear = 0; c.await("closing") { c.io.said.last().phase == Phase.CLOSING }
        c.loop.close(); c.await("idle") { c.loop.idle }; assertEquals(State(), c.io.said.last()); c.io.gear = D; c.show(View.RIGHT); c.shown(View.RIGHT); c.io.takes0 = true; c.loop.close(); c.over()
        // nothing was open: at once
        val n = Running(); n.io.up = false; n.io.installed = false; n.show(View.LEFT); n.await("no bridge") { n.io.said.last().note == LiveSession.NO_BRIDGE }; assertTrue(n.io.said.none { it.phase == Phase.CLOSING })
    }

    @Test fun manyQuickTapsEndTidy() {
        val r = Running(); val rnd = java.util.Random(7)
        r.io.during = { if (rnd.nextInt(3) == 0) Thread.sleep(rnd.nextInt(20).toLong()) }
        repeat(150) {
            if (rnd.nextInt(5) == 0) r.loop.close() else r.show(View.entries[rnd.nextInt(2)])
            r.io.gear = if (rnd.nextInt(12) == 0) R else D
            Thread.sleep(rnd.nextInt(25).toLong())
        }
        r.io.gear = D; r.show(View.LEFT); r.shown(View.LEFT); assertEquals(SideCamera.Side.LEFT, r.io.has); r.loop.close(); r.over()
    }

    // ---- the page, and the turn signal's ----

    /** The page with its timers in hand. */
    private fun withPage(body: (ArrayList<() -> Unit>) -> Unit) {
        val was = LiveCamera.page; val timers = ArrayList<() -> Unit>()
        LiveCamera.page = LivePage({ _, then -> timers += then }) { LiveCamera.leave() }
        try { body(timers) } finally { LiveCamera.leave(); LiveCamera.page = was }
    }

    @Test fun delayedCloseCannotBringAFrameBackOverAWarning() = withPage {
        val say = LiveCamera::class.java.getDeclaredMethod("say", State::class.java).apply { isAccessible = true }
        for (reason in listOf(State(warned = true), State(reverse = true))) {
            LiveCamera.opens(View.LEFT)
            say.invoke(LiveCamera, reason)
            LiveCamera.left(SideCamera.Left.STILL)
            assertFalse(LiveCamera.open.value)
        }
    }

    /** A view that is over and still up: the page comes back for it, and goes with it. Closed by hand it stays away. */
    @Test fun thePageComesBackForAPictureThatStays() = withPage { timers ->
        LiveCamera.left(null); assertFalse(LiveCamera.open.value)
        LiveCamera.left(SideCamera.Left.OWED); assertTrue(LiveCamera.open.value); assertEquals(State(phase = Phase.CLOSING, note = SideCamera.Left.OWED.words, leftOver = true), LiveCamera.state.value)
        assertFalse("neither the driver's nor the signal's", LiveCamera.byHand || LiveCamera.bySignal)
        LiveCamera.left(SideCamera.Left.STILL); assertEquals(SideCamera.Left.STILL.words, LiveCamera.state.value.note)
        LiveCamera.left(null); assertFalse(LiveCamera.open.value); assertEquals(State(), LiveCamera.state.value)
        LiveCamera.left(SideCamera.Left.STILL); LiveCamera.leave(); assertFalse(LiveCamera.open.value); LiveCamera.left(null); assertFalse(LiveCamera.open.value)
        // Driftwood isn't on the screen: nothing waits for it to come back
        timers.clear(); LiveCamera.left(SideCamera.Left.STILL); timers.toList().forEach { it() }; assertFalse(LiveCamera.open.value)
        // a message that is only passing makes room for it, and comes back after it
        LiveCamera.openBySignal(View.LEFT); LiveCamera.leaveSignal("why"); assertEquals("nothing is up any more: said at once", State(note = "why", passing = true, leftOver = true), LiveCamera.state.value); assertFalse(LiveCamera.byHand || LiveCamera.bySignal)
        LiveCamera.left(SideCamera.Left.OWED); assertEquals(SideCamera.Left.OWED.words, LiveCamera.state.value.note); LiveCamera.left(SideCamera.Left.STILL); assertEquals(SideCamera.Left.STILL.words, LiveCamera.state.value.note)
        LiveCamera.left(null); assertEquals("why", LiveCamera.state.value.note); assertTrue(LiveCamera.state.value.passing); LiveCamera.openBySignal(View.RIGHT); assertTrue("the next signal opens over it", LiveCamera.bySignal); LiveCamera.leaveSignal()
        // a page that is open says it itself
        LiveCamera.opens(View.RIGHT); LiveCamera.left(SideCamera.Left.STILL); assertEquals(View.RIGHT, LiveCamera.state.value.view); LiveCamera.left(null); assertTrue(LiveCamera.open.value)
    }

    /** The signal ends as the driver taps a camera on its page: the page stays, and is the driver's, whichever comes first. */
    @Test fun aTapAsTheSignalEnds() = withPage {
        LiveCamera.openBySignal(View.LEFT); assertTrue(LiveCamera.bySignal); LiveCamera.leaveSignal(); LiveCamera.opens(View.LEFT); assertTrue(LiveCamera.open.value); assertTrue(LiveCamera.byHand)
        LiveCamera.leave(); LiveCamera.openBySignal(View.LEFT); LiveCamera.opens(View.LEFT); LiveCamera.leaveSignal(); assertTrue(LiveCamera.open.value); assertTrue(LiveCamera.byHand)
    }

    /** Driftwood's own Back closes the page where it is on the screen; else it is for the app that is. */
    @Test fun backClosesThePage() = withPage {
        assertFalse(LiveCamera.back()); LiveCamera.opens(View.LEFT); assertFalse("another app has the screen", LiveCamera.back()); assertTrue(LiveCamera.open.value)
        LiveCamera.page.on(this); assertTrue(LiveCamera.back()); assertFalse(LiveCamera.open.value); assertFalse(LiveCamera.back())
        val back = java.io.File("src/main/java/org/oceanlive/nova/icc/BackButtonService.kt").readText().substringAfter("addButton(\"back\"").substringBefore("long = ")
        assertTrue("after the sheet over it, before anything else", Regex("!QuickStrip\\.close\\(\\) && !LiveCamera\\.back\\(\\) && !InlayTest\\.back\\(\\) && !ProjectionKeys").containsMatchIn(back))
    }

    /** Whatever brings another app or Fisker's screen to the front closes the camera first: a late 0 would close a view opened there. */
    @Test fun closedBeforeSomethingElseOpens() {
        val src = java.io.File("src/main/java/org/oceanlive/nova")
        fun body(file: String, from: String, to: String) = java.io.File(src, file).readText().substringAfter(from).substringBefore(to).also { assertTrue(from, it.length < 20_000) }
        fun before(what: String, code: String, vararg later: String) { val at = code.indexOf("LiveCamera.leave()"); assertTrue(what, at >= 0); for (l in later) assertTrue("$what: $l", code.indexOf(l) > at) }
        before("Fisker's screen", body("icc/BackButtonService.kt", "private fun openFisker(", "\n    }\n"), "startMain(i)", "DriveOverlay.hide")
        before("Fisker's screen, for AUTO", body("icc/BackButtonService.kt", "private fun launchFiskerForAutomation(", "\n    }\n"), "startMain(i)")
        before("CoastPlay", body("icc/BackButtonService.kt", "private fun swap()", "\n    }\n"), "openCoastPlay()")
        val strip = body("ui/DockStrip.kt", "fun run(h: StripHost", "internal fun appName(")
        before("the strip", strip, "auto(h, parked)", "openFiPilot()", "showFisker()", "openFiskerCamera(t)"); before("an app", strip.substringAfter("ShortcutId.APP -> {"), "openApp(")
        assertTrue("if (StripRules.opensFisker(s.id)) LiveCamera.leave()" in strip)
        assertEquals("CLIMATE_AUTO FIPILOT FISKER SURROUND_VIEW VIEW_3D", org.oceanlive.nova.ui.ShortcutId.entries.filter { org.oceanlive.nova.ui.StripRules.opensFisker(it) }.joinToString(" "))
    }

    /** Any bridge, installed or answering, whatever its version; none, no cameras. */
    @Test fun whoIsOfferedTheCameras() {
        assertTrue(LiveCamera.offered(installed = true) { throw AssertionError("not asked") }); assertTrue(LiveCamera.offered(installed = false) { true }); assertFalse(LiveCamera.offered(installed = false) { false })
        withCar { car -> car.values.clear(); assertTrue("one that answers nothing else", LiveCamera.offered(false, BridgeSetup::bridgeUp)) }
        VhalBridge.resetForTest(); VhalBridge.transport = VhalBridge.Transport { throw java.io.IOException("none") }; assertFalse(LiveCamera.offered(false, BridgeSetup::bridgeUp))
    }

    /** The turn signal never takes the page from the driver, and its end leaves a page the driver has. */
    @Test fun theTurnSignalsPage() {
        assertFalse(LiveCamera.byHand || LiveCamera.bySignal)
        val opened = LiveCamera::class.java.getDeclaredField("openFlow").apply { isAccessible = true }.get(LiveCamera).let { @Suppress("UNCHECKED_CAST") (it as kotlinx.coroutines.flow.MutableStateFlow<Boolean>) }
        val state = LiveCamera::class.java.getDeclaredField("stateFlow").apply { isAccessible = true }.get(LiveCamera).let { @Suppress("UNCHECKED_CAST") (it as kotlinx.coroutines.flow.MutableStateFlow<State>) }
        try {
            state.value = State(View.LEFT, Phase.SHOWN, signal = true); opened.value = true
            assertTrue(LiveCamera.bySignal); assertFalse(LiveCamera.byHand); assertTrue(LiveCamera.shows(View.LEFT)); assertFalse(LiveCamera.shows(View.RIGHT))
            LiveCamera.leaveSignal(); assertFalse(LiveCamera.open.value); assertEquals(State(), LiveCamera.state.value)
            // a tap made it the driver's
            state.value = State(View.RIGHT, Phase.SHOWN); opened.value = true
            assertTrue(LiveCamera.byHand); LiveCamera.openBySignal(View.LEFT); LiveCamera.leaveSignal(); assertEquals(View.RIGHT, LiveCamera.state.value.view); assertTrue(LiveCamera.open.value)
        } finally { state.value = State(); opened.value = false }
    }
}
