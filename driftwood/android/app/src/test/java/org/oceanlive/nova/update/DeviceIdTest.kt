package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** This car's id (X-Nova-Device) goes only with the owner's channel, only to the update server, and is a one-way hash. */
class DeviceIdTest {
    private val base = "https://hardware.oceanlive.org"
    private val id = deviceHash("0123456789abcdef")

    @Test fun hashIsSha256OfThePrefixedAndroidId() {
        // sha256("nova-device-v1:0123456789abcdef")
        val md = java.security.MessageDigest.getInstance("SHA-256").digest("nova-device-v1:0123456789abcdef".toByteArray())
        assertEquals(md.joinToString("") { "%02x".format(it) }, id)
        assertEquals(64, id.length)
        assertTrue(Regex("[0-9a-f]{64}").matches(id))
        assertTrue(!id.contains("0123456789abcdef"))
    }

    @Test fun noIdWithoutAnAndroidId() {
        assertEquals("", deviceHash(null))
        assertEquals("", deviceHash(""))
        assertEquals("", deviceHash("   "))
    }

    @Test fun sentForTheOwnersChannelCheckAndFile() {
        val h = mapOf("X-Nova-Device" to id)
        assertEquals(h, deviceHeaders("app-icc", "$base/api/updates?target=app-icc&have=101089&channel=stable", id))
        assertEquals(h, deviceHeaders("app-icc", "$base/api/updates/file/42", id))
    }

    @Test fun neverForOtherChannels() {
        for (t in listOf("app-icc-public", "app", "coastplay-icc", "android", "supervisor", "nova-switcher"))
            assertTrue(t, deviceHeaders(t, "$base/api/updates/file/42", id).isEmpty())
    }

    @Test fun neverWithoutAGoodId() {
        assertTrue(deviceHeaders("app-icc", "$base/api/updates/file/42", "").isEmpty())
        assertTrue(deviceHeaders("app-icc", "$base/api/updates/file/42", "not-a-hash").isEmpty())
        assertTrue(deviceHeaders("app-icc", "$base/api/updates/file/42", id.uppercase()).isEmpty())
    }

    @Test fun neverToAnotherHost() {
        for (u in listOf(
            "http://hardware.oceanlive.org/api/updates/file/42",
            "https://hardware.oceanlive.org:8443/api/updates/file/42",
            "https://hardware.oceanlive.org.example.com/f.apk",
            "https://hardware.oceanlive.org@example.com/f.apk",
            "https://x@hardware.oceanlive.org/f.apk",
            "https://oceanlive.org/api/updates/file/42",
            "not a url at all",
            "",
        )) assertTrue(u, deviceHeaders("app-icc", u, id).isEmpty())
    }

    @Test fun bothHeadersTogether() {
        val key = "test_dummy_key_0123456789abcdef0123"
        val u = "$base/api/updates?target=app-icc&have=1&channel=stable"
        assertEquals(mapOf("X-Nova-Owner-Key" to key, "X-Nova-Device" to id), privateHeaders("app-icc", u, key, id))
        // no key (a build without one): the id still goes, so the server can offer the move
        assertEquals(mapOf("X-Nova-Device" to id), privateHeaders("app-icc", u, "", id))
        // the public build sends neither
        assertTrue(privateHeaders("app-icc-public", u, "", "").isEmpty())
        assertTrue(privateHeaders("app-icc-public", u, key, id).isEmpty())
    }

    @Test fun shownIdIsTheFirst12HexDigits() {
        assertEquals(id.take(12), deviceIdShown(id))
        assertEquals(12, deviceIdShown(id).length)
        assertEquals("", deviceIdShown(""))
        assertEquals("", deviceIdShown("not-a-hash"))
        assertEquals("", deviceIdShown(id.uppercase()))
    }
}
