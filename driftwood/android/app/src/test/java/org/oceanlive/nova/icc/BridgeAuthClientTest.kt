package org.oceanlive.nova.icc

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class BridgeAuthClientTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The key is read on another thread now: a bridge that asks at once still gets an answer, always with the same key. */
    @Test fun signsInRightAfterTheStart() {
        val dir = File(tmp.root, "bridge")
        fun ask(): List<String> {
            val out = ByteArrayOutputStream()
            assertTrue(BridgeAuthClient.handshake(BridgeAuthClient.GREETING + "00".repeat(32), "OK\n".reader().buffered(), out))
            return out.toString("US-ASCII").trim().split(' ')
        }
        BridgeAuthClient.init(dir)
        val first = ask()
        assertEquals("AUTH", first[0])
        val saved = File(dir, "key.pub").readBytes()
        assertArrayEquals(saved, first[1].chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        BridgeAuthClient.init(dir)                                                   // the service starts again
        assertEquals(first[1], ask()[1])
    }
}
