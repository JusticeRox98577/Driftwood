package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.media.PrimeVideo.Engine
import org.oceanlive.nova.media.PrimeVideo.Gate
import org.oceanlive.nova.media.PrimeVideo.Nav
import org.oceanlive.nova.media.PrimeVideo.Page

class PrimeVideoTest {
    @Test fun amazonHostsOnly() {
        listOf("www.primevideo.com", "primevideo.com", "WWW.PRIMEVIDEO.COM", "www.amazon.com", "na.account.amazon.com",
            "www.amazon.co.uk", "www.amazon.de", "m.media-amazon.com", "atv-ps.amazon.com", "www.amazon.com.").forEach {
            assertTrue(it, PrimeVideo.allowedHost(it))
        }
        listOf(null, "", "notamazon.com", "primevideo.com.evil.net", "amazon.com.evil.net", "evilprimevideo.com",
            "www.netflix.com", "amazon", "google.com").forEach {
            assertFalse(it.toString(), PrimeVideo.allowedHost(it))
        }
    }

    @Test fun navigationStaysOnAmazon() {
        assertEquals(Nav.LOAD, PrimeVideo.navigation("https://www.primevideo.com/detail/0ABC"))
        assertEquals(Nav.LOAD, PrimeVideo.navigation("https://www.amazon.com/ap/signin?openid.return_to=x"))
        assertEquals(Nav.UPGRADE, PrimeVideo.navigation("http://www.primevideo.com/"))
        assertEquals("https://www.primevideo.com/", PrimeVideo.https("http://www.primevideo.com/"))
        assertEquals("https://www.primevideo.com/", PrimeVideo.https("HTTP://www.primevideo.com/"))
        assertEquals(Nav.ELSEWHERE, PrimeVideo.navigation("https://www.imdb.com/title/tt1"))
        assertEquals(Nav.ELSEWHERE, PrimeVideo.navigation("http://example.com"))
        assertEquals(Nav.BLOCK, PrimeVideo.navigation("intent://primevideo.com#Intent;package=com.amazon.avod;end"))
        assertEquals(Nav.BLOCK, PrimeVideo.navigation("market://details?id=com.amazon.avod.thirdpartyclient"))
        assertEquals(Nav.BLOCK, PrimeVideo.navigation("javascript:alert(1)"))
        assertEquals(Nav.BLOCK, PrimeVideo.navigation(null))
        assertEquals(Nav.BLOCK, PrimeVideo.navigation("not a url"))
    }

    @Test fun widevineOnlyForAmazonOverHttps() {
        assertTrue(PrimeVideo.mayGrantProtectedMedia("https://www.primevideo.com/"))
        assertTrue(PrimeVideo.mayGrantProtectedMedia("https://www.amazon.co.uk"))
        assertFalse(PrimeVideo.mayGrantProtectedMedia("http://www.primevideo.com/"))
        assertFalse(PrimeVideo.mayGrantProtectedMedia("https://www.netflix.com/"))
        assertFalse(PrimeVideo.mayGrantProtectedMedia(null))
    }

    @Test fun firefoxWebAppShortcuts() {
        assertTrue(PrimeVideo.isPrimeWebApp("org.mozilla.firefox", "https://www.primevideo.com/"))
        assertTrue(PrimeVideo.isPrimeWebApp("org.mozilla.fennec_fdroid", "https://www.primevideo.com/region/eu/"))
        assertFalse(PrimeVideo.isPrimeWebApp("org.mozilla.firefox", "3f2c1a0e-uuid-of-a-plain-bookmark"))
        assertFalse(PrimeVideo.isPrimeWebApp("org.mozilla.firefox", "https://www.netflix.com/"))
        assertFalse(PrimeVideo.isPrimeWebApp("com.android.chrome", "https://www.primevideo.com/"))
        assertFalse(PrimeVideo.isPrimeWebApp(null, null))
    }

    @Test fun engineChoice() {
        assertEquals(Engine.DRIFTWOOD, PrimeVideo.savedEngine(null))
        assertEquals(Engine.DRIFTWOOD, PrimeVideo.savedEngine("junk"))
        assertEquals(Engine.FIREFOX, PrimeVideo.savedEngine("firefox"))
        val fx = "org.mozilla.firefox"
        assertEquals(PrimeVideo.Choice(Engine.DRIFTWOOD, fx), PrimeVideo.choose(Engine.DRIFTWOOD, fx, 61))
        assertEquals(PrimeVideo.Choice(Engine.DRIFTWOOD, null), PrimeVideo.choose(Engine.DRIFTWOOD, null, 61))
        assertEquals(PrimeVideo.Choice(Engine.FIREFOX, fx), PrimeVideo.choose(Engine.FIREFOX, fx, 61))
        // saved Firefox, but it's gone: Driftwood's player, saying so
        PrimeVideo.choose(Engine.FIREFOX, null, 61).let { assertEquals(Engine.DRIFTWOOD, it.engine); assertTrue(it.note != null) }
        // no WebView on the car: Firefox when there is one
        PrimeVideo.choose(Engine.DRIFTWOOD, fx, null).let { assertEquals(Engine.FIREFOX, it.engine); assertTrue(it.note != null) }
        assertEquals(Engine.DRIFTWOOD, PrimeVideo.choose(Engine.DRIFTWOOD, null, null).engine)
    }

    @Test fun firefoxPackagePreference() {
        assertEquals("org.mozilla.firefox", PrimeVideo.firefoxPackage { true })
        assertEquals("org.mozilla.fennec_fdroid", PrimeVideo.firefoxPackage { it == "org.mozilla.fennec_fdroid" })
        assertNull(PrimeVideo.firefoxPackage { false })
    }

    @Test fun chromeMajor() {
        assertEquals(61, PrimeVideo.chromeMajor("61.0.3163.98"))
        assertEquals(131, PrimeVideo.chromeMajor(" 131.0.6778.39 "))
        assertNull(PrimeVideo.chromeMajor(null))
        assertNull(PrimeVideo.chromeMajor("beta"))
        assertNull(PrimeVideo.chromeMajor("0.1"))
    }

    @Test fun startsOnlyInPark() {
        assertTrue(PrimeVideo.mayStart(Vehicle(Gear.P, 0, true)))
        assertFalse(PrimeVideo.mayStart(Vehicle(Gear.D, 0, true)))
        assertFalse(PrimeVideo.mayStart(Vehicle(Gear.N, 0, true)))
        assertFalse(PrimeVideo.mayStart(Vehicle(Gear.UNKNOWN, 0, true)))
        assertFalse(PrimeVideo.mayStart(null))
        assertTrue(PrimeVideo.startGate(Vehicle(Gear.P, 0, true)).showing)
        assertFalse(PrimeVideo.startGate(null).showing)
    }

    @Test fun leavingParkHidesAtOnce() {
        val on = Gate(true)
        assertFalse(PrimeVideo.gate(on, Gear.D, 0, 1_000).showing)
        assertFalse(PrimeVideo.gate(on, Gear.R, 0, 1_000).showing)
        assertFalse(PrimeVideo.gate(on, Gear.N, 0, 1_000).showing)
        assertFalse(PrimeVideo.gate(on, Gear.UNKNOWN, 500, 1_000).showing)   // a real speed, gear unknown
        assertTrue(PrimeVideo.gate(on, Gear.P, 0, 1_000).showing)
        assertTrue(PrimeVideo.gate(on, Gear.P, 900, 1_000).showing)           // P read: a stale speed doesn't hide it
    }

    @Test fun unknownGearHidesAtOnceAndOnlyParkBringsItBack() {
        var g = Gate(true)
        g = PrimeVideo.gate(g, Gear.UNKNOWN, 0, 10_000); assertFalse(g.showing)   // link down = moving, as Driving.parked
        assertFalse(PrimeVideo.gate(Gate(true), null, null, 10_000).showing)
        g = PrimeVideo.gate(g, null, null, 12_000); assertFalse(g.showing)
        assertEquals(10_000L, g.notParkedSince)
        g = PrimeVideo.gate(g, Gear.P, 0, 17_000); assertTrue(g.showing); assertNull(g.notParkedSince)
        assertFalse(PrimeVideo.gate(Gate(false), Gear.UNKNOWN, 0, 0).showing)
    }

    @Test fun unsupportedPages() {
        assertEquals(Page.UNSUPPORTED, PrimeVideo.classify("Your browser is not supported. Please update your browser.", 0))
        assertEquals(Page.UNSUPPORTED, PrimeVideo.classify("Sorry, this browser isn’t supported", 0))
        assertEquals(Page.UNSUPPORTED, PrimeVideo.classify("UNSUPPORTED BROWSER", 3))
        assertEquals(Page.BLANK, PrimeVideo.classify("  \n ", 2))
        assertEquals(Page.BLANK, PrimeVideo.classify(null, 1))
        assertEquals(Page.OK, PrimeVideo.classify("", 0))                    // still loading, no errors: no verdict yet
        assertEquals(Page.OK, PrimeVideo.classify("Home Movies TV Shows Live TV Subscriptions Continue watching The Boys", 4))
    }
}
