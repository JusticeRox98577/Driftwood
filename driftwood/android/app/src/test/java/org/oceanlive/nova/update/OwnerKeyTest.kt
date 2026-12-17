package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's key (X-Nova-Owner-Key) goes only with his own channel, and only to the update server. */
class OwnerKeyTest {
    private val key = "test_dummy_key_0123456789abcdef0123"
    private val base = "https://hardware.oceanlive.org"

    @Test fun sentForTheOwnersChannelCheckAndFile() {
        val h = mapOf("X-Nova-Owner-Key" to key)
        assertEquals(h, ownerKeyHeaders("app-icc", "$base/api/updates?target=app-icc&have=101001&channel=stable", key))
        assertEquals(h, ownerKeyHeaders("app-icc", "$base/api/updates/file/42", key))
        assertEquals(h, ownerKeyHeaders("app-icc", "https://HARDWARE.oceanlive.org/api/updates/file/42", key))
    }

    @Test fun neverForOtherChannels() {
        for (t in listOf("app-icc-public", "app", "coastplay-icc", "coastplay-box", "android", "supervisor", "card", "nrf-nova"))
            assertTrue(t, ownerKeyHeaders(t, "$base/api/updates/file/42", key).isEmpty())
    }

    @Test fun neverWithoutAKey() {
        assertTrue(ownerKeyHeaders("app-icc", "$base/api/updates/file/42", "").isEmpty())
    }

    @Test fun neverToAnotherHost() {
        for (u in listOf(
            "http://hardware.oceanlive.org/api/updates/file/42",           // not https
            "https://hardware.oceanlive.org:8443/api/updates/file/42",     // another port
            "https://hardware.oceanlive.org.example.com/f.apk",
            "https://example.com/hardware.oceanlive.org/f.apk",
            "https://hardware.oceanlive.org@example.com/f.apk",
            "https://x@hardware.oceanlive.org/f.apk",
            "https://oceanlive.org/api/updates/file/42",
            "not a url at all",
            "",
        )) assertTrue(u, ownerKeyHeaders("app-icc", u, key).isEmpty())
    }
}
