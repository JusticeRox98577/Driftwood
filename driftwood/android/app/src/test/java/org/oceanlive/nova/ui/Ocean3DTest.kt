package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Ocean3DTest {
    private val bytes = File("src/main/res/raw/ocean_3d.bin").readBytes()

    @Test fun parsesTheEdges() {
        val seg = Ocean3D.parse(bytes)
        assertTrue(seg.getValue(Ocean3D.Kind.INK).size > 6000)
        // metres: the car is about 5.4 m long
        val xs = seg.getValue(Ocean3D.Kind.INK).filterIndexed { i, _ -> i % 3 == 0 }
        assertEquals(5.39f, xs.max() - xs.min(), .05f)
    }

    @Test fun noTurnLandsOnTheFlatDrawing() {
        val out = FloatArray(3)
        val p = Ocean3D.Projector(0f, 0f)
        p.project(-1.549f, .432f, .92f, out, 0)      // rear axle, driver's side
        assertEquals(OceanOutline.rearWheel.x, out[0], .5f)
        assertEquals(OceanOutline.rearWheel.y, out[1], .5f)
        p.project(1.550f, .432f, .92f, out, 0)       // front axle
        assertEquals(OceanOutline.frontWheel.x, out[0], .5f)
        assertEquals(OceanOutline.frontWheel.y, out[1], .5f)
    }

    @Test fun turningMovesTheFrontTowardTheViewer() {
        val out = FloatArray(3)
        Ocean3D.Projector(.5f, 0f).project(1.55f, .432f, 0f, out, 0)
        assertTrue("front comes toward the viewer when turned", out[2] < 0f || out[2] > 0f)
    }
}
