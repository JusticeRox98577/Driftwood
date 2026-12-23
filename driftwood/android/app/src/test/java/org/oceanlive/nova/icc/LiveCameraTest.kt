package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.GatedWrites.Readings
import org.oceanlive.nova.icc.LiveCamera.Phase
import org.oceanlive.nova.icc.LiveCamera.View
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.DockShortcuts
import org.oceanlive.nova.ui.ShortcutId
import org.oceanlive.nova.ui.ShortcutPlace
import org.oceanlive.nova.ui.StripGate
import org.oceanlive.nova.ui.StripRules

/** Driftwood's own Cameras page: when it may show, in which order it asks, and that it always gives everything back. */
class LiveCameraTest {
    @After fun tearDown() { VhalBridge.resetForTest(); GatedWrites.resetForTest(); SideCamera.resetForTest() }

    private companion object { const val P = 1; const val N = 2; const val R = 3; const val D = 4 }
    private fun readings(sig: Int? = D, kmh: Double? = 5.0, valid: Int? = 1, speedValid: Int? = 1, hu: Gear? = null, flash: Int? = 0) =
        Readings(flash, sig, valid, kmh, speedValid, hu, false)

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
        assertTrue(GatedWrites.camera("ICC_VIEWREQ", 2, GatedWrites.tap("t"), "t") is VhalBridge.Result.Err)     // the old shortcut: Park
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

    // ---- the view's life (icc/SideCamera.kt) ----

    private fun FakeCar.openLive(side: SideCamera.Side) = SideCamera.pressLive(side, GatedWrites.tap("test"))

    @Test fun aLiveViewStaysInDriveAndClosesAboveSixteen() = withCar { car ->
        assertNull(car.openLive(SideCamera.Side.LEFT)); assertTrue(SideCamera.live); car.sent.clear()
        car.drive(D, 12.0); repeat(5) { SideCamera.look() }
        assertTrue("D at walking pace", car.sets.isEmpty()); assertEquals(SideCamera.Side.LEFT, SideCamera.showing)
        car.drive(D, 17.0); SideCamera.look(); assertTrue("one odd reading", car.sets.isEmpty())
        SideCamera.look()
        assertEquals(listOf("$view 0"), car.sets); assertNull(SideCamera.showing); assertFalse(SideCamera.live)
    }

    @Test fun aLiveViewClosesInReverseAndWithThePage() {
        withCar { car ->
            car.openLive(SideCamera.Side.RIGHT); car.sent.clear(); car.drive(R, 1.0)
            repeat(2) { SideCamera.look() }
            assertEquals(listOf("$view 0"), car.sets)
        }
        withCar { car ->
            car.openLive(SideCamera.Side.RIGHT); car.sent.clear(); car.drive(D, 5.0)
            SideCamera.closeLive("test"); assertEquals(listOf("$view 0"), car.sets); assertNull(SideCamera.showing)
            SideCamera.closeLive("test"); assertEquals("once", 1, car.sets.size)
        }
    }

    /** The dock's Left camera is still Park only: a view it opened isn't kept by the looser rule, nor closed by the page. */
    @Test fun theDocksViewKeepsItsOwnRule() = withCar { car ->
        car.openLive(SideCamera.Side.LEFT); SideCamera.closeLive("t")
        SideCamera.press(SideCamera.Side.LEFT, GatedWrites.tap("t")) { }
        assertFalse(SideCamera.live); car.sent.clear()
        SideCamera.closeLive("not the page's"); assertTrue(car.sets.isEmpty())
        car.drive(D, 5.0); repeat(2) { SideCamera.look() }
        assertEquals(listOf("$view 0"), car.sets)
    }

    @Test fun whatWasOpenIsSavedForARestart() = withCar { car ->
        var saved: String? = null
        SideCamera.save = { saved = it; true }
        car.openLive(SideCamera.Side.RIGHT); assertEquals("3", saved)
        SideCamera.closeLive("t"); assertNull(saved)
    }

    // ---- a showing, step by step ----

    private class Fake : LiveSession.Io {
        val did = java.util.concurrent.CopyOnWriteArrayList<String>(); val said = java.util.concurrent.CopyOnWriteArrayList<LiveCamera.State>()
        @Volatile var clock = 100_000L; @Volatile var up = true
        var installed = true; var starts = true; var real = false
        @Volatile var gear = D; @Volatile var kmh = 5.0; @Volatile var status: Int? = null; @Volatile var follows = true
        var startSays: String? = null; var openSays: String? = null; var tapSays: String? = null
        @Volatile var showing: SideCamera.Side? = null
        @Volatile var pic = 0L; @Volatile var conn = true; var behind: Long? = 80; var gate: () -> Boolean = { false }
        /** Runs inside a call, to change the car while the session waits for it. */
        var during: (String) -> Unit = {}
        override fun now() = if (real) System.nanoTime() / 1_000_000 else clock
        override fun bridgeUp() = up
        override fun bridgeInstalled() = installed
        override fun startBridge(): Boolean { did += "bridge"; during("bridge"); up = starts; return starts }
        override fun bridgeVersion() = "2 test"
        var cannot: String? = null
        override fun cameraProblem() = cannot
        override fun tapReason(token: GatedWrites.Token) = tapSays
        override fun readings() = Readings(0, gear, 1, kmh, 1, null, false)
        override fun viewStatus() = status
        override fun openSide(side: SideCamera.Side, token: GatedWrites.Token): String? {
            did += "view ${side.value}"; during("view")
            if (openSays == null) { showing = side; if (follows) status = side.value }
            return openSays
        }
        override fun sideShowing() = showing
        override fun closeSide(why: String) { if (showing != null) did += "view 0"; showing = null }
        @Volatile var holding = false
        override fun startCamera(type: CameraBridge.Type, still: () -> Boolean): String? {
            if (!still()) return CameraHold.GIVEN_UP
            holding = true; did += "start ${type.code}"; during("start"); return startSays
        }
        override fun probe(still: () -> Boolean): String? { if (!still()) return CameraHold.GIVEN_UP; holding = true; did += "probe"; during("probe"); return "OK frames=1" }
        override fun releaseCamera() { if (holding) did += "stop"; holding = false; abortWait() }
        /** Waits like the real bridge: until [CountDownLatch] opens, or [abortWait]. */
        @Volatile private var waiting: java.util.concurrent.CountDownLatch? = null
        fun hang(seconds: Long = 8) { val l = java.util.concurrent.CountDownLatch(1); waiting = l; did += "hangs"; l.await(seconds, java.util.concurrent.TimeUnit.SECONDS) }
        override fun abortWait() { waiting?.countDown() }
        override fun clear() { if (did.lastOrNull() != "clear") did += "clear" }
        override fun log(line: String) {}
        override fun sleep(ms: Long) { clock += ms }
        override fun frames(mayDraw: () -> Boolean): LiveSession.Frames { gate = mayDraw; return object : LiveSession.Frames {
            override val lastAt get() = pic
            override val connected get() = conn
            override val width = 920; override val height = 512
            override val behindMs get() = behind
            override fun summary() = ""
            override fun settle() { settling() }
            override fun close() { settling(); did += "disconnect" }
        } }
        /** A picture that is still being drawn is finished here. */
        @Volatile var settling: () -> Unit = {}
        fun acts() = did.filter { it != "clear" }
    }
    private class Showing(val io: Fake = Fake()) {
        val s = LiveSession(io) { io.said += it }
        var wanted = true
        fun begin(v: View) = s.begin(v, GatedWrites.tap("t")) { wanted }
        /** Lets [ms] go by, with a new picture before every look (drawn if it may be) when [pictures]. */
        fun run(ms: Long, pictures: Boolean = true): LiveCamera.State? {
            for (i in 0 until ms / 100) {
                io.clock += 100
                if (pictures && io.gate()) io.pic = io.clock - 10
                if (io.clock % LiveSession.LOOK_MS == 0L) s.look()?.let { return it }
                if (io.clock % LiveSession.TICK_MS == 0L) s.tick { wanted }?.let { return it }
            }
            return null
        }
        val now get() = io.said.last()
        fun end(n: Int = s.showing) = s.giveBack(n, "t")
    }

    @Test fun theViewIsAskedForBeforeTheCameraIsOpened() {
        val c = Showing(); assertNull(c.begin(View.LEFT))
        assertEquals(listOf("view 2", "start 1"), c.io.acts()); assertEquals(Phase.WAITING, c.now.phase)
        assertNull(c.run(1_000)); assertEquals(LiveCamera.State(View.LEFT, Phase.LIVE, null, 920, 512), c.now)
        c.io.did.clear(); assertNull(c.begin(View.RIGHT))
        assertEquals("the same service: only the view changes", listOf("clear", "view 3"), c.io.did.toList())
        c.run(600); c.io.did.clear(); assertNull(c.begin(View.REAR))
        assertEquals("the old picture goes first", listOf("clear", "view 0", "disconnect", "stop", "start 0"), c.io.did.toList())
        c.io.did.clear(); c.end()
        assertEquals(listOf("disconnect", "clear", "stop"), c.io.did.toList())
    }

    @Test fun surroundAsksForNoViewAndAViewAfterItStartsOver() {
        val c = Showing(); c.begin(View.SURROUND); assertEquals(listOf("start 1"), c.io.acts())
        c.run(1_000, pictures = false); c.io.did.clear(); c.begin(View.LEFT)
        assertEquals("no picture without a view: started again behind it", listOf("view 2", "disconnect", "stop", "start 1"), c.io.acts())
        val shows = Showing(); shows.begin(View.SURROUND); shows.run(1_000); shows.io.did.clear(); shows.begin(View.LEFT)
        assertEquals("it has pictures: they go on", listOf("view 2"), shows.io.acts())
    }

    @Test fun reverseEndsItAtTheNextLookAndGivesTheCameraBackBeforeTheView() {
        val c = Showing(); c.begin(View.LEFT); c.run(1_000); c.io.gear = R; c.io.did.clear()
        val end = c.run(LiveSession.LOOK_MS)!!
        assertTrue(end.reverse); assertEquals(Phase.OFF, end.phase)
        c.end(); assertEquals(listOf("disconnect", "clear", "stop", "view 0"), c.io.did.toList())
        assertFalse("nothing is drawn any more", c.io.gate())
        val again = Showing(); again.io.gear = R
        assertTrue(again.begin(View.REAR)!!.reverse); assertTrue("not even opened", again.io.acts().isEmpty())
    }

    /** The gear changes while the bridge is still opening the camera: the guard ends it, and the late answer opens nothing. */
    @Test fun reverseWhileTheCameraIsBeingOpened() {
        val c = Showing()
        c.io.during = { if (it == "start") { c.io.gear = R; assertTrue(c.s.look()!!.reverse); c.end() } }
        assertNull(c.begin(View.LEFT))
        assertEquals("no pictures are fetched after it", listOf("view 2", "start 1", "stop", "view 0"), c.io.acts())
        c.s.tick { true }; assertFalse(c.io.gate()); assertFalse(c.io.holding)
    }

    @Test fun tooFastEndsItAfterTwoLooks() {
        val c = Showing(); c.begin(View.SURROUND); c.run(900)
        c.io.kmh = 20.0; assertNull(c.run(300)); c.io.kmh = 5.0; assertNull("one odd reading", c.run(2_100))
        c.io.kmh = 20.0; assertEquals(LiveSession.TOO_FAST, c.run(600)!!.note)
        val fast = Showing(); fast.io.kmh = 15.0
        assertEquals(LiveSession.TOO_FAST, fast.begin(View.LEFT)!!.note); assertTrue(fast.io.acts().isEmpty())
    }

    /** A picture that stopped moving would look like the world standing still. */
    @Test fun aStoppedPictureIsTakenOffTheScreen() {
        val c = Showing(); c.begin(View.LEFT); c.run(1_000); c.io.did.clear()
        assertNull(c.run(800, pictures = false)); assertTrue(c.io.did.isEmpty()); assertEquals(Phase.LIVE, c.now.phase)
        assertNull(c.run(400, pictures = false)); assertEquals(listOf("clear"), c.io.did.toList()); assertEquals(Phase.WAITING, c.now.phase); assertNull(c.now.note)
        assertNull(c.run(6_000, pictures = false)); assertEquals(LiveSession.NO_PICTURE, c.now.note)
        assertNull(c.run(400)); assertEquals("it comes back by itself", Phase.LIVE, c.now.phase)
    }

    @Test fun theBridgeIsAskedAgainWhenItsPicturesGoAway() {
        val c = Showing(); c.begin(View.SURROUND); c.run(1_000); c.io.did.clear(); c.io.conn = false
        assertNull(c.run(60_000, pictures = false))
        assertEquals("a few times, not for ever", List(LiveSession.MAX_RESTARTS) { "start 1" }, c.io.acts())
    }

    @Test fun theOtherSidesPictureIsNeverPassedOffAsThisOne() {
        val c = Showing(); c.begin(View.LEFT); c.run(1_000); c.io.follows = false; c.io.said.clear()
        c.begin(View.RIGHT); val before = c.io.pic                                   // the car stays on the left
        c.run(1_900); assertEquals("not drawn while the car may still change over", before, c.io.pic)
        assertTrue(c.io.said.none { it.phase == Phase.LIVE })
        c.run(1_000); assertEquals(Phase.LIVE, c.now.phase); assertTrue(c.now.doubt); assertTrue(c.now.note!!, c.now.note!!.contains("this is the left side"))
        c.io.status = null; c.run(600); assertTrue("a status that can't be read takes no warning back", c.now.note!!.contains("this is the left side"))
        assertTrue("never without the warning", c.io.said.filter { it.phase == Phase.LIVE }.all { it.doubt })
        c.io.status = 3; c.run(600); assertNull(c.now.note); assertFalse(c.now.doubt)
        c.io.status = 0; c.run(600); assertNull("a value that says nothing about sides", c.now.note)
    }

    /** The car never says which side it shows: the pictures come, but not under the new side's name. */
    @Test fun anUnconfirmedSideIsShownAsThat() {
        for (says in listOf(null, 0, 7)) {
            val c = Showing(); c.begin(View.LEFT); c.run(1_000); c.io.follows = false; c.io.status = says; c.io.said.clear()
            c.begin(View.RIGHT); c.run(3_000)
            assertEquals(Phase.LIVE, c.now.phase); assertEquals("$says", LiveSession.UNSURE, c.now.note); assertTrue(c.now.doubt)
        }
        val first = Showing(); first.io.follows = false; first.begin(View.RIGHT); first.run(1_000)
        assertNull("no earlier picture it could be", first.now.note)
    }

    /** A picture that was being drawn while another view was tapped: finished first, then cleared, never the other way round. */
    @Test fun aPictureBeingDrawnDoesntOutliveItsView() {
        for (next in listOf(View.RIGHT, View.REAR)) {
            val c = Showing(); c.begin(View.LEFT); c.run(1_000); c.io.did.clear()
            c.io.settling = { c.io.settling = {}; c.io.did += "drawn" }
            c.begin(next); assertEquals("$next: ${c.io.did}", listOf("drawn", "clear"), c.io.did.take(2))
            assertFalse(c.io.did.drop(2).contains("drawn"))
        }
    }

    /** An end that was found for an earlier showing, but arrives late, leaves the next one alone. */
    @Test fun aLateEndDoesntTouchTheNextShowing() {
        val c = Showing(); c.begin(View.LEFT); c.run(1_000); val old = c.s.showing; c.end()
        c.begin(View.REAR); c.run(1_000); c.io.did.clear()
        c.end(old); assertTrue(c.io.did.isEmpty()); assertTrue(c.io.gate()); assertTrue(c.io.holding)
    }

    /** A start that failed, or was given up for another view, leaves nothing behind that the next one takes for running. */
    @Test fun aViewAfterAFailedStartStartsTheCameraAgain() {
        val c = Showing(); c.io.startSays = LiveSession.BRIDGE_DOWN
        c.io.during = { if (it == "start") c.wanted = false }                        // another view tapped meanwhile
        assertNull(c.begin(View.LEFT)); c.wanted = true; c.io.startSays = null; c.io.during = {}; c.io.did.clear()
        assertNull(c.begin(View.RIGHT)); assertEquals(listOf("view 3", "stop", "start 1"), c.io.acts())
        c.run(3_000); assertEquals(Phase.LIVE, c.now.phase)
    }

    @Test fun aRestartIsntSentAfterThePageWasLeft() {
        val c = Showing(); c.begin(View.SURROUND); c.run(1_000); c.io.did.clear(); c.io.conn = false; c.wanted = false
        c.run(20_000, pictures = false); assertTrue(c.io.acts().toString(), c.io.acts().isEmpty())
    }

    /** SideCamera's own watch closed it a moment earlier: the page gives the real reason, not "tap again". */
    @Test fun aViewClosedForTheSpeedSaysSo() {
        val c = Showing(); c.begin(View.LEFT); c.run(900); c.io.kmh = 15.9; c.io.showing = null
        assertEquals(LiveSession.TOO_FAST, c.run(600)!!.note)
    }

    @Test fun aLatePictureSaysSo() {
        val c = Showing(); c.io.behind = 1_250; c.begin(View.REAR); c.run(600)
        assertEquals("The picture is 1.2 seconds behind", c.now.note)
    }

    @Test fun theBridgeIsStartedWhenItIsntRunning() {
        val c = Showing(); c.io.up = false; assertNull(c.begin(View.LEFT)); assertEquals(listOf("bridge", "view 2", "start 1"), c.io.acts())
        val dead = Showing(); dead.io.up = false; dead.io.starts = false
        assertEquals(LiveSession.BRIDGE_DOWN, dead.begin(View.LEFT)!!.note)
        val none = Showing(); none.io.up = false; none.io.installed = false
        assertEquals(LiveSession.NO_BRIDGE, none.begin(View.LEFT)!!.note); assertTrue(none.io.acts().isEmpty())
        for (v in View.entries) {                                                    // it took longer than a tap counts
            val late = Showing(); late.io.up = false; late.io.tapSays = "the tap is too old"
            assertTrue(late.begin(v)!!.note!!.startsWith("The bridge is ready now")); assertEquals(listOf("bridge"), late.io.acts())
        }
    }

    /** A bridge from before the cameras: the car isn't asked for anything. */
    @Test fun aBridgeWithoutCamerasIsLeftAlone() {
        val c = Showing(); c.io.cannot = CameraBridge.NO_CAMERAS
        for (v in View.entries) assertEquals(CameraBridge.NO_CAMERAS, c.begin(v)!!.note)
        assertEquals(CameraBridge.NO_CAMERAS, c.s.test(GatedWrites.tap("t")) { true }!!.note)
        assertTrue(c.io.acts().isEmpty())
    }

    /** The page is left while the bridge is starting, or while the view is being asked for: nothing more is opened. */
    @Test fun aPageThatWasLeftOpensNothing() {
        for (at in listOf("bridge", "view")) {
            val c = Showing(); c.io.up = false; c.io.during = { if (it == at) c.wanted = false }
            assertNull(c.begin(View.LEFT)); assertTrue(at, c.io.acts().none { it.startsWith("start") })
            c.end(); assertNull(c.io.showing)
        }
    }

    @Test fun problemsAreSaidAndLeaveNothingOpen() {
        val c = Showing(); c.io.startSays = LiveSession.BRIDGE_DOWN
        assertEquals(LiveSession.BRIDGE_DOWN, c.begin(View.LEFT)!!.note)
        c.end(); assertEquals("a start without an answer is still stopped", listOf("view 2", "start 1", "stop", "view 0"), c.io.acts())
        val closed = Showing(); closed.begin(View.LEFT); closed.io.showing = null
        assertEquals(LiveSession.VIEW_CLOSED, closed.run(1_000)!!.note)
        val blind = Showing(); blind.begin(View.REAR); blind.run(600); blind.io.gear = 0
        assertTrue(blind.run(900)!!.note!!.startsWith("The camera closed:"))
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
    }

    // ---- the camera test ----

    @Test fun theTestAsksForAViewThenTakesOnePicture() {
        val c = Showing(); c.io.gear = P; c.io.kmh = 0.0; c.io.status = 0
        val end = c.s.test(GatedWrites.tap("t")) { true }!!
        assertEquals("Bridge: 2 test\nBefore: the car shows view 0\nLeft view: asked for\nAfter: the car shows view 2\nPicture: OK frames=1", end.report)
        c.end(); assertEquals(listOf("view 2", "probe", "stop", "view 0"), c.io.acts())
        val moving = Showing(); assertTrue(moving.s.test(GatedWrites.tap("t")) { true }!!.note!!.contains("for Park")); assertTrue(moving.io.acts().isEmpty())
    }

    @Test fun theTestEndsInReverse() {
        val c = Showing(); c.io.gear = P; c.io.kmh = 0.0
        c.io.during = { if (it == "probe") { c.io.gear = R; assertTrue(c.s.look()!!.reverse); c.end() } }
        assertNull(c.s.test(GatedWrites.tap("t")) { true }); assertFalse(c.io.holding); assertNull(c.io.showing)
    }

    // ---- the whole thing, with its own threads ----

    private class Running(val io: Fake = Fake().apply { real = true }) {
        val loop = LiveLoop(io) { io.said += it }
        fun show(v: View?) = loop.show(v, GatedWrites.tap("t"))
        fun await(what: String, ms: Long = 8_000, ok: () -> Boolean) {
            val until = System.nanoTime() + ms * 1_000_000
            while (!ok()) { assertTrue("never: $what; ${io.did}; ${io.said.takeLast(3)}", System.nanoTime() < until); if (io.gate()) io.pic = io.now(); Thread.sleep(5) }
        }
        fun live(v: View) = await("live $v") { io.said.lastOrNull().let { it?.phase == Phase.LIVE && it.view == v } }
        fun over() { await("idle") { loop.idle }; assertFalse("the camera is given back", io.holding); assertNull("the view is closed", io.showing); assertFalse(io.gate()) }
    }

    @Test fun closingThePageGivesEverythingBack() {
        val r = Running(); r.show(View.LEFT); r.live(View.LEFT); r.loop.close(); r.over()
        assertEquals(LiveCamera.State(), r.io.said.last())
    }

    @Test fun closingItWhileItOpensToo() {
        for (at in listOf("bridge", "view", "start")) {
            val r = Running(); r.io.up = false; r.io.during = { if (it == at) r.loop.close() }
            r.show(View.LEFT); r.over()
        }
    }

    @Test fun reverseIsHeardWhileTheCameraKeepsTheWorkerWaiting() {
        val r = Running(); r.io.during = { if (it == "start") r.io.hang() }
        r.show(View.REAR); r.await("it waits") { "hangs" in r.io.did }
        r.io.gear = R
        r.await("the page hears of the reverse and the camera is stopped", 2_000) { r.io.said.last().reverse && "stop" in r.io.did }
        r.over(); assertTrue(r.io.said.last().reverse)
    }

    /** Closing it doesn't wait for the bridge's answer either: the car may go into reverse the next moment. */
    @Test fun closingIsntHeldUpByAWaitingBridge() {
        for (test in listOf(false, true)) {
            val r = Running(); if (test) { r.io.gear = P; r.io.kmh = 0.0 }
            r.io.during = { if (it == "start" || it == "probe") r.io.hang() }
            r.show(if (test) null else View.LEFT); r.await("it waits") { "hangs" in r.io.did }
            r.loop.close(); r.await("given back", 2_000) { !r.io.holding && r.io.showing == null }; r.over()
        }
    }

    @Test fun changingViewsAndReopeningEndWithTheLastOne() {
        val r = Running(); r.show(View.LEFT); r.live(View.LEFT); r.show(View.RIGHT); r.show(View.REAR); r.live(View.REAR)
        r.loop.close(); r.show(View.SURROUND); r.live(View.SURROUND)
        assertTrue(r.io.holding); r.loop.close(); r.over()
    }

    /** The new view starts at once, and is judged by its own rule: the test's Park rule never ends it. */
    @Test fun aViewTappedDuringTheTestReplacesIt() {
        val r = Running(); r.io.gear = P; r.io.kmh = 0.0
        r.io.during = { if (it == "probe") r.io.hang() }
        r.show(null); r.await("the test waits") { "hangs" in r.io.did }
        r.show(View.RIGHT); r.io.gear = D; r.io.kmh = 5.0
        r.await("live", 3_000) { r.io.said.last().let { it.phase == Phase.LIVE && it.view == View.RIGHT } }
        Thread.sleep(900)
        assertEquals("the test's end doesn't close it", SideCamera.Side.RIGHT, r.io.showing); assertTrue(r.io.said.none { it.report != null || it.note?.contains("Park") == true })
        assertTrue("the test's camera was given back first", r.io.did.indexOf("stop") in 0 until r.io.did.indexOf("start 1"))
        r.loop.close(); r.over()
    }

    @Test fun manyQuickTapsEndTidy() {
        val r = Running(); val rnd = java.util.Random(7)
        r.io.during = { if (rnd.nextInt(3) == 0) Thread.sleep(rnd.nextInt(20).toLong()) }
        repeat(150) {
            when (rnd.nextInt(6)) { 0 -> r.loop.close(); 1 -> r.show(null); else -> r.show(View.entries[rnd.nextInt(4)]) }
            r.io.gear = if (rnd.nextInt(12) == 0) R else D
            Thread.sleep(rnd.nextInt(25).toLong())
        }
        r.io.gear = D; r.show(View.LEFT); r.live(View.LEFT); r.loop.close(); r.over()
    }

    @Test fun theDockButtonIsOnTheCarOnlyAndNotParkOnly() {
        assertTrue(ShortcutId.CAMERAS in DockShortcuts.available(ShortcutPlace(fisker = true)))
        assertTrue("with Fisker's app switched off too", ShortcutId.CAMERAS in DockShortcuts.available(ShortcutPlace(fisker = false, car = true)))
        assertFalse(ShortcutId.CAMERAS in DockShortcuts.available(ShortcutPlace(fisker = false)))
        assertEquals(StripGate.RUN, StripRules.gate(ShortcutId.CAMERAS, parked = false))
        assertEquals("the old ones stay Park only", StripGate.PARK_ONLY, StripRules.gate(ShortcutId.LEFT_CAMERA, parked = false))
    }
}
