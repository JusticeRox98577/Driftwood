package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's "Detection details" overlay: raw values and why each slot is drawn or not, in words. */
class RoadDetailsTest {
    private val s1 = RoadProps.slot(1)

    private fun sample(p: org.oceanlive.nova.icc.VhalProps.Prop, v: String?, at: Long = 900L, err: String? = null) =
        p.name to RawSample(p.name, v, err, at)

    private fun track(confirmed: Boolean = true, clutter: Boolean = false) = RoadSmoother.TrackDebug(
        1, 8, confirmed, 26f, 0f, 0.5f, 3.4f, 0f, 0.5f, 1, ObjClass.CAR, false, 5, 5, clutter = clutter)

    private val car = RoadObject(1, 8, 26f, 3.4f, 1.85f, 4.4f, null, ObjClass.CAR, false, null, 14, 900L)

    @Test fun theRawValuesAsTheCarSentThem() {
        val raw = mapOf(sample(s1.id, "8"), sample(s1.classification, "0"), sample(s1.longDist, "26.000000"),
            sample(s1.longSign, "0"), sample(s1.latDist, "3.400000"), sample(s1.latSign, "1"), sample(s1.length, "4.4"),
            sample(s1.width, "1.0"), sample(s1.conf, null, err = "no response"))
        assertEquals("id 8 cls 0 long 26.0/0 lat 3.4/1 len 4.4 w 1.0 conf ! \u00b7 100 ms", RoadDetails.values(s1, raw, 1_000L))
        assertEquals("id ? cls ? long ?/? lat ?/? len ? w ? conf ? \u00b7 -", RoadDetails.values(s1, emptyMap(), 1_000L))
        assertEquals("26.0", RoadDetails.compact("26.000000"))
        assertEquals("1", RoadDetails.compact("1"))
        assertEquals("abc", RoadDetails.compact("abc"))
    }

    @Test fun whyEachSlotIsShownOrNot() {
        assertEquals(RoadDetails.NOT_READ to false, RoadDetails.verdict(null, null))
        val shown = RoadDetails.verdict(RoadDecode.Decoded(car, null), track())
        assertTrue(shown.second)
        assertEquals("shown: car 26.0 m ahead, 3.4 m left, lane 1", shown.first)
        assertEquals("new 26.0 m ahead, 3.4 m left: confirming" to false, RoadDetails.verdict(RoadDecode.Decoded(car, null), track(confirmed = false)))
        assertEquals("hidden: standing beside the road (26.0 m ahead, 3.4 m left)" to false,
            RoadDetails.verdict(RoadDecode.Decoded(car, null), track(clutter = true)))
        assertEquals("dropped: unknown sign code (lat: 2)" to false,
            RoadDetails.verdict(RoadDecode.Decoded(null, "unknown sign code (lat: 2)"), null))
        assertEquals(RoadDecode.EMPTY_MARKER to false, RoadDetails.verdict(RoadDecode.Decoded(null, RoadDecode.EMPTY_MARKER), null))
        // a held object (its position reads 0 between updates) is still drawn
        assertEquals("held: position reads 0 between updates" to true,
            RoadDetails.verdict(RoadDecode.Decoded(null, RoadDecode.POSITION_BETWEEN_UPDATES), track()))
        // a kept axis is said
        val noted = RoadDetails.verdict(RoadDecode.Decoded(car, null, "lateral 0 between updates: kept"), track())
        assertTrue(noted.first.endsWith("(lateral 0 between updates: kept)"))
        assertTrue(RoadDetails.verdict(RoadDecode.Decoded(car.copy(longM = -8f, latM = -3.5f), null), track()).first
            .contains("8.0 m behind, 3.5 m right"))
    }

    @Test fun eightRowsAndASummary() {
        val rows = RoadDetails.rows(emptyMap(), mapOf(1 to RoadDecode.Decoded(car, null)), listOf(track()), 1_000L)
        assertEquals((1..8).toList(), rows.map { it.slot })
        assertTrue(rows[0].shown)
        assertFalse(rows[1].shown)
        val sum = RoadDetails.summary(RoadScene(Status.OK, readsPerSec = 10f), rows, 1)
        assertEquals("ok \u00b7 shown 1 of 1 decoded \u00b7 snapshot every 250 ms \u00b7 10.0 conn/s", sum)
    }
}
