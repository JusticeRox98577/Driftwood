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
        assertEquals(CameraPlace.Spot(974, 576), CameraCross.place(false))
    }

    private val yes = CameraCross.Look(view = 2, reverse = false, gear = true, sends = true, launcherGone = true, page = false, upright = true)

    @Test fun onlyWhileTheCarShowsAViewAndNobodyElseTakesIt() {
        for (v in listOf(1, 2, 3, 5, 6, 8)) assertTrue("$v", CameraCross.shows(yes.copy(view = v)))
        // the rear camera's own, none, not read, a number nobody knows
        for (v in listOf(4, 7, 0, null, 9)) assertFalse("$v", CameraCross.shows(yes.copy(view = v)))
        for (l in listOf(yes.copy(reverse = true), yes.copy(gear = false), yes.copy(sends = false), yes.copy(launcherGone = false), yes.copy(page = true), yes.copy(upright = false)))
            assertFalse("$l", CameraCross.shows(l))
        for (s in FiskerLauncher.State.entries) assertEquals("$s", s == FiskerLauncher.State.REMOVED || s == FiskerLauncher.State.UNINSTALLED || s == FiskerLauncher.State.DISABLED, CameraCross.launcherGone(s))
        assertFalse(CameraCross.launcherGone(null))
    }

    /** A view the car opened by itself: one tap, one 0, and nothing but that, at any speed. */
    @Test fun aTapSendsTheZeroAlone() {
        for (v in CameraCross.VIEWS) for (kmh in listOf("0.0", "90.0")) {
            car.sent.clear(); sends(v); car.values[GatedWrites.SPEED] = kmh
            assertNull("$v", SideCamera.cross())
            assertEquals(listOf("SETI $viewReq 0"), car.sets)
        }
    }

    @Test fun neverInReverseNorBlind() {
        sends(2)
        car.values[GatedWrites.GEAR_SIG] = R
        assertTrue(SideCamera.cross()!!.endsWith(GatedWrites.LIVE_REVERSE))
        car.values.remove(GatedWrites.GEAR_SIG); car.values.remove(GatedWrites.GEAR_SIG_VLD)
        assertNotNull(SideCamera.cross())
        car.values[GatedWrites.GEAR_SIG] = "4"; car.values[GatedWrites.GEAR_SIG_VLD] = "1"; sends(0)
        assertNotNull("nothing to close", SideCamera.cross())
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

    /** It can't open anything, and its window takes only its own place. */
    @Test fun nothingButClosing() {
        val code = File("src/main/java/org/oceanlive/nova/icc/CameraCross.kt").readText()
        for (w in listOf("openLive", "openTurn", "cameraLive", "cameraTurn", "GatedWrites.tap", "sendGated", "writeProp", "MATCH_PARENT")) assertFalse(w, w in code)
        assertTrue("WindowManager.LayoutParams(CameraCross.WIDTH, CameraCross.HEIGHT," in code)
        assertTrue("FLAG_NOT_TOUCH_MODAL" in code && "FLAG_NOT_FOCUSABLE" in code)
    }
}
