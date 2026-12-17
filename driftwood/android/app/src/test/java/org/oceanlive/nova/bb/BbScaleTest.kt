package org.oceanlive.nova.bb

import org.junit.Assert.assertEquals
import org.junit.Test

class BbScaleTest {
    @Test fun steps() {
        assertEquals(0.95f, BbScale.step(0.96f), 0.001f)
        assertEquals(BbScale.MIN, BbScale.step(0.1f), 0.001f)
        assertEquals(BbScale.MAX, BbScale.step(5f), 0.001f)
        assertEquals(1f, BbScale.step(1f), 0.001f)
    }
}
