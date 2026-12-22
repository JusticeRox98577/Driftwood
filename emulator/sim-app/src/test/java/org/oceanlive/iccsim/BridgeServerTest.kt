package org.oceanlive.iccsim

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

/** The bridge socket itself, on a free port. */
class BridgeServerTest {
    private val server = BridgeServer(0, { "OK $it" }, { _, _ -> }).also { it.start() }

    @After fun close() = server.stop()

    private fun connect() = Socket(InetAddress.getByName("127.0.0.1"), server.localPort!!).apply { soTimeout = 5000 }

    @Test fun oneReplyPerLineOnOneConnection() {
        connect().use { s ->
            // as Driftwood's batch read: every line at once, then one reply for each
            s.getOutputStream().write("GETI 1\nGETI 2\nGETI 3\n".toByteArray())
            val r = s.getInputStream().bufferedReader()
            for (i in 1..3) assertEquals("OK GETI $i", r.readLine())
            s.getOutputStream().write("GETI 4\n".toByteArray())
            assertEquals("OK GETI 4", r.readLine())
        }
    }

    @Test fun anIdleConnectionClosesAndDoesNotBlockOthers() {
        val idle = (1..6).map { connect() }
        connect().use { s ->
            s.soTimeout = 1000      // less than an idle connection's time, so waiting for one of those to end fails here
            s.getOutputStream().write("GETI 5\n".toByteArray())
            assertEquals("OK GETI 5", s.getInputStream().bufferedReader().readLine())
        }
        for (s in idle) s.use { assertEquals(-1, it.getInputStream().read()) }
    }

    @Test fun aTakenPortIsReportedAndCanBeTriedAgain() {
        val second = BridgeServer(server.localPort!!, { "OK" }, { _, _ -> })
        second.start()
        assertFalse(second.running)
        assertNotNull(second.error)
        server.stop()
        // the port is free once the first server's accept thread has let go of it, a moment later
        for (i in 1..100) { second.start(); if (second.running) break; Thread.sleep(20) }
        assertTrue(second.error, second.running)
        assertNull(second.error)
        second.stop()
    }
}
