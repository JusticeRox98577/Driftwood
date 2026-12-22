package org.oceanlive.nova.cast

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastProtocolTest {
    @Test fun headerAndTouchRoundTrip() {
        val b = ByteArrayOutputStream(); val out = DataOutputStream(b)
        CastProtocol.writeHeader(out, 1280, 720)
        CastProtocol.writeTouch(out, CastProtocol.Touch(CastProtocol.DOWN, .25f, .75f))
        val inp = DataInputStream(ByteArrayInputStream(b.toByteArray()))
        assertEquals(1280 to 720, CastProtocol.readHeader(inp))
        assertEquals(CastProtocol.Touch(CastProtocol.DOWN, .25f, .75f), CastProtocol.readTouch(inp))
    }

    @Test fun fitsALandscapeBoxOnThePortraitScreen() {
        // a 1280x720 box on the ICC's 1080x1804 app area: full width, centred vertically
        assertArrayEquals(intArrayOf(0, 598, 1080, 608), CastProtocol.fit(1280, 720, 1080, 1804))
        val box = CastProtocol.fit(1280, 720, 1080, 1804)
        assertEquals(.5f to .5f, CastProtocol.toPicture(540f, 902f, box))
        assertNull(CastProtocol.toPicture(540f, 100f, box))   // the black bar above
    }

    @Test fun encodesAtMost1280OnTheLongSide() {
        assertEquals(1280 to 720, CastProtocol.encodeSize(1920, 1080))
        assertEquals(1024 to 600, CastProtocol.encodeSize(1024, 600))
        assertEquals(720 to 1280, CastProtocol.encodeSize(1080, 1920))
    }

    @Test fun nobodyTakesOverTheScreenThatIsShown() {
        assertEquals(true, CastService.mayTakeOver(false, null, "192.168.43.5"))
        assertEquals(true, CastService.mayTakeOver(true, "192.168.43.5", "192.168.43.5"))     // the same screen, back after a drop
        assertEquals(false, CastService.mayTakeOver(true, "192.168.43.5", "192.168.43.77"))
        assertEquals(false, CastService.mayTakeOver(true, null, null))
    }
}
