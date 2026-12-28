package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.CarButtons.Action
import java.io.File

/**
 * The volume roller end to end, without Android: key 287 / 288 through CarKeys.Path (what CarButtonsRunner.onKey runs
 * for MainActivity, the driving overlay's CarKeyFrame and the car keys service), then AmpVolume.step through the real
 * VhalBridge.writeVolume on a fake bridge: exactly one SETI ICC_MAIVOLSET per press.
 */
class CarKeysPathTest {
    private val setId = 557843777
    private val statusId = 557842824
    private val sent = mutableListOf<String>()
    private val logs = mutableListOf<String>()
    private var clock = 1_000_000L
    private var level = 10
    private var up = true
    private var on = true
    private var cfg = CarKeys.Config()
    private val steps = mutableListOf<AmpVolume.Step>()
    private var pending: Int? = null
    private var pendingAt = 0L

    private val sets get() = sent.filter { it.startsWith("SET") }

    /** What CarButtonsRunner.volume does with a step (pending kept for the next one). */
    private fun volume(dir: Int) {
        val s = AmpVolume.step(dir, pending, clock - pendingAt, VhalBridge.available(),
            read = { VhalBridge.read(AmpVolume.STATUS) }, write = { VhalBridge.writeVolume(it) })
        steps += s
        if (s is AmpVolume.Step.Sent) { pending = s.value; pendingAt = clock } else pending = null
    }

    private val path = CarKeys.Path(
        enabled = { on },
        config = { cfg },
        mediaToInApp = { false },
        log = { logs += it },
        fire = { _, a, _ ->
            when (a) {
                Action.VOLUME_UP -> volume(+1)
                Action.VOLUME_DOWN -> volume(-1)
                else -> {}
            }
        },
    )

    @Before fun setUp() {
        VhalBridge.resetForTest()
        VhalBridge.now = { clock }
        VhalBridge.sleep = { clock += it }
        VhalBridge.transport = VhalBridge.Transport { line ->
            if (!up) throw java.net.ConnectException("refused")
            sent += line
            when {
                line.startsWith("GETI $statusId") -> "OK $level"
                line.startsWith("SETI $setId ") -> { level = line.substringAfterLast(' ').toInt(); "OK" }
                else -> "OK 0"
            }
        }
    }

    @After fun tearDown() = VhalBridge.resetForTest()

    private fun press(code: Int, where: String = "MainActivity"): Pair<Boolean, Boolean> {
        val d = path.on(where, code, down = true, repeatCount = 0)
        clock += 120
        val u = path.on(where, code, down = false, repeatCount = 0)
        clock += 3_000                       // past CarButtons.PENDING_MS: the next press rereads the car
        return d to u
    }

    @Test fun volumeRollerUpSendsOneStep() {
        for (where in listOf("MainActivity", "drive overlay", "car keys service")) {
            sent.clear(); steps.clear(); level = 10
            assertEquals(true to true, press(CarKeys.VOLUME_UP, where))           // down and up both taken
            assertEquals(where, listOf("SETI $setId 11"), sets)
            assertEquals(listOf<AmpVolume.Step>(AmpVolume.Step.Sent(11)), steps)
        }
    }

    @Test fun volumeRollerDownSendsOneStep() {
        assertEquals(true to true, press(CarKeys.VOLUME_DOWN))
        assertEquals(listOf("SETI $setId 9"), sets)
        assertEquals(9, level)
    }

    @Test fun pressesInARowStepFromTheCar() {
        press(287); press(287); press(288)
        assertEquals(listOf("SETI $setId 11", "SETI $setId 12", "SETI $setId 11"), sets)
    }

    @Test fun heldRollerRepeatsStepSmoothly() {
        assertTrue(path.on("MainActivity", 287, true, 0))
        clock += 400; assertTrue(path.on("MainActivity", 287, true, 1))
        clock += 50; assertTrue(path.on("MainActivity", 287, true, 2))
        assertTrue(path.on("MainActivity", 287, false, 0))
        assertEquals(listOf("SETI $setId 11", "SETI $setId 12", "SETI $setId 13"), sets)
    }

    @Test fun everyStageIsLogged() {
        press(287)
        assertTrue(logs.joinToString("\n"), logs.any { it.startsWith("received key 287 (down) from MainActivity") })
        assertTrue(logs.any { it.startsWith("decision key 287: CONSUME -> VOLUME_UP") })
        assertTrue(logs.any { it.startsWith("action key 287: VOLUME_UP") })
        assertTrue(logs.any { it.startsWith("key 287 up: taken") })
    }

    @Test fun switchedOffOrUnmappedNothingIsSent() {
        on = false
        assertEquals(false to false, press(287))
        assertTrue(logs.any { it.contains("is off") })
        on = true
        cfg = cfg.with(287, Action.NOTHING)
        assertEquals(false to false, press(287))
        assertEquals(false to false, press(301))
        assertTrue(sets.isEmpty())
    }

    @Test fun bridgeDropMidStepIsAFailureNotAndroidVolume() {
        assertTrue(VhalBridge.available())                 // the probe answered
        up = false
        press(287)
        assertEquals(listOf<AmpVolume.Step>(AmpVolume.Step.Failed("bridge not answering")), steps)
        assertTrue(sets.isEmpty())
    }

    @Test fun noBridgeAtAllFallsBackToAndroid() {
        up = false
        press(287)
        assertEquals(listOf<AmpVolume.Step>(AmpVolume.Step.Android), steps)
    }

    @Test fun unreadStatusSendsNothing() {
        VhalBridge.transport = VhalBridge.Transport { line -> sent += line; if (line.startsWith("GETI $statusId")) "ERR no value" else "OK 0" }
        press(287)
        assertEquals(listOf<AmpVolume.Step>(AmpVolume.Step.Shown(AmpVolume.Plan.NotRead)), steps)
        assertTrue(sets.isEmpty())
    }

    // ---- the windows the keys can reach ----

    private fun src(rel: String) = listOf(File("src/main/$rel"), File("app/src/main/$rel")).first { it.exists() }.readText()

    @Test fun carKeysServiceAsksForKeyFiltering() {
        val xml = src("res/xml/car_keys_service.xml")
        assertTrue(xml.contains("android:canRequestFilterKeyEvents=\"true\""))
        assertTrue(xml.contains("flagRequestFilterKeyEvents"))
        val svc = src("java/org/oceanlive/nova/icc/CarKeysService.kt")
        assertTrue(svc.contains("FLAG_REQUEST_FILTER_KEY_EVENTS"))
        assertTrue(svc.contains("override fun onKeyEvent"))
    }

    @Test fun drivingOverlayWindowForwardsKeys() {
        // the overlay is a focusable window with no activity: the car's injected keys land on its root view
        val o = src("java/org/oceanlive/nova/icc/DriveOverlay.kt")
        assertTrue(o.contains("CarKeyFrame(ctx"))
        assertTrue(o.contains("wm.addView(f, lp)"))
        assertFalse(o.contains("wm.addView(v, lp)"))
        val f = src("java/org/oceanlive/nova/icc/CarKeyFrame.kt")
        assertTrue(f.contains("override fun dispatchKeyEvent") && f.contains("CarButtonsRunner.onKey"))
    }

    @Test fun leftPadInnerAndOuterAreNextAndPrevious() {
        // seen on the car: the left steering pad's inner / outer buttons arrive as 286 / 284
        assertEquals(CarButtons.Action.NEXT_TRACK, CarKeys.DEFAULTS[286])
        assertEquals(CarButtons.Action.PREVIOUS_TRACK, CarKeys.DEFAULTS[284])
        assertEquals(CarButtons.Action.PREVIOUS_TRACK, CarKeys.DEFAULTS[285])   // seen 2026-12-19
        // the track buttons go to the playing session first, Bluetooth breaking ties; a stopped one gets nothing
        assertTrue(CarButtons.sessionScore(3, "com.android.bluetooth") > CarButtons.sessionScore(3, "org.videolan.vlc"))
        assertTrue(CarButtons.sessionScore(3, "x") > CarButtons.sessionScore(2, "com.android.bluetooth"))
        assertEquals(0, CarButtons.sessionScore(1, "com.android.bluetooth"))
        assertEquals(0, CarButtons.sessionScore(null, null))
    }

    /** The track keys go to what plays, and among what is paused to the app on screen, never to a paused phone. */
    @Test fun trackKeysGoToTheAppThatPlays() {
        val music = "com.apple.android.music"; val phone = "com.android.bluetooth"
        fun s(state: Int?, pkg: String, front: Boolean = false, titled: Boolean = true) = CarButtons.sessionScore(state, pkg, front, titled)
        assertTrue(s(3, music, front = true) > s(2, phone))
        // between two songs (buffering, skipping to the next) it is still the one: a quick second "next" stays with it
        for (between in listOf(6, 8, 9, 10, 11)) assertTrue("$between", s(between, music, front = true) > s(2, phone) && s(between, music) > s(2, phone))
        assertTrue(s(2, music, front = true) > s(2, phone))                 // both paused: the app on screen
        assertEquals(s(2, phone), s(2, music))                              // a map on screen, and nobody knows who played: Android's order
        assertTrue(s(3, phone) > s(2, music, front = true))                 // what is heard comes first
        assertTrue(s(3, music, front = true) > s(3, phone))
        // AutoKit always says it plays, also with nothing on
        assertTrue(s(3, "cn.manstep.phonemirrorBox", titled = false) < s(3, music) && s(3, "cn.manstep.phonemirrorBox", titled = false) < s(2, music, front = true))
        assertTrue(s(3, "cn.manstep.phonemirrorBox", titled = false) > s(2, phone))
        assertEquals(0, s(1, music, front = true)); assertEquals(0, s(7, phone))
    }

    /** A report must show which player got the press, what it was told, and what the others said; and play on the wheel is the screen's play. */
    @Test fun theLogSaysWhoGotATrackButton() {
        val players = listOf("com.apple.android.music" to 2, "com.android.bluetooth" to 3, "x" to null)
        assertEquals("media 85: pause -> com.android.bluetooth (com.apple.android.music 2, com.android.bluetooth 3, x -)",
            CarButtons.mediaLine(85, "pause", "com.android.bluetooth", players))
        assertEquals("media 85: media key -> Android", CarButtons.mediaLine(85, "media key", null, emptyList()))
        val runner = src("java/org/oceanlive/nova/icc/CarButtonsRunner.kt")
        assertTrue(runner.contains("Media.playOn(m)") && !runner.contains("t.play()"))
        // sent by the owner with the Media sources check only, never kept in the Drive log's file
        assertTrue(src("java/org/oceanlive/nova/ui/AdbScreen.kt").contains("CarButtonsRunner.lastNotes()") && !runner.contains("DriveLog.add(CarButtons.mediaLine"))
        assertTrue(src("java/org/oceanlive/nova/media/Media.kt").substringAfter("fun playOn(").substringBefore("fun playPause").contains("BluetoothAudio.play()"))
    }

    /** A map in front: the wheel pauses Apple Music, and the next press is still about Apple Music, not about a paused phone. */
    @Test fun afterAPauseTheKeysStayWithTheSameApp() {
        class App(val pkg: String, var state: Int?, val titled: Boolean = true)
        var last: String? = null
        fun press(front: String, vararg apps: App, over: Int = 0): String? =
            CarButtons.bestSession(apps.map { a -> CarButtons.Session(a.pkg, a.state, a.pkg == front, a.pkg == last) { a.titled } }, over)?.let { apps[it].pkg }?.also { last = it }
        val map = "com.google.android.apps.maps"; val nova = "org.oceanlive.nova"
        for (front in listOf(map, nova)) for (order in listOf(true, false)) {
            val music = App("com.apple.android.music", 3); val phone = App("com.android.bluetooth", 2)
            fun go() = if (order) press(front, music, phone) else press(front, phone, music)
            last = null
            assertEquals(music.pkg, go())
            music.state = 2                                                 // paused by that press: play, next and previous
            repeat(3) { assertEquals(music.pkg, go()) }
            // it says "none" or "stopped" for a moment, or has said nothing yet
            for (s in listOf(0, 1, null)) { music.state = s; assertEquals("$s", music.pkg, go()) }
            // the phone starts to play: it is about the phone now, and stays so once that is paused
            music.state = 2; phone.state = 3
            assertEquals(phone.pkg, go()); phone.state = 2; assertEquals(phone.pkg, go())
        }
        val music = App("com.apple.android.music", 2); val phone = App("com.android.bluetooth", 2)
        // AutoKit that only says it plays stays behind it, unless it is on screen; a paused player on screen comes first
        val kit = App("cn.manstep.phonemirrorBox", 3, titled = false)
        last = music.pkg; assertEquals(music.pkg, press(map, kit, phone, music))
        last = music.pkg; assertEquals(kit.pkg, press(kit.pkg, kit, phone, music))
        val other = App("com.spotify.music", 2)
        last = music.pkg; assertEquals(other.pkg, press(other.pkg, phone, music, other))
        // nobody knows who played last: the newest player, as Android lists them
        last = null; assertEquals(music.pkg, press(map, music, phone))
        // Driftwood's own player was the last one (it has no session): only what plays, or a player on screen, goes before it
        last = nova
        assertEquals(null, press(map, music, phone, over = CarButtons.LAST_PAUSED)); assertEquals(null, press(map, kit, phone, over = CarButtons.LAST_PAUSED))
        assertEquals(phone.pkg, press(map, music, App(phone.pkg, 3), over = CarButtons.LAST_PAUSED))
        last = nova; assertEquals(music.pkg, press(music.pkg, phone, music, over = CarButtons.LAST_PAUSED))
        // one that stopped or failed and wasn't the last gets nothing
        last = null; assertEquals(null, press(map, App(music.pkg, 1), App(phone.pkg, 7)))
        // a song is asked for only where it decides
        val plain = CarButtons.Session(music.pkg, 3, front = false, last = true) { error("asked") }
        assertEquals(0, CarButtons.bestSession(listOf(plain, CarButtons.Session(phone.pkg, 2, front = false, last = false))))
        assertTrue(src("java/org/oceanlive/nova/icc/CarButtonsRunner.kt").contains("val at = CarButtons.bestSession("))
    }

    @Test fun overlayRootFrameCarriesTheComposeOwners() {
        // Compose looks the lifecycle owners up on the window's ROOT view; build 127 set them only on the ComposeView
        // inside the frame and the service crashed ("ViewTreeLifecycleOwner not found from CarKeyFrame").
        val o = src("java/org/oceanlive/nova/icc/DriveOverlay.kt")
        val frame = o.substring(o.indexOf("CarKeyFrame(ctx"), o.indexOf("wm.addView(f, lp)"))
        assertTrue(frame.contains("setViewTreeLifecycleOwner(o)"))
        assertTrue(frame.contains("setViewTreeSavedStateRegistryOwner(o)"))
        assertTrue(frame.contains("setViewTreeViewModelStoreOwner(o)"))
        // and the keyboard doesn't pop up by itself when the overlay gets focus
        assertTrue(o.contains("SOFT_INPUT_STATE_ALWAYS_HIDDEN"))
    }

    /** A key through a window's dispatch (CarKeyFrame / a routed dialog): carKeyTaken, then CarKeys.Path. */
    private fun dispatch(action: Int, code: Int, where: String) =
        carKeyTaken(action, code, 0) { c, down, repeat -> path.on(where, c, down, repeat) }

    @Test fun openDialogWindowStillStepsVolumeOnce() {
        // a focusable dialog (BbDashboard, Compose Dialog in MainActivity) gets the keys instead of MainActivity
        for ((code, want) in listOf(287 to 11, 288 to 10)) {
            sent.clear()
            assertTrue(dispatch(android.view.KeyEvent.ACTION_DOWN, code, "dashboard dialog"))
            clock += 120
            assertTrue(dispatch(android.view.KeyEvent.ACTION_UP, code, "dashboard dialog"))
            clock += 3_000
            assertEquals(listOf("SETI $setId $want"), sets)
        }
        assertTrue(logs.any { it.contains("dashboard dialog") })
    }

    @Test fun multipleActionIsNotTakenNorSent() {
        assertFalse(dispatch(android.view.KeyEvent.ACTION_MULTIPLE, 287, "dialog"))
        assertTrue(sets.isEmpty())
    }

    @Test fun dialogWindowsForwardKeys() {
        val f = src("java/org/oceanlive/nova/icc/CarKeyFrame.kt")
        assertTrue(f.contains("fun routeDialog") && f.contains("override fun dispatchKeyEvent(event: KeyEvent): Boolean = handle("))
        val bb = src("java/org/oceanlive/nova/bb/BbDashboard.kt")
        val fix = bb.substringAfter("private fun fixDialog(").substringBefore("if (activity != null) return")
        assertTrue("every dashboard dialog, in MainActivity too", fix.contains("CarKeyFrame.routeDialog(d.window"))
        val sd = src("java/org/oceanlive/nova/ui/SafeDialogs.kt")
        assertTrue(sd.contains("confirmButton = { CarKeysInDialog(); confirmButton() }"))
        assertTrue(sd.contains("Dialog(onDismissRequest = onDismissRequest) { CarKeysInDialog(); content() }"))
        assertTrue(sd.contains("CarKeyFrame.routeDialog("))
    }
}
