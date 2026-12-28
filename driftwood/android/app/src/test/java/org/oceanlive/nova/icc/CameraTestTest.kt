package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Developer tools' camera test: in Park only, and it closes what it opened. */
class CameraTestTest {
    private lateinit var car: FakeCar
    private val view = "SETI ${0x21400794}"
    @Before fun setUp() { car = FakeCar().install(); SideCamera.resetForTest(); sends(0) }
    @After fun tearDown() { car.uninstall(); SideCamera.resetForTest() }

    private fun sends(v: Int) { car.values[GatedWrites.VIEW_SHOWN] = if (v == 0) "0" else "1"; car.values[GatedWrites.VIEW_STATUS] = "$v" }
    private fun run(after: (Long) -> Unit = {}): String {
        var slept = 0L
        return CameraTest.steps(1 to "1.0", { null }, { SideCamera.pressLive(SideCamera.Side.LEFT, GatedWrites.tap("t")) }) { slept += it; after(slept) }
    }

    @Test fun saysWhatTheCarAnswersAndClosesIt() {
        car.onSet = { n, v -> if (n.endsWith("ICC_VIEWREQ") && v == "0") sends(0) }
        assertEquals("Bridge: version 1 1.0\nBefore: the car sends no camera\nLeft: asked for\nAfter 0.6 s: the car sends the left camera\nClosed: the car sends no camera", run { if (it == 600L) sends(2) })
        assertEquals(listOf("$view 2", "$view 0"), car.sets); car.sent.clear()
        assertTrue(run().contains("After 4.2 s: the car sends no camera")); assertEquals(listOf("$view 2", "$view 0"), car.sets)
    }

    @Test fun onlyInPark() {
        car.values[GatedWrites.GEAR_SIG] = "4"
        assertTrue(run().startsWith("The camera test is for Park")); assertTrue(car.sets.isEmpty())
        car.values[GatedWrites.GEAR_SIG] = "1"
        assertTrue(run { car.values[GatedWrites.GEAR_SIG] = "3" }.contains("Stopped: ")); assertEquals(listOf("$view 2", "$view 0"), car.sets)
    }
}
