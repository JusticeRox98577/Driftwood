package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UartRetryTest {
    @Test fun doublesFromTwoSecondsUpToTheCap() {
        val cap = UartRetry.CAP_ICC_MS
        assertEquals(0L, UartRetry.delayMs(0, cap))
        assertEquals(2_000L, UartRetry.delayMs(1, cap))
        assertEquals(4_000L, UartRetry.delayMs(2, cap))
        assertEquals(8_000L, UartRetry.delayMs(3, cap))
        assertEquals(256_000L, UartRetry.delayMs(8, cap))
        assertEquals(cap, UartRetry.delayMs(9, cap))
        assertEquals(cap, UartRetry.delayMs(10_000, cap))          // never overflows
    }

    /** Only a confirmed ICC waits long; AI_BOX keeps the short cap (a Nova box whose node appeared late is cached as one). */
    @Test fun onlyTheIccWaitsLong() {
        assertEquals(30_000L, UartRetry.cap(Platform.NOVA_HW))
        assertEquals(300_000L, UartRetry.cap(Platform.ICC))
        assertEquals(30_000L, UartRetry.cap(Platform.AI_BOX))
        assertEquals(30_000L, UartRetry.delayMs(6, UartRetry.cap(Platform.NOVA_HW)))
    }

    @Test fun logsOnlyWhenTheFailureChanges() {
        assertTrue(UartRetry.shouldLog(UartRetry.Kind.MISSING, null))
        assertFalse(UartRetry.shouldLog(UartRetry.Kind.MISSING, UartRetry.Kind.MISSING))
        assertTrue(UartRetry.shouldLog(UartRetry.Kind.NO_ACCESS, UartRetry.Kind.MISSING))
    }

    @Test fun permissionDeniedIsItsOwnKind() {
        assertEquals(UartRetry.Kind.NO_ACCESS, UartRetry.kindOf(java.io.FileNotFoundException("/dev/ttyNova (Permission denied)")))
        assertEquals(UartRetry.Kind.OPEN_FAILED, UartRetry.kindOf(java.io.IOException("I/O error")))
    }

    /** 60 tries at the old 2 s pace (two minutes) are now 6 tries, and one log line while the device stays missing. */
    @Test fun twoMinutesOfAMissingDeviceAreAFewTries() {
        var t = 0L; var failures = 0; var tries = 0; var logs = 0; var last: UartRetry.Kind? = null
        while (t < 120_000L) {
            tries++; failures++
            if (UartRetry.shouldLog(UartRetry.Kind.MISSING, last)) { logs++; last = UartRetry.Kind.MISSING }
            t += UartRetry.delayMs(failures, UartRetry.CAP_ICC_MS)
        }
        assertEquals(6, tries)
        assertEquals(1, logs)
    }
}
