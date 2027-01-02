package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Who delivers where (assets/rates/us_zips.dat, tools/energy-rates/make_zips.py). */
class UtilityAreasTest {
    private val areas = File("src/main/assets/${UtilityAreas.FILE}").inputStream().use(UtilityAreas::read)
    private val book = File("src/main/assets/${RateBook.FILE}").bufferedReader().use(RateBook::utilities).map { it.name }.toSet()

    @Test fun byZip() {
        assertEquals(listOf("Public Service Co of Colorado"), areas.at("80202"))
        assertEquals("Commonwealth Edison Co", areas.at("60601").first())
        assertEquals("a town the source doesn't have", "City of Pratt, Kansas", areas.at("67124").first())
        assertEquals("CenterPoint Energy", areas.at("77002").first()); assertEquals("Oncor Electric Delivery Company LLC", areas.at("75201").first())
        assertEquals("before the city's small one", listOf("Pacific Gas & Electric Co", "City & County of San Francisco"), areas.at("94105").take(2))
        for (z in listOf("44114", "43215")) assertTrue(z, "Ohio Edison Co" in areas.at(z)); assertTrue("Ohio Power Co" in areas.at("43215"))
        assertEquals("City of Chattanooga, Tennessee", areas.at("37402").first()); assertFalse("City of Chattanooga, Georgia" in areas.at("37402"))
        assertTrue("the one for its state", "PacifiCorp (Utah)" in areas.at("84101")); assertFalse("PacifiCorp (Oregon)" in areas.at("84101"))
    }

    /** Where there is no such ZIP code. */
    @Test fun noneIsNone() { for (z in listOf("00000", "99999", "x")) assertEquals(z, emptyList<String>(), areas.at(z)) }

    @Test fun nearest() {
        fun near(lat: Double, lon: Double) = areas.near(lat, lon)
        assertEquals("Public Service Co of Colorado", near(39.74, -104.99).first())
        assertEquals("Commonwealth Edison Co", near(41.88, -87.63).first())
        assertEquals("City of Pratt, Kansas", near(37.644, -98.738).first())
        assertEquals(10, near(39.74, -104.99).size); assertEquals(10, near(39.74, -104.99).toSet().size)
        for ((lat, lon) in listOf(48.85 to 2.35, 0.0 to 0.0, 30.0 to -60.0, -90.0 to -180.0, 90.0 to 0.0)) assertEquals("$lat $lon", emptyList<String>(), near(lat, lon))
        assertTrue("few out there", near(64.5, -165.4).size in 1..9)
    }

    /** Every name is one of the book's as it is there: else make_zips.py is to be run again. */
    @Test fun namesAreTheBooks() {
        val lines = File("src/main/assets/${UtilityAreas.FILE}").readBytes().toString(Charsets.ISO_8859_1).lineSequence()
        val n = lines.first().split(' ')[2].toInt(); assertTrue("$n", n > 2_000)
        for (z in 501..99950) for (name in areas.at(z.toString().padStart(5, '0'))) assertTrue(name, name in book)
        assertTrue(File("src/main/assets/${UtilityAreas.FILE}").length() < 700_000)
    }

    @Test fun typed() {
        for ((t, z) in listOf("80202" to "80202", " 80202 " to "80202", "80202-1234" to "80202", "8020" to null, "802021234567" to null, "a80202" to null, "" to null)) assertEquals(t, z, UtilityAreas.zip(t))
        assertTrue(UtilityAreas.zipBegun("802")); for (t in listOf("", "80202", "80a", "a")) assertFalse(t, UtilityAreas.zipBegun(t))
    }

    @Test fun notice() { val t = File("src/main/assets/utility-areas.NOTICE").readText(); for (w in listOf("Huggins, J.", "github.com/cariacou/wattalog", "National Laboratory of the Rockies", "CC BY 4.0", "Changed", "Census")) assertTrue(w, w in t) }
}
