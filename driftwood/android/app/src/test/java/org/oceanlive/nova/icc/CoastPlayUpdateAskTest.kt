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
        // an older CoastPlay (no such method, no provider): it still updates when its user taps Update
        assertTrue(CoastPlayUpdateAsk.statusLine(null).contains("tap Update in CoastPlay"))
        assertTrue(CoastPlayUpdateAsk.statusLine("something new").contains("tap Update in CoastPlay"))
        assertEquals("CoastPlay couldn't be asked to check for updates (SecurityException)",
            CoastPlayUpdateAsk.statusLine(null, "SecurityException"))
        // the call runs on its own thread: the real reason is named, and one that hangs ends as a time-out
        assertEquals(CoastPlayUpdateAsk.statusLine("recent"), CoastPlayUpdateAsk.line { "recent" })
        assertEquals(CoastPlayUpdateAsk.statusLine(null), CoastPlayUpdateAsk.line { null })
        assertEquals(CoastPlayUpdateAsk.statusLine(null, "SecurityException"),
            CoastPlayUpdateAsk.line { throw java.util.concurrent.ExecutionException(SecurityException("no")) })
        assertEquals(CoastPlayUpdateAsk.statusLine(null, "TimeoutException"),
            CoastPlayUpdateAsk.line { throw java.util.concurrent.TimeoutException() })
    }
}
