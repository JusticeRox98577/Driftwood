package org.oceanlive.nova.car

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** The utilities' pictures that come with Driftwood (tools/energy-rates/make_icons.py). That each can be drawn: ElectricityRatesScreensTest. */
class UtilityIconsTest {
    private val folder = File("src/main/assets/${UtilityIcons.FOLDER}")
    private val index = File(folder, "index.txt").bufferedReader().use(UtilityIcons::read)
    private val all = File("src/main/assets/${RateBook.FILE}").bufferedReader().use(RateBook::utilities)
    private fun icon(name: String) = index[all.single { it.name == name }.number]

    /** By the number alone: each name is there once, so a saved plan's utility is found again; those of one name in two states are one utility. */
    @Test fun foundByNumber() {
        assertEquals(all.size, all.map { it.name }.toSet().size)
        assertTrue(all.all { u -> u.number.all { it.isDigit() } }); assertTrue(all.count { it.number.isEmpty() } < 5)
        assertEquals("only utilities of the list", emptySet<String>(), index.keys - all.map { it.number }.toSet())
        assertEquals("a line each", File(folder, "index.txt").readLines().size, index.size)
        assertEquals("14328", all.single { it.name == "Pacific Gas & Electric Co" }.number); assertEquals("16609", all.single { it.name == "San Diego Gas & Electric Co" }.number)
        assertNotNull(icon("Pacific Gas & Electric Co")); assertEquals(icon("PacifiCorp"), icon("PacifiCorp (Utah)"))
        assertTrue("${index.size}", index.size > 1_400)
    }

    /** Like names are not one company: the cooperative in Iowa and the company in Michigan, towns of one name, and neighbors that had each other's picture once. */
    @Test fun likeNamesAreNotMixedUp() {
        assertNotEquals(icon("Consumers Energy")?.file, icon("Consumers Energy Co")!!.file)
        for (town in listOf("City of Lebanon", "City of Jackson", "City of Princeton", "City of Columbus", "City of Newberry")) {
            val of = all.filter { it.name.startsWith("$town, ") }.mapNotNull { index[it.number]?.file }
            assertTrue(town, of.size > 1); assertEquals(town, of.size, of.toSet().size)
        }
        val once = listOf("12840", "16219", "20792", "13704", "19396").map { index[it]!!.file }; assertEquals(once.size, once.toSet().size)
    }

    /** Without a picture, or an unknown number: none, which the list shows as the plug. */
    @Test fun noneIsNone() {
        assertNull(index[""]); assertNull(index["0"])
        val none = all.filter { it.number !in index }; assertTrue("${none.size}", none.size in 100..1_200)
    }

    /** Every file is a WebP that somebody has, each there once, small, and none is missing. */
    @Test fun files() {
        val named = index.values.flatMap { listOfNotNull(it.file, it.onDark) }.toSet()
        val there = folder.listFiles()!!.filter { it.extension == "webp" }
        assertEquals(named, there.map { it.name }.toSet())
        assertEquals(there.size, there.map { it.readBytes().toList() }.toSet().size)
        for (f in there) { val b = f.readBytes(); assertEquals(f.name, "RIFF" to "WEBP", String(b, 0, 4) to String(b, 8, 4)); assertTrue(f.name, b.size < 12_000) }
        assertTrue("${there.sumOf { it.length() }}", there.sumOf { it.length() } < 2_200_000)
    }

    @Test fun neverStretchedOrEnlarged() {
        assertEquals(44 to 22, UtilityIcons.size(64, 32, 44)); assertEquals(11 to 44, UtilityIcons.size(16, 64, 44))
        assertEquals(30 to 24, UtilityIcons.size(30, 24, 44)); assertEquals(44 to 1, UtilityIcons.size(64, 1, 44))
    }

    @Test fun theDarkVersionIsForDarkOnly() {
        val two = index.values.first { it.onDark != null }
        assertEquals(two.onDark, two.file(dark = true)); assertEquals(two.file, two.file(dark = false))
        val one = UtilityIcons.read("7\ta.webp\tdl\t\n".reader().buffered())["7"]!!
        assertEquals("a.webp", one.file(dark = true)); assertTrue(one.edge(true) && one.edge(false))
        assertFalse(UtilityIcons.read("7\ta.webp\td\t\n".reader().buffered())["7"]!!.edge(dark = false))
    }

    /** Those with a licence are named with it, and the note is there. */
    @Test fun notice() {
        val t = File("src/main/assets/utility-icons.NOTICE").readText()
        for (w in listOf("trademarks of their owners", "not under this project's MIT License", "removed", "Liberty new logo.png, by Dmitry.semin1231: CC BY-SA 4.0")) assertTrue(w, w in t)
    }
}
