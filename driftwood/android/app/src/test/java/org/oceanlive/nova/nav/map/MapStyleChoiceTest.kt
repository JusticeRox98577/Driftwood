package org.oceanlive.nova.nav.map

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.nav.map.MapStyleChoice.Kind

class MapStyleChoiceTest {
    private val gw = "https://hardware.oceanlive.org"
    private val own = "$gw/api/maps/styles/oceanlive-dark.json"
    private val ofm = "https://tiles.openfreemap.org"

    @After fun reset() = MapStyleChoice.Session.resetForTest()

    /** The gateway's list while our tiles answer (hardware/src/maps.ts tilesInfo). */
    private fun ownList() = JSONObject()
        .put("style_url", "$ofm/styles/liberty")
        .put("styles", JSONObject().put("oceanlive-dark", own).put("oceanlive-light", "$gw/api/maps/styles/oceanlive-light.json")
            .put("liberty", "$ofm/styles/liberty").put("bright", "$ofm/styles/bright").put("positron", "$ofm/styles/positron"))
        .put("fallback_style_url", "$ofm/styles/liberty")
        .toString()

    /** The list while they don't (OpenFreeMap only). */
    private fun ofmList() = JSONObject()
        .put("style_url", "$ofm/styles/liberty")
        .put("styles", JSONObject().put("liberty", "$ofm/styles/liberty").put("bright", "$ofm/styles/bright").put("positron", "$ofm/styles/positron"))
        .toString()

    @Test fun oursFirstThenOpenFreeMapDark() {
        val c = MapStyleChoice.candidates(ownList(), gw, fellBack = false)
        assertEquals(MapStyleChoice.Candidate(own, Kind.OCEAN_LIVE), c[0])
        assertEquals(MapStyleChoice.Candidate("$ofm/styles/dark", Kind.OPENFREEMAP), c[1])
        assertEquals(listOf("$ofm/styles/positron", "$ofm/styles/liberty"), c.drop(2).map { it.url })
        assertEquals(true, MapStyleChoice.offersOwn(ownList()))
        assertEquals(false, MapStyleChoice.offersOwn(ofmList()))
        assertEquals(null, MapStyleChoice.offersOwn("not json"))
        assertEquals(1, c.count { it.kind == Kind.OCEAN_LIVE })
    }

    @Test fun afterFallingBackOnlyOpenFreeMap() {
        val c = MapStyleChoice.candidates(ownList(), gw, fellBack = true)
        assertTrue(c.isNotEmpty())
        assertTrue(c.all { it.kind == Kind.OPENFREEMAP })
        assertEquals("$ofm/styles/dark", c[0].url)
    }

    @Test fun listWithoutOurStyleMeansOurTilesAreDown() {
        val c = MapStyleChoice.candidates(ofmList(), gw, fellBack = false)
        assertEquals(listOf("$ofm/styles/dark", "$ofm/styles/positron", "$ofm/styles/liberty"), c.map { it.url })
        assertTrue(c.all { it.kind == Kind.OPENFREEMAP })
    }

    @Test fun unreadableListTriesOursAtItsUsualPlaceThenOpenFreeMap() {
        assertEquals(listOf(MapStyleChoice.Candidate(own, Kind.OCEAN_LIVE), MapStyleChoice.Candidate(MapStyleChoice.OPENFREEMAP_DARK, Kind.OPENFREEMAP)),
            MapStyleChoice.candidates(null, "$gw/", fellBack = false))
        assertEquals(listOf(MapStyleChoice.Candidate(MapStyleChoice.OPENFREEMAP_DARK, Kind.OPENFREEMAP)),
            MapStyleChoice.candidates("not json", gw, fellBack = true))
    }

    @Test fun plainHttpUrlsAreIgnored() {
        val list = JSONObject().put("styles", JSONObject().put("oceanlive-dark", "http://evil.example/s.json")
            .put("positron", "$ofm/styles/positron")).toString()
        val c = MapStyleChoice.candidates(list, gw, fellBack = false)
        assertTrue(c.none { it.kind == Kind.OCEAN_LIVE })
        assertTrue(c.all { it.url.startsWith("https://") })
    }

    @Test fun tilesFailingInARowTripOnce() {
        val h = MapStyleChoice.TileHealth(limit = 3)
        assertFalse(h.onError()); assertFalse(h.onError())
        h.onLoaded()   // one tile loaded: a dead spot, not a broken server
        assertFalse(h.onError()); assertFalse(h.onError())
        assertTrue(h.onError())
        assertFalse(h.onError())   // only once
    }

    @Test fun sessionFallsBackOnceThenRetriesOursLater() {
        val s = MapStyleChoice.Session
        assertFalse(s.fellBack)
        assertTrue(s.fallBack())
        assertFalse(s.fallBack())
        assertTrue(s.fellBack)
        val t = 1_000_000L
        s.resetForTest()
        assertTrue(s.fallBack(t))
        assertTrue(s.fellBackAt(t + MapStyleChoice.Session.RETRY_MS - 1))
        assertFalse(s.fellBackAt(t + MapStyleChoice.Session.RETRY_MS))   // expired: ours is tried again
        assertTrue(s.fallBack(t + MapStyleChoice.Session.RETRY_MS))      // and can fall back again
        assertEquals(null, s.active.value)
        s.loaded(Kind.OPENFREEMAP)
        assertEquals(Kind.OPENFREEMAP, s.active.value)
    }

    @Test fun attributionCreditsOpenStreetMapAlways() {
        assertEquals("© OpenStreetMap contributors, Protomaps", MapStyleChoice.attribution(Kind.OCEAN_LIVE))
        assertTrue("OpenFreeMap" in MapStyleChoice.attribution(Kind.OPENFREEMAP))
        for (k in listOf(Kind.OCEAN_LIVE, Kind.OPENFREEMAP, null)) assertTrue("© OpenStreetMap contributors" in MapStyleChoice.attribution(k))
    }

    /** The list as hardware/src/maps.ts serves it now: versioned URLs and style_versions. */
    private fun versionedList(light: Boolean = true) = JSONObject()
        .put("style_url", "$ofm/styles/liberty")
        .put("styles", JSONObject().put("oceanlive-dark", "$own?v=aaaa11112222")
            .apply { if (light) put("oceanlive-light", "$gw/api/maps/styles/oceanlive-light.json?v=bbbb33334444") }
            .put("liberty", "$ofm/styles/liberty").put("positron", "$ofm/styles/positron"))
        .put("style_versions", JSONObject().put("oceanlive-dark", "aaaa11112222").apply { if (light) put("oceanlive-light", "bbbb33334444") })
        .toString()

    @Test fun nightPicksOurDarkStyleWithItsVersion() {
        val c = MapStyleChoice.candidates(versionedList(), gw, fellBack = false, night = true)
        assertEquals(MapStyleChoice.Candidate("$own?v=aaaa11112222", Kind.OCEAN_LIVE, "aaaa11112222", night = true), c[0])
        assertEquals(MapStyleChoice.Candidate("$ofm/styles/dark", Kind.OPENFREEMAP, null, night = true), c[1])
    }

    @Test fun dayPicksOurLightStyleThenOpenFreeMapsLightOnes() {
        val c = MapStyleChoice.candidates(versionedList(), gw, fellBack = false, night = false)
        assertEquals(MapStyleChoice.Candidate("$gw/api/maps/styles/oceanlive-light.json?v=bbbb33334444", Kind.OCEAN_LIVE, "bbbb33334444", night = false), c[0])
        assertEquals(listOf("$ofm/styles/positron", "$ofm/styles/liberty", "$ofm/styles/dark"), c.drop(1).map { it.url })
        assertEquals(listOf(false, false, true), c.drop(1).map { it.night })
        // an older list with only our dark style: that one by day too (marked dark, so the casing is white)
        val old = MapStyleChoice.candidates(versionedList(light = false), gw, fellBack = false, night = false)
        assertEquals(Kind.OCEAN_LIVE, old[0].kind); assertTrue(old[0].night); assertEquals("aaaa11112222", old[0].version)
        // unreadable list: our light style at its usual place
        assertEquals("$gw/api/maps/styles/oceanlive-light.json", MapStyleChoice.candidates(null, gw, fellBack = false, night = false)[0].url)
    }

    @Test fun versionFromListElseFromUrlAndCacheKeyedByIt() {
        assertEquals("abc123", MapStyleChoice.queryVersion("$own?v=abc123"))
        assertEquals("abc123", MapStyleChoice.queryVersion("$own?x=1&v=abc123#f"))
        assertEquals(null, MapStyleChoice.queryVersion(own))
        assertEquals(null, MapStyleChoice.queryVersion("$own?v=../../etc"))
        assertEquals(mapOf("oceanlive-dark" to "aaaa11112222", "oceanlive-light" to "bbbb33334444"), MapStyleChoice.versions(versionedList()))
        assertEquals(emptyMap<String, String>(), MapStyleChoice.versions(ownList()))
        assertEquals(emptyMap<String, String>(), MapStyleChoice.versions("nope"))
        // URL-only version (no style_versions)
        val urlOnly = JSONObject().put("styles", JSONObject().put("oceanlive-dark", "$own?v=cafe01")).toString()
        assertEquals("cafe01", MapStyleChoice.candidates(urlOnly, gw, fellBack = false)[0].version)
        assertEquals(null, MapStyleChoice.candidates(ownList(), gw, fellBack = false)[0].version)
        // a cached copy: kept while the server's version is unknown or the same, fetched again when it changed
        assertTrue(MapStyleChoice.cacheMatches(null, null))
        assertTrue(MapStyleChoice.cacheMatches("aaaa", null))
        assertTrue(MapStyleChoice.cacheMatches("aaaa", "aaaa"))
        assertFalse(MapStyleChoice.cacheMatches("aaaa", "bbbb"))
        assertFalse(MapStyleChoice.cacheMatches(null, "bbbb"))   // a copy from before versions: fetched again
    }

    @Test fun listIsReadAgainAfterItsTtl() {
        val s = MapStyleChoice.Session
        assertTrue(s.listDue(5_000L))
        s.listReadAt = 1_000L
        assertFalse(s.listDue(1_000L + MapStyleChoice.Session.LIST_TTL_MS - 1))
        assertTrue(s.listDue(1_000L + MapStyleChoice.Session.LIST_TTL_MS))
        assertTrue(s.listDue(500L))   // clock went back (reboot): read again
    }

    @Test fun aListThatDidntComeIsNotAskedForAgainAtOnce() {
        val s = MapStyleChoice.Session
        s.listFailedAt = 1_000L
        assertTrue(s.listFailedLately(1_000L))
        assertFalse(s.listDue(1_000L + s.LIST_RETRY_MS - 1))
        assertTrue(s.listDue(1_000L + s.LIST_RETRY_MS))
        assertFalse(s.listFailedLately(500L))   // clock went back (reboot)
        s.listFailedAt = 0L
        assertTrue(s.listDue(1_000L))
    }

    @Test fun aFreshOpenFreeMapCopyWaitsForOursWhileTheServerOffersIt() {
        val s = MapStyleChoice.Session
        assertFalse(s.freeMapFirst(5_000L))            // nothing known yet: the server is asked first
        s.checkedList = true; s.offersOwn = true
        assertFalse(s.freeMapFirst(5_000L))            // ours is offered: fetched, not left for a day
        s.listFailedAt = 5_000L
        assertFalse(s.freeMapFirst(5_000L))
        s.offersOwn = false
        assertTrue(s.freeMapFirst(5_000L))
        s.offersOwn = true
        s.fallBack()
        assertTrue(s.freeMapFirst(5_000L))             // ours was given up for a while
        s.resetForTest()
        s.listFailedAt = 5_000L
        assertTrue(s.freeMapFirst(6_000L))             // the server doesn't answer: the copy at once
    }
}
