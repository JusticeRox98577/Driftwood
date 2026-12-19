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
