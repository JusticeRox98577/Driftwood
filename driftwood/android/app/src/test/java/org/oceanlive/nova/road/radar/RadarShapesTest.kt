package org.oceanlive.nova.road.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.road.ObjClass

/** The shape drawn for each class and size (RadarShapes): never a box; a car when in doubt. */
class RadarShapesTest {
    @Test fun byClass() {
        assertEquals(RadarShape.TRUCK, RadarShapes.pick(ObjClass.TRUCK, 10f, 2.5f, 3.4f, 25f))
        assertEquals(RadarShape.PED, RadarShapes.pick(ObjClass.PED, 0.5f, 0.6f, 1.7f, 1f))
        assertEquals(RadarShape.SEDAN, RadarShapes.pick(ObjClass.CAR, 4.6f, 1.8f, 1.45f, 25f))
        assertEquals(RadarShape.SUV, RadarShapes.pick(ObjClass.CAR, 4.8f, 1.95f, 1.7f, 25f))
    }

    @Test fun unknownIsDrawnAsACar() {
        assertEquals(RadarShape.SEDAN, RadarShapes.pick(ObjClass.UNKNOWN, 4.4f, 1.8f, 1.5f, null))
        assertEquals(RadarShape.TRUCK, RadarShapes.pick(ObjClass.UNKNOWN, 12f, 2.5f, 1.5f, null))
    }

    @Test fun aSmallSlowTwoWheelerIsABicycle() {
        assertEquals(RadarShape.BIKE, RadarShapes.pick(ObjClass.MOTO, 1.75f, 0.6f, 1.7f, 5f))
        assertEquals(RadarShape.BIKE, RadarShapes.pick(ObjClass.MOTO, 1.75f, 0.6f, 1.7f, null))
        assertEquals("too fast for a bicycle", RadarShape.MOTO, RadarShapes.pick(ObjClass.MOTO, 1.75f, 0.6f, 1.7f, 20f))
        assertEquals("too big for a bicycle", RadarShape.MOTO, RadarShapes.pick(ObjClass.MOTO, 2.2f, 0.8f, 1.4f, 5f))
    }

    @Test fun drawnSizesStayPlausible() {
        val out = FloatArray(3)
        RadarShapes.drawnSize(RadarShape.SEDAN, 0f, Float.NaN, -1f, out)
        assertEquals(4.6f, out[0], 0f); assertEquals(1.82f, out[1], 0f); assertEquals(1.44f, out[2], 0f)
        RadarShapes.drawnSize(RadarShape.TRUCK, 40f, 9f, 9f, out)
        assertTrue(out[0] <= 18f && out[1] <= 2.6f && out[2] <= 4f)
        for (s in RadarShape.values()) {
            RadarShapes.drawnSize(s, 4.5f, 1.8f, 1.5f, out)
            assertTrue("$s: ${out.toList()}", out.all { it > 0.2f && it.isFinite() })
        }
    }
}
