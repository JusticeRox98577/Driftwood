package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoastPlayUpdateAskTest {
    @Test fun asksTheInstalledCoastPlaysOwnProvider() {
        assertEquals("com.coastplay.nova", CoastPlayUpdateAsk.authority("com.coastplay"))
        assertEquals("com.coastplay.hudtest.nova", CoastPlayUpdateAsk.authority("com.coastplay.hudtest"))
        assertEquals("check_updates", CoastPlayUpdateAsk.METHOD)
    }

    @Test fun everyAnswerHasItsLine() {
        assertEquals("CoastPlay is checking for its update; it offers what it finds when you open it", CoastPlayUpdateAsk.statusLine("started"))
        assertEquals("CoastPlay checked for its update a moment ago", CoastPlayUpdateAsk.statusLine("recent"))
        assertEquals("This CoastPlay build doesn't update itself", CoastPlayUpdateAsk.statusLine("off"))
        // an older CoastPlay (no such method, no provider): Driftwood's button downloads its update
        assertTrue(CoastPlayUpdateAsk.statusLine(null).contains("Update CoastPlay now"))
        assertTrue(CoastPlayUpdateAsk.statusLine("something new").contains("tap Update in it"))
        assertEquals("CoastPlay couldn't be asked to check for updates (SecurityException)",
            CoastPlayUpdateAsk.statusLine(null, "SecurityException"))
        // the call runs on its own thread: the real reason is named, and one that hangs ends as a time-out
        assertEquals(CoastPlayUpdateAsk.statusLine("recent"), CoastPlayUpdateAsk.answer { "recent" }.line)
        assertEquals(CoastPlayUpdateAsk.statusLine(null), CoastPlayUpdateAsk.answer { null }.line)
        assertEquals(CoastPlayUpdateAsk.statusLine(null, "SecurityException"),
            CoastPlayUpdateAsk.answer { throw java.util.concurrent.ExecutionException(SecurityException("no")) }.line)
        assertEquals(CoastPlayUpdateAsk.statusLine(null, "TimeoutException"),
            CoastPlayUpdateAsk.answer { throw java.util.concurrent.TimeoutException() }.line)
    }

    /** Only a CoastPlay that doesn't know the method gets its updates from Driftwood, never one that is slow, refuses or says no. */
    @Test fun anOlderCoastPlayIsToldFromOneThatCantAnswerNow() {
        fun thrown(e: Exception) = CoastPlayUpdateAsk.answer { throw java.util.concurrent.ExecutionException(e) }
        assertTrue(CoastPlayUpdateAsk.answer { null }.old)
        assertTrue(thrown(IllegalArgumentException("unknown method: check_updates")).old)
        assertTrue(thrown(UnsupportedOperationException()).old)
        for (a in listOf(thrown(SecurityException()), thrown(IllegalStateException("CoastPlay didn't start")), thrown(RuntimeException("CoastPlay went away")),
            CoastPlayUpdateAsk.answer { throw java.util.concurrent.TimeoutException() }, CoastPlayUpdateAsk.answer { "off" },
            CoastPlayUpdateAsk.answer { "" }, CoastPlayUpdateAsk.answer { "started" })) assertTrue("$a", !a.old)
        // the card goes only when CoastPlay took the request; any other answer stays there for the owner to read
        for (s in listOf("started", "recent")) assertTrue(CoastPlayUpdateAsk.answer { s }.checking)
        for (s in listOf("off", "", null)) assertTrue(!CoastPlayUpdateAsk.answer { s }.checking)
    }
}
