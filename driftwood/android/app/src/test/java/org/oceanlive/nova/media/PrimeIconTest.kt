package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrimeIconTest {
    @Test fun prefersTheAppleTouchIconAndResolvesRelativeAddresses() {
        val html = """<head><link rel="icon" href="/fav-32.png"><link rel='apple-touch-icon' sizes="180x180" href="/img/touch.png?a=1&amp;b=2"></head>"""
        assertEquals("https://www.primevideo.com/img/touch.png?a=1&b=2", PrimeIcon.iconUrl(html))
    }

    @Test fun fallsBackToIconThenFavicon() {
        assertEquals("https://m.media-amazon.com/i.png",
            PrimeIcon.iconUrl("""<link href="https://m.media-amazon.com/i.png" rel="shortcut icon">"""))
        assertEquals("https://www.primevideo.com/favicon.ico", PrimeIcon.iconUrl("<html></html>"))
    }

    @Test fun onlyFetchesFromAmazonOverHttps() {
        assertTrue(PrimeIcon.allowed("https://www.primevideo.com/favicon.ico"))
        assertFalse(PrimeIcon.allowed("http://www.primevideo.com/favicon.ico"))
        assertFalse(PrimeIcon.allowed("https://evil.example/icon.png"))
    }

    @Test fun followsRedirectsOnlyWithinAmazon() {
        assertEquals("https://www.primevideo.com/offers", PrimeIcon.redirect("https://www.primevideo.com/", "/offers"))
        assertEquals(null, PrimeIcon.redirect("https://www.primevideo.com/", "https://evil.example/icon.png"))
        assertEquals(null, PrimeIcon.redirect("https://www.primevideo.com/", "http://www.primevideo.com/icon.png"))
        assertEquals(null, PrimeIcon.redirect("https://www.primevideo.com/", null))
    }
}
