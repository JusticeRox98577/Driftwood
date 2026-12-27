package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** The X in the car's own camera picture (icc/CameraCross.kt): where it is, when it takes a tap, and what a tap sends. */
class CameraCrossTest {
    private val car = FakeCar()
    private val cancel = VhalProps.byName.getValue("FISKER_BUS2_ICC_SVS_CAMVWCNCLREQ").id
    private val viewReq = VhalProps.byName.getValue("FISKER_BUS2_ICC_VIEWREQ").id

    @Before fun setUp() { car.install(); SideCamera.resetForTest(); car.values[GatedWrites.GEAR_SIG] = "4"; VhalBridge.gear = { null } }
    @After fun back() { SideCamera.resetForTest(); car.uninstall() }

    /** The gear signal's number for reverse. */
    private val R = "3"
    private fun sends(view: Int) { car.values[GatedWrites.VIEW_SHOWN] = if (view == 0) "0" else "1"; car.values[GatedWrites.VIEW_STATUS] = "$view" }

    @Test fun exactlyOverTheX() {
        for (rhd in listOf(false, true)) {
            val at = CameraCross.place(rhd); val pic = CameraPlace.onScreen(rhd)
            assertEquals("ends with the picture", pic.right, at.left + CameraCross.WIDTH); assertEquals(pic.top, at.top)
        }
        assertEquals(CameraPlace.Spot(914, 576), CameraCross.place(false))
    }

    private val yes = CameraCross.Look(view = 2, reverse = false, gear = true, sends = true, free = true, upright = true)

    @Test fun onlyWhileTheCarShowsAViewAndNobodyElseTakesIt() {
        for (v in listOf(1, 2, 3, 5, 6, 8)) assertTrue("$v", CameraCross.shows(yes.copy(view = v)))
        // the rear camera's own, none, not read, a number nobody knows
        for (v in listOf(4, 7, 0, null, 9)) assertFalse("$v", CameraCross.shows(yes.copy(view = v)))
        // the rear camera's that stays up after reverse: once the gear has said for a while that it isn't reverse
        for (v in CameraCross.REAR) {
            assertFalse(CameraCross.shows(yes.copy(view = v, rearFor = CameraCross.REAR_MS - 1))); assertTrue(CameraCross.shows(yes.copy(view = v, rearFor = CameraCross.REAR_MS)))
            assertFalse(CameraCross.shows(yes.copy(view = v, rearFor = 60_000, reverse = true))); assertFalse(CameraCross.shows(yes.copy(view = v, rearFor = 60_000, gear = false)))
        }
        for (v in listOf(0, null, 9)) assertFalse("$v", CameraCross.shows(yes.copy(view = v, rearFor = 60_000)))
        for (l in listOf(yes.copy(reverse = true), yes.copy(gear = false), yes.copy(sends = false), yes.copy(free = false), yes.copy(upright = false)))
            assertFalse("$l", CameraCross.shows(l))
        for (s in FiskerLauncher.State.entries) assertEquals("$s", s == FiskerLauncher.State.REMOVED || s == FiskerLauncher.State.UNINSTALLED || s == FiskerLauncher.State.DISABLED, CameraCross.launcherGone(s))
        assertFalse(CameraCross.launcherGone(null))
    }

    /** Fisker's launcher takes the tap only where it is on the screen itself. */
    @Test fun alsoWithFiskersLauncherBehindAnotherApp() {
        val there = FiskerLauncher.State.INSTALLED; val fisker = BackButtonService.FISKER
        assertFalse(CameraCross.free(there, fisker, over = false)); assertFalse("not known", CameraCross.free(there, null, over = false)); assertFalse(CameraCross.free(null, null, over = false))
        assertTrue(CameraCross.free(there, "org.oceanlive.nova", over = false)); assertTrue(CameraCross.free(there, "com.example.music", over = false))
        assertTrue("Driftwood's floating window lies on it", CameraCross.free(there, fisker, over = true))
        assertTrue(CameraCross.free(FiskerLauncher.State.REMOVED, null, over = false))
    }

    private val ends get() = listOf("SETI $cancel 1", "SETI $cancel 0", "SETI $viewReq 0")

    /** A view the car opened by itself, for which the request stands at 0 already: one tap, the cancel and the 0, at any speed. */
    @Test fun aTapEndsWhatTheCarOpened() {
        for (v in CameraCross.VIEWS) for (kmh in listOf("0.0", "90.0")) {
            car.sent.clear(); sends(v); car.values[GatedWrites.SPEED] = kmh
            assertNull("$v", SideCamera.cross())
            assertEquals(ends, car.sets); assertFalse(GatedWrites.cameraCancelPending)
        }
        // the 1 stands 300 ms
        val at = HashMap<String, Long>(); car.onSet = { n, v -> at["$n $v"] = car.clock }; sends(1); SideCamera.cross()
        assertTrue("$at", at.getValue("FISKER_BUS2_ICC_SVS_CAMVWCNCLREQ 0") - at.getValue("FISKER_BUS2_ICC_SVS_CAMVWCNCLREQ 1") in 300..600)
    }

    /** Driftwood's own view too: nothing of it is remembered afterwards. */
    @Test fun aTapEndsDriftwoodsOwnView() {
        assertNull(SideCamera.pressLive(SideCamera.Side.LEFT, GatedWrites.tap("t"))); sends(2); car.sent.clear()
        assertNull(SideCamera.cross())
        assertEquals(ends, car.sets.takeLast(3)); assertTrue(car.sets.none { it.endsWith(" 2") }); assertNull(SideCamera.showing)
    }

    /** Reverse selected while the cancel stands at 1: its 0 goes out all the same, the view request doesn't. */
    @Test fun theCancelNeverStaysAtOne() {
        sends(1)
        car.onSet = { n, v -> if ("CNCL" in n && v == "1") car.values[GatedWrites.GEAR_SIG] = R }
        SideCamera.cross()
        assertEquals(ends.take(2), car.sets); assertFalse(GatedWrites.cameraCancelPending)
        // no answer to the 0: it is owed, kept on the car, and sent at the next look
        car.onSet = { _, _ -> }; car.values[GatedWrites.GEAR_SIG] = "4"; car.sent.clear(); sends(1)
        val records = mutableListOf<String?>(); SideCamera.save = { records += it; true }
        val was = VhalBridge.transport; var lost = true
        VhalBridge.transport = VhalBridge.Transport { l -> if (lost && l == "SETI $cancel 0") { car.sent += l; "ERR busy" } else was.exchange(l) }
        SideCamera.cross()
        assertEquals("on the car before the 1", "0c", records.first()); assertEquals("0c", records.last()); assertTrue(GatedWrites.cameraCancelPending)
        lost = false; car.sent.clear(); car.clock += 5_000; SideCamera.look()
        assertEquals(listOf("SETI $cancel 0"), car.sets.take(1)); assertFalse(GatedWrites.cameraCancelPending); assertNull(records.last())
    }

    /** The same while the turn signal's view waits behind the car's own: in D, and in reverse above all. */
    @Test fun anOwedZeroGoesOutWhileTheSignalsViewWaits() {
        for (gear in listOf("4", R)) {
            SideCamera.resetForTest(); GatedWrites.resetForTest(); car.install(); VhalBridge.gear = { null }; car.values[GatedWrites.GEAR_SIG] = "4"; sends(0)
            assertNull(SideCamera.pressTurn(GatedWrites.signal(SideCamera.Side.LEFT, car.clock))); sends(8); SideCamera.look()
            val was = VhalBridge.transport; var lost = true
            VhalBridge.transport = VhalBridge.Transport { l -> if (lost && l == "SETI $cancel 0") { car.sent += l; "ERR busy" } else was.exchange(l) }
            SideCamera.cross(); assertTrue(GatedWrites.cameraCancelPending); assertEquals(SideCamera.Side.LEFT, SideCamera.showing)
            lost = false; car.values[GatedWrites.GEAR_SIG] = gear; car.sent.clear(); SideCamera.look()
            assertEquals(listOf("SETI $cancel 0"), car.sets); assertFalse(GatedWrites.cameraCancelPending)
        }
    }

    /** The gear isn't answered right before the 1: the 1 stays in, the request's 0 is only a release. */
    @Test fun theOneNeedsTheGearAtTheLastMoment() {
        sends(1); var looks = 0; val was = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { l -> if (l == "GETI ${VhalProps.byName.getValue(GatedWrites.GEAR_SIG).id}" && ++looks == 3) "ERR no" else was.exchange(l) }
        assertNotNull(SideCamera.cross()); assertEquals(listOf("SETI $viewReq 0"), car.sets)
    }

    /** A flash flag that isn't 0 when idle: the 0 follows its 1 also when Park was selected in between. */
    @Test fun theFlashFlagHoldsNoZeroBack() {
        sends(1); car.values[GatedWrites.FLASH_FLAG] = "1"
        car.onSet = { n, v -> if ("CNCL" in n && v == "1") car.values[GatedWrites.GEAR_SIG] = "1" }
        SideCamera.cross(); assertEquals(ends.take(2), car.sets.take(2)); assertFalse(GatedWrites.cameraCancelPending)
    }

    @Test fun neverInReverseNorBlind() {
        sends(2)
        car.values[GatedWrites.GEAR_SIG] = R
        assertTrue(SideCamera.cross()!!.endsWith(GatedWrites.LIVE_REVERSE))
        car.values.remove(GatedWrites.GEAR_SIG); car.values.remove(GatedWrites.GEAR_SIG_VLD)
        assertNotNull(SideCamera.cross())
        car.values[GatedWrites.GEAR_SIG] = "4"; car.values[GatedWrites.GEAR_SIG_VLD] = "1"; sends(0)
        car.sent.clear(); assertNull("it is gone already", SideCamera.cross()); assertEquals(emptyList<String>(), car.sets)
        // selected as the tap was on its way: looked at once more right before
        sends(2); var looks = 0
        val was = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { l -> if (l == "GETI ${VhalProps.byName.getValue(GatedWrites.GEAR_SIG).id}" && ++looks > 1) "OK $R" else was.exchange(l) }
        // (each look at the car reads the gear once; the last one is the write's own)
        SideCamera.cross()
        assertEquals(emptyList<String>(), car.sets)
    }

    @Test fun oneTapOneCloseOneWord() {
        val t = CameraCross.Tap()
        assertFalse("no tap, no word", t.look(2, 0))
        assertTrue(t.begin(2, 1_000)); assertFalse("the first is still on its way", t.begin(2, 2_000))
        assertFalse(t.look(2, 3_999)); assertTrue(t.look(2, 4_000)); assertFalse("said once", t.look(2, 9_000))
        // the car followed, or shows another view
        assertTrue(t.begin(2, 10_000)); assertFalse(t.look(0, 11_000)); assertFalse(t.look(2, 20_000)); assertFalse(t.waits)
        // not read: nothing is claimed
        assertTrue(t.begin(2, 30_000)); assertFalse(t.look(null, 34_000))
    }

    /** Without a look of the buttons a rear view is still timed at every look: the shortcut would start it again each time. */
    @Test fun aRearViewIsTimedWithoutAShortcut() {
        val code = File("src/main/java/org/oceanlive/nova/icc/CameraCross.kt").readText()
        assertTrue("if (view == null && !timing && " in code); assertTrue("timing = sent in CameraCross.REAR && forwardAt != null" in code)
        assertTrue("BackButtonService.frontApp.value ?: c.packageName.takeIf { org.oceanlive.nova.update.NovaFront.activityResumed }" in code)
        assertTrue("DriveOverlay.showing || BackButtonService.coastUp.value" in code)
    }

    /** It can't open anything, and its window takes only its own place. */
    @Test fun nothingButClosing() {
        val code = File("src/main/java/org/oceanlive/nova/icc/CameraCross.kt").readText()
        for (w in listOf("openLive", "openTurn", "cameraLive", "cameraTurn", "GatedWrites.tap", "sendGated", "writeProp", "MATCH_PARENT")) assertFalse(w, w in code)
        assertTrue("WindowManager.LayoutParams(CameraCross.WIDTH, CameraCross.HEIGHT," in code)
        assertTrue("FLAG_NOT_TOUCH_MODAL" in code && "FLAG_NOT_FOCUSABLE" in code)
    }
}
