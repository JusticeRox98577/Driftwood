package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveLogStartTest {
    @Test fun saysHowLongTheScreenIsUpAndWhyItWoke() {
        assertEquals("service started, screen up 14s, wake reason 90", DriveLog.startLine(14_900, "90"))
        assertEquals("service started, screen up 47min", DriveLog.startLine(47 * 60_000L, ""))     // no such thing on another car
        assertEquals("service started, screen up 26h", DriveLog.startLine(26 * 3_600_000L, null))
    }
}
