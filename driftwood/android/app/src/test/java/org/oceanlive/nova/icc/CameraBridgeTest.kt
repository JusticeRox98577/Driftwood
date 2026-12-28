package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

/** What is asked of the bridge about itself; the cameras need none of it. */
class CameraBridgeTest {
    /** A pretend bridge: [answer] gives the reply lines to a command. */
    private fun <T> withBridge(answer: (String) -> String, body: (List<String>) -> T): T {
        val heard = CopyOnWriteArrayList<String>()
        val port = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        Thread { runCatching { while (true) { val c = port.accept(); Thread { runCatching {
            val line = c.getInputStream().bufferedReader().readLine(); heard += line
            c.getOutputStream().write((answer(line) + "\n").toByteArray()); c.getOutputStream().flush()
        } }.apply { isDaemon = true; start() } } } }.apply { isDaemon = true; start() }
        CameraBridge.port = port.localPort
        try { return body(heard) } finally { CameraBridge.port = VhalBridge.PORT; port.close() }
    }

    @Test fun itsVersion() {
        assertEquals(2 to "2.0-cam-isa", CameraBridge.parseVersion("OK 2 2.0-cam-isa"))
        for (old in listOf(null, "", "ERR unknown sub VER", "OK listed 1928")) assertNull(old, CameraBridge.parseVersion(old))
        withBridge({ "OK 3 3.0-own-camera" }) { assertEquals(3 to "3.0-own-camera", CameraBridge.version()) }
    }

    /** Version 2 would open the car's camera itself, away from the program that draws the reversing picture: never asked. */
    @Test fun onlyABridgeThatJustLooksIsAskedForThePicture() = withBridge({ "OK probe 3: the car shows its own camera picture\n1 gear: P" }) { heard ->
        for (v in listOf(null, 1, 2)) assertNull("$v", CameraBridge.probe(v))
        assertTrue(heard.isEmpty())
        assertEquals("all its lines", "OK probe 3: the car shows its own camera picture\n1 gear: P", CameraBridge.probe(3))
        assertEquals(listOf("CAM PROBE"), heard.toList())
    }
}
