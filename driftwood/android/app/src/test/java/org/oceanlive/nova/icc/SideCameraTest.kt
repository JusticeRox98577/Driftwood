package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.SideCamera.Side
import org.oceanlive.nova.icc.SideCamera.Step
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.ui.DockShortcuts
import org.oceanlive.nova.ui.ShortcutId
import org.oceanlive.nova.ui.ShortcutPlace
import org.oceanlive.nova.ui.StripGate
import org.oceanlive.nova.ui.StripRules

class SideCameraTest {
    @After fun tearDown() { VhalBridge.resetForTest(); SideCamera.resetForTest() }

    @Test fun openIsOneViewRequest() {
        assertEquals(listOf(Step("ICC_VIEWREQ", 2)), SideCamera.plan(Side.LEFT, null))
        assertEquals(listOf(Step("ICC_VIEWREQ", 3)), SideCamera.plan(Side.RIGHT, null))
        assertEquals(listOf(Step("ICC_VIEWREQ", 3)), SideCamera.plan(Side.RIGHT, Side.LEFT))   // switch sides
    }

    @Test fun secondTapClosesTheStockWay() {
        assertEquals(listOf(Step("ICC_SVS_CAMVWCNCLREQ", 1), Step(null, 300), Step("ICC_SVS_CAMVWCNCLREQ", 0),
            Step("ICC_VIEWREQ", 0)), SideCamera.plan(Side.LEFT, Side.LEFT))
    }

    @Test fun everyPlannedWriteIsAllowedInParkOnly() {
        for (side in Side.entries) for (showing in listOf(null, Side.LEFT, Side.RIGHT)) {
            var pending = false
            for (s in SideCamera.plan(side, showing)) {
                val name = s.name ?: continue
                assertNull("$side/$showing $s", VhalBridge.WriteRules.check(name, s.value, Gear.P, pending))
                for (g in listOf(null, Gear.R, Gear.N, Gear.D))
                    assertTrue(VhalBridge.WriteRules.check(name, s.value, g, pending) != null)
                if (name == "ICC_SVS_CAMVWCNCLREQ") pending = s.value == 1
            }
        }
    }

    @Test fun runsThroughTheBridgeAndStopsAtARefusal() {
        val sent = mutableListOf<String>()
        var slept = 0L
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; "OK" }
        VhalBridge.sleep = { }
        VhalBridge.gear = { Gear.P }
        assertNull(SideCamera.runSteps(SideCamera.plan(Side.LEFT, null), VhalBridge::write) { slept += it })
        assertNull(SideCamera.runSteps(SideCamera.plan(Side.LEFT, Side.LEFT), VhalBridge::write) { slept += it })
        assertEquals(listOf("SETI ${0x21400794} 2", "SETI ${0x21401091} 1", "SETI ${0x21401091} 0", "SETI ${0x21400794} 0"),
            sent.filter { it.startsWith("SET") })
        assertEquals(300L, slept)
        sent.clear()
        VhalBridge.gear = { Gear.D }
        val err = SideCamera.runSteps(SideCamera.plan(Side.RIGHT, null), VhalBridge::write) { }
        assertTrue(err!!.startsWith("refused: only in Park"))
        assertTrue(sent.none { it.startsWith("SET") })
        assertEquals("Right camera: Park only", SideCamera.message(Side.RIGHT, false, err))
        assertEquals("Left camera needs the VHAL bridge", SideCamera.message(Side.LEFT, false, VhalBridge.NOT_AVAILABLE))
        assertEquals("Left camera closed", SideCamera.message(Side.LEFT, true, null))
    }

    @Test fun anOpenViewIsForgottenAfterAWhile() {
        assertEquals(Side.LEFT, SideCamera.stillShowing(Side.LEFT, 1_000, 1_000))
        assertEquals(Side.LEFT, SideCamera.stillShowing(Side.LEFT, 1_000, 60_000))
        assertNull(SideCamera.stillShowing(Side.LEFT, 1_000, 10 * 60_000))         // the car closed it meanwhile: a tap opens it again
        assertNull(SideCamera.stillShowing(Side.LEFT, 5_000, 1_000))
    }

    @Test fun shortcutsAreParkOnlyAndOnTheCarOnly() {
        val car = ShortcutPlace(fisker = true); val box = ShortcutPlace(fisker = false)
        for (id in listOf(ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA)) {
            assertTrue(id in DockShortcuts.available(car))
            assertTrue(id !in DockShortcuts.available(box))
            assertEquals(StripGate.PARK_ONLY, StripRules.gate(id, parked = false))
        }
        assertEquals(listOf(ShortcutId.LEFT_CAMERA, ShortcutId.RIGHT_CAMERA),
            DockShortcuts.parse("left_camera,right_camera", car).map { it.id })
    }
}
