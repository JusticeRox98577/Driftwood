package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RedactTest {
    @Test fun takesOutWhatPointsAtTheCarOrItsOwner() {
        // made up, never a real one
        val raw = """
            [ro.serialno]: [ABC12345]
            wlan0 02:11:22:33:44:55 up
            account someone@example.org signed in
            Authorization: Bearer abcdefghijklmnop
            {"access_token":"abcdefgh12345678","x":1}
            imei = 490000000000000
            Serial Number: ABC00000001
            serial no.: QRS98765, up
        """.trimIndent()
        val t = Redact.text(raw)
        for (gone in listOf("ABC12345", "02:11:22:33:44:55", "someone@example.org", "abcdefghijklmnop", "abcdefgh12345678", "490000000000000", "ABC00000001", "QRS98765"))
            assertFalse(gone, t.contains(gone))
        assertEquals(raw.lines().size, t.lines().size)
    }

    @Test fun phoneNumbers() {
        assertEquals("call tel:(removed) and (phone number), (phone number)", Redact.text("call tel:5550100 and +1 555 555-0100, +15555550101"))
        for (keeps in listOf("+12.5 kW", "12:30:45 +0100", "3+15", "volume +10")) assertEquals(keeps, Redact.text(keeps))
    }

    @Test fun leavesTheReadingsAlone() {
        val raw = "Nova Car Probe report\n557843920 = 3 (12:30:45)\nspeed 88.5, gear D, key 7\nadb 127.0.0.1:5555\n" + "QUJD".repeat(20)
        assertEquals(raw, Redact.text(raw))
    }
}
