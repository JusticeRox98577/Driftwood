package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Over a real connection: the older bridge, which says nothing until it has its command, and the one that signs its clients in. */
class BridgeGreetingTest {
    private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
    private val heard = CopyOnWriteArrayList<String>()
    @Volatile private var greets = false

    @Before fun open() {
        VhalBridge.port = server.localPort; VhalBridge.forgetGreeting()
        thread(isDaemon = true) {
            while (true) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    s.use {
                        val r = it.getInputStream().bufferedReader(); val w = it.getOutputStream()
                        fun say(l: String) { w.write((l + "\n").toByteArray()); w.flush() }
                        if (greets) say("CHALLENGE 000102030405060708090a0b0c0d0e0f")
                        while (true) {
                            val l = r.readLine() ?: break
                            heard += l.substringBefore(' ')
                            say(if (l.startsWith("AUTH")) "ERR not approved" else "OK 1")
                        }
                    }
                }
            }
        }
    }

    @After fun close() { server.close(); VhalBridge.port = VhalBridge.PORT; VhalBridge.forgetGreeting() }

    @Test fun theOlderBridgeIsWaitedForOnce() {
        assertEquals("OK 1", VhalBridge.socketTransport.exchange("GETI 1"))
        val at = System.nanoTime()
        repeat(5) { assertEquals("OK 1", VhalBridge.socketTransport.exchange("GETI 1")) }
        assertTrue("no more waiting", (System.nanoTime() - at) / 1_000_000 < 300)
        assertEquals(listOf<String?>("OK 1", "OK 1"), VhalBridge.socketTransport.exchangeAll(listOf("GETI 1", "GETI 2")))
        val replies = arrayOfNulls<String>(2)
        VhalBridge.socketTransport.exchangeInto(VhalBridge.Batch(listOf("GETI 1", "GETI 2")), replies)
        assertEquals(listOf<String?>("OK 1", "OK 1"), replies.toList())
        assertEquals(setOf("GETI"), heard.toSet())
    }

    /** Also with a key that isn't approved, or none: the safe commands go on. */
    @Test fun theNewerBridgeGetsItsCommandAfterTheGreeting() {
        greets = true
        assertEquals("OK 1", VhalBridge.socketTransport.exchange("GETI 1"))
        val replies = arrayOfNulls<String>(1)
        VhalBridge.socketTransport.exchangeInto(VhalBridge.Batch(listOf("GETI 1")), replies)
        assertEquals("OK 1", replies[0])
    }

    /** Replaced while Driftwood runs: one request fails, the next signs in. */
    @Test fun aBridgeThatIsReplacedIsNoticed() {
        assertEquals("OK 1", VhalBridge.socketTransport.exchange("GETI 1"))
        greets = true
        assertTrue(runCatching { VhalBridge.socketTransport.exchange("GETI 1") }.isFailure)
        assertEquals("OK 1", VhalBridge.socketTransport.exchange("GETI 1"))
    }
}
