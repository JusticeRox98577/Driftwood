package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.media.RadioStation.Known
import org.oceanlive.nova.media.RadioStation.Said

/** The car's radio by name (media/CarRadio.kt): what CoastPlay says, and the radio as before without it. */
class CarRadioTest {
    private val asked = ArrayList<Said>()
    private val radio = RadioStation { asked += it }
    private val harbor = Said("98700", "98.7 FM", "News", "")
    private val song = harbor.copy(title = "Low Tide - The Pilots")
    private val other = Said("101300", "101.3 FM", "", "")
    private fun known(s: Said, line: String = "News") = Known(s.id, "Harbor 98.7", line, null)

    private fun rows(names: List<String>, vararg row: Any?): android.database.Cursor =
        java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(android.database.Cursor::class.java)) { _, m, a ->
            when (m.name) { "getColumnIndex" -> names.indexOf(a[0]); "moveToFirst" -> row.isNotEmpty(); "getString", "getBlob" -> row[a[0] as Int]; else -> error(m.name) }
        } as android.database.Cursor

    @Test fun whatCoastPlaySays() {
        val columns = listOf("name", "text", "logo")
        var pictures = 0
        fun read(r: android.database.Cursor) = CarRadio.known("98700", r) { pictures++; null }
        assertEquals(Known("98700", "Harbor 98.7", "Low Tide - The Pilots", null), read(rows(columns, " Harbor 98.7 ", "Low Tide - The Pilots", byteArrayOf(1))))
        assertEquals(1, pictures)
        assertEquals("no text, no logo", Known("98700", "Harbor 98.7", "", null), read(rows(columns, "Harbor 98.7", null, null))); assertEquals(1, pictures)
        assertNull("not sure", read(rows(columns))); assertNull("no name", read(rows(columns, " ", "News", null)))
        assertNull("an older CoastPlay's columns", read(rows(listOf("live"), "1")))
    }

    @Test fun aStationHasItsNameOnceItIsAnswered() {
        assertNull(radio.of(harbor, true)); assertNull(radio.of(harbor, true)); assertEquals("asked once", listOf(harbor), asked)
        assertFalse("nothing was named yet", radio.named(true))
        radio.answered(harbor, Result.success(known(harbor)))
        assertEquals("Harbor 98.7", radio.of(harbor, true)!!.name)
        // a new song: the old line until the answer
        assertEquals("News", radio.of(song, true)!!.line)
        radio.answered(harbor, Result.success(known(harbor, "too late"))); assertEquals("News", radio.of(song, true)!!.line)
        radio.answered(song, Result.success(known(song, song.title))); assertEquals(song.title, radio.of(song, true)!!.line)
        assertEquals("paused, it is still that station", "Harbor 98.7", radio.of(song, false)!!.name)
        assertEquals(listOf(harbor, song), asked)
    }

    @Test fun anotherStationNeverHasTheNameOfTheOneBefore() {
        radio.of(harbor, true); radio.answered(harbor, Result.success(known(harbor)))
        assertNull(radio.of(other, true)); assertTrue("but nothing else comes up", radio.named(true))
        radio.answered(other, Result.success(null))
        assertNull(radio.of(other, true)); assertFalse("nobody knows it: as before", radio.named(true))
    }

    /** The session stays there with its last station while the radio is off. */
    @Test fun aSilentRadioIsNotAskedAbout() {
        assertNull(radio.of(harbor, false)); assertNull(radio.of(null, true)); assertFalse(radio.named(false)); assertTrue(asked.isEmpty())
    }

    @Test fun aFailureSaysNothingAndItIsAskedAgain() {
        radio.of(harbor, true); radio.answered(harbor, Result.failure(IllegalStateException())); assertNull(radio.of(harbor, true))
        radio.again(); radio.of(harbor, true); radio.answered(harbor, Result.success(known(harbor)))
        radio.again(); assertEquals("Harbor 98.7", radio.of(harbor, true)!!.name)
        radio.answered(harbor, Result.failure(IllegalStateException())); assertEquals("Harbor 98.7", radio.of(harbor, true)!!.name)
        assertEquals(3, asked.size)
    }

    @Test fun `only a station of the car's radio without a logo has the sign of a radio`() {
        val n = NowPlaying("Harbor FM", "", "Radio", CarRadio.PACKAGE, true, 0, 0, 1f, 0, null)
        assertTrue(n.radio)
        assertFalse(n.copy(packageName = "com.spotify.music").radio)
    }
}
