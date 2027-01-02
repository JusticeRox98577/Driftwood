package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.DriverDisplaySettings.Setting
import java.io.File

/**
 * What may go out to the driver display: its brightness and its day or night look, with their few values, on the owner's car with
 * the switch on, and nothing else ever. The numbers beside them in the same service switch warning lights or reset the display.
 */
class DriverDisplaySettingsTest {
    private val out = ArrayList<Triple<Int, Int, Int>>()
    private var owner = true; private var demo = false; private var gone = true; private var answers = true

    @Before fun setUp() {
        DriverDisplaySettings.resetForTest()
        DriverDisplaySettings.owner = { owner }; DriverDisplaySettings.demo = { demo }; DriverDisplaySettings.launcherGone = { gone }
        DriverDisplaySettings.out = { c, n, v -> if (answers) out += Triple(c, n, v); answers }
    }
    @After fun back() = DriverDisplaySettings.resetForTest()

    @Test fun nothingButTheseTwo() {
        DriverDisplaySettings.follows = true
        for (round in 1..2) for (s in Setting.entries) for (v in -40_000..40_000) { DriverDisplaySettings.send(s, v) }
        val allowed = (1..10).map { Triple(1, 33099, it) } + (0..1).map { Triple(1, 33102, it) }
        assertEquals(allowed.toSet(), out.toSet())
        assertEquals(listOf(33099, 33102), Setting.entries.map { it.number })
    }

    /** No other file knows the service, and this one has no other way to it than [DriverDisplaySettings.send]. */
    @Test fun oneWayOutOnly() {
        val files = File("src/main/java").walk().filter { it.extension == "kt" }.toList()
        val name = listOf("ETHCluster", "SettingService").joinToString("")
        assertEquals(listOf("DriverDisplaySettings.kt"), files.filter { name in it.readText() || "IClusterSetting" in it.readText() }.map { it.name })
        val code = files.first { it.name == "DriverDisplaySettings.kt" }.readText()
        assertEquals("one place talks to the service", 1, Regex("""\.transact\(""").findAll(code).count())
        assertEquals("one call of it", 1, Regex("""\bout\(""").findAll(code).count())
        assertEquals("the one number of a call", listOf("SET"), Regex("""out\((\w+), s\.number, value\)""").findAll(code).map { it.groupValues[1] }.toList())
        assertEquals("the numbers it knows", listOf("33099", "33102"), Regex("""\b\d{5}\b""").findAll(code).map { it.value }.toList())
        assertTrue("never started or ended with Driftwood", "connection, 0)" in code)
        for (w in listOf("startService", "stopService", "unbindService", "BIND_AUTO_CREATE")) assertFalse(w, w in code)
    }

    @Test fun onlyWhereItMayBeTried() {
        fun all() = Setting.entries.map { DriverDisplaySettings.send(it, it.values.first) }
        owner = false; all().forEach { assertNotNull(it) }; assertFalse(DriverDisplaySettings.here())
        owner = true; assertNotNull("its switch counts on the owner's car too", DriverDisplaySettings.send(Setting.BRIGHTNESS, 5)); assertFalse(DriverDisplaySettings.here())
        DriverDisplaySettings.follows = true
        demo = true; all().forEach { assertNotNull(it) }
        demo = false; gone = false; all().forEach { assertNotNull(it) }
        assertEquals(emptyList<Any>(), out)
        gone = true; all().forEach { assertNull(it) }; assertEquals(2, out.size)
    }

    /** The switch opens the brightness alone, with the same few steps and the same other rules. */
    @Test fun theSwitchIsForTheBrightnessAlone() {
        owner = false
        assertFalse(DriverDisplaySettings.here())
        DriverDisplaySettings.follows = true
        assertTrue("a page that is open sees it at once", DriverDisplaySettings.followsFlow.value)
        assertTrue(DriverDisplaySettings.here()); assertFalse(DriverDisplaySettings.here(Setting.LOOK))
        for (s in Setting.entries) for (v in -20..40) DriverDisplaySettings.send(s, v)
        assertEquals((1..10).map { Triple(1, 33099, it) }, out)
        gone = false; assertNotNull(DriverDisplaySettings.send(Setting.BRIGHTNESS, 6)); assertFalse(DriverDisplaySettings.here())
        gone = true; demo = true; assertNotNull(DriverDisplaySettings.send(Setting.BRIGHTNESS, 6)); assertEquals(10, out.size)
    }

    /** The car's service may take its time, or hang: the page and the switch, on the main thread, never wait for it. */
    @Test(timeout = 10_000) fun aSlowServiceHoldsNobodyUp() {
        DriverDisplaySettings.follows = true
        val asked = java.util.concurrent.CountDownLatch(1); val go = java.util.concurrent.CountDownLatch(1)
        assertNull(DriverDisplaySettings.send(Setting.BRIGHTNESS, 6))
        DriverDisplaySettings.out = { _, _, _ -> asked.countDown(); go.await(); true }
        val t = kotlin.concurrent.thread { DriverDisplaySettings.send(Setting.BRIGHTNESS, 8) }
        asked.await()
        assertEquals(6, DriverDisplaySettings.last(Setting.BRIGHTNESS))
        DriverDisplaySettings.resetForTest()                          // forgets, as the switch does
        assertNull(DriverDisplaySettings.last(Setting.BRIGHTNESS))
        go.countDown(); t.join()
        assertNull("what was on its way as it was forgotten is sent anew", DriverDisplaySettings.last(Setting.BRIGHTNESS))
    }

    @Test fun oncePerChange() {
        DriverDisplaySettings.follows = true
        assertNull(DriverDisplaySettings.send(Setting.BRIGHTNESS, 7)); assertNull(DriverDisplaySettings.send(Setting.BRIGHTNESS, 7))
        assertEquals(1, out.size); assertEquals(7, DriverDisplaySettings.last(Setting.BRIGHTNESS))
        // nobody there: tried again the next time
        answers = false; assertNotNull(DriverDisplaySettings.send(Setting.BRIGHTNESS, 8)); assertEquals(7, DriverDisplaySettings.last(Setting.BRIGHTNESS))
        answers = true; assertNull(DriverDisplaySettings.send(Setting.BRIGHTNESS, 8)); assertEquals(2, out.size)
    }
}
