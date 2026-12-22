package org.oceanlive.nova.nav.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StyleCacheTest {
    @get:Rule val dir = TemporaryFolder()

    private val style = """{"version":8,"layers":[{"id":"background","type":"background"}]}"""
    private fun file() = File(dir.root, "nav/style-oceanlive.json")

    @Test fun keepsAStyleWithItsVersion() {
        val f = file()
        assertNull(StyleCache.read(f))
        assertTrue(StyleCache.save(f, style, "aaaa"))
        assertEquals(style, StyleCache.read(f))
        assertEquals("aaaa", StyleCache.version(f))
        val newer = style.replace("background", "earth")
        assertTrue(StyleCache.save(f, newer, null))
        assertEquals(newer, StyleCache.read(f))
        assertNull(StyleCache.version(f))
        assertEquals(listOf(f.name), f.parentFile!!.list()!!.toList())       // no temp file left
    }

    /** The power went during a write (a build before this one wrote in place): never shown, never kept for a day. */
    @Test fun aDamagedCopyIsDeleted() {
        val f = file()
        for (bad in listOf("", style.take(40), "{}", """{"layers":[]}""")) {
            assertTrue(StyleCache.save(f, bad, "aaaa"))
            assertNull(bad, StyleCache.read(f))
            assertFalse(f.exists())
            assertNull(StyleCache.version(f))
        }
    }

    @Test fun aStyleThatCantBeKeptIsNoError() {
        val f = File(dir.newFile("nav"), "style.json")                        // the folder can't be made
        assertFalse(StyleCache.save(f, style, "aaaa"))
        assertNull(StyleCache.read(f))
    }
}
