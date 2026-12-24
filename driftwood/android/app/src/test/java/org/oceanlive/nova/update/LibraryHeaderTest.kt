package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Library ID (it works like a password) goes to the update server only, for the public build only. */
class LibraryHeaderTest {
    private val base = "https://hardware.oceanlive.org"
    private val id = "0123456789abcdef".repeat(2)

    @Test fun sentWithTheCheckAndTheDownload() {
        val h = mapOf("X-Nova-Library" to id)
        assertEquals(h, libraryHeaders("app-icc-public", "$base/api/updates?target=app-icc-public&have=20400055&channel=beta", id))
        assertEquals(h, libraryHeaders("app-icc-public", "$base/api/updates/file/42", id))
    }

    @Test fun notForOtherTargetsNorWithoutAnId() {
        for (t in listOf("app-icc", "app", "app-bridge", "supervisor", "coastplay-icc", ""))
            assertTrue(t, libraryHeaders(t, "$base/api/updates/file/42", id).isEmpty())
        for (i in listOf("", "not-an-id", id.uppercase(), id + "0", id.dropLast(1)))
            assertTrue(i, libraryHeaders("app-icc-public", "$base/api/updates/file/42", i).isEmpty())
    }

    @Test fun neverToAnotherServer() {
        for (u in listOf("http://hardware.oceanlive.org/api/updates/file/42", "https://evil.example/api/updates/file/42",
            "https://hardware.oceanlive.org.evil.example/x", "https://hardware.oceanlive.org@evil.example/x",
            "https://hardware.oceanlive.org:8443/api/updates", "not a url", ""))
            assertTrue(u, libraryHeaders("app-icc-public", u, id).isEmpty())
    }
}
