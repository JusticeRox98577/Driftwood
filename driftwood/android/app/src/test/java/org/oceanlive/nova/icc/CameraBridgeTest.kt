package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameraBridgeTest {
    /** Builds the fixed big-endian header: u32 len, u8 format, u16 w, u16 h, u64 ts. */
    private fun header(len: Int, format: Int, w: Int, h: Int, ts: Long): ByteArray {
        val b = java.nio.ByteBuffer.allocate(CameraBridge.HEADER_LEN)
        b.putInt(len); b.put(format.toByte()); b.putShort(w.toShort()); b.putShort(h.toShort()); b.putLong(ts)
        return b.array()
    }

    @Test fun parsesAValidJpegHeader() {
        val h = CameraBridge.parseHeader(header(12345, 1, 920, 512, 1_700_000_000_000L))
        assertEquals(CameraBridge.Header(12345, 1, 920, 512, 1_700_000_000_000L), h)
    }

    @Test fun rejectsAnythingThatIsntAUsableFrame() {
        assertNull("too short", CameraBridge.parseHeader(ByteArray(5)))
        assertNull("zero length", CameraBridge.parseHeader(header(0, 1, 920, 512, 1)))
        assertNull("over the cap", CameraBridge.parseHeader(header(CameraBridge.MAX_FRAME + 1, 1, 920, 512, 1)))
        assertNull("not jpeg", CameraBridge.parseHeader(header(100, 2, 920, 512, 1)))
        // a huge length that reads as negative is refused too
        assertNull("negative", CameraBridge.parseHeader(header(-1, 1, 920, 512, 1)))
    }

    @Test fun theTwoViewTypesMatchTheBridge() {
        assertEquals(1, CameraBridge.Type.SURROUND.code)
        assertEquals(0, CameraBridge.Type.REAR.code)
    }
}
