package org.oceanlive.nova.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerfMathTest {

    @Test fun startPhases() {
        val m = PerfMath.StartMarks(process = 1000, createIn = 1400, createOut = 1900, firstFrame = 2600, fullyDrawn = 3100)
        assertEquals(1600L, m.coldMs)
        assertEquals(2100L, m.fullMs)
        assertEquals(listOf(400L, 500L, 700L, 500L), m.phases().map { it.second })
        // not reached yet, or out of order: unknown, never negative
        val early = PerfMath.StartMarks(process = 1000, createIn = 1400)
        assertNull(early.coldMs)
        assertEquals(listOf(400L, null, null, null), early.phases().map { it.second })
        assertNull(PerfMath.span(500, 400))
        assertNull(PerfMath.span(-1, 400))
    }

    /** A process something else started earlier (the service, boot, the back button) isn't a cold start. */
    @Test fun aProcessStartedEarlierCountsFromOnCreate() {
        val m = PerfMath.StartMarks(process = 1000, createIn = 30_000, createOut = 30_400, firstFrame = 31_000, fullyDrawn = 31_500)
        assertTrue(m.processEarly)
        assertEquals(1000L, m.coldMs)
        assertEquals(1500L, m.fullMs)
        assertTrue(PerfMath.logLine(1, m, false, PerfMath.frames(floatArrayOf()), null, null, null, null, null, null)
            .contains("process started earlier"))
        assertFalse(PerfMath.StartMarks(process = 1000, createIn = 1000 + PerfMath.PROCESS_EARLY_MS).processEarly)
    }

    @Test fun frameStatistics() {
        // 90 smooth frames, 8 janky ones, 2 bad ones
        val ms = FloatArray(90) { 10f } + FloatArray(8) { 20f } + FloatArray(2) { 50f }
        val s = PerfMath.frames(ms)
        assertEquals(100, s.frames)
        assertEquals(10f, s.jankPct, 0.001f)
        assertEquals(2f, s.badPct, 0.001f)
        assertEquals(10f, s.p50, 0f)
        assertEquals(10f, s.p90, 0f)
        assertEquals(50f, s.p99, 0f)
        assertTrue(s.line().startsWith("100 frames, 10.0% janky, 2.0% > 33 ms"))
        assertEquals("no frames yet", PerfMath.frames(FloatArray(0)).line())
        // only the first [count] values
        assertEquals(1, PerfMath.frames(floatArrayOf(5f, 99f), count = 1).frames)
    }

    @Test fun theRingKeepsTheNewestFrames() {
        val r = PerfMath.FrameRing(size = 3)
        listOf(1f, 2f, 30f, 4f).forEach(r::add)
        assertEquals(listOf(2f, 30f, 4f), r.snapshot().toList())
        assertEquals(4L, r.total)
        assertEquals(1L, r.totalJank)
        r.clear()
        assertEquals(0, r.snapshot().size)
    }

    private val android8 = """
        Dexopt state:
          [com.other.app]
            path: /data/app/com.other.app-1/base.apk
              x86_64: /data/app/com.other.app-1/oat/x86_64/base.odex[status=kOatUpToDate, compilation_filter=speed]
          [org.oceanlive.nova]
            path: /data/app/org.oceanlive.nova-2/base.apk
              x86_64: /data/app/org.oceanlive.nova-2/oat/x86_64/base.odex[status=kOatUpToDate, compilation_filter=quicken]
          [com.third]
            path: /data/app/com.third-1/base.apk
              x86_64: [status=kOatUpToDate, compilation_filter=speed]
    """.trimIndent()

    private val android9 = """
        Dexopt state:
          [org.oceanlive.nova]
            path: /data/app/org.oceanlive.nova-abc==/base.apk
              x86_64: [status=speed] [reason=cmdline]
          [com.other.app]
            path: /data/app/com.other.app-1/base.apk
              x86_64: [status=quicken] [reason=install]
    """.trimIndent()

    @Test fun theCompileStateAndroidReports() {
        assertEquals("quicken", PerfMath.compileFilter(android8, "org.oceanlive.nova"))   // not another package's line
        assertEquals("speed", PerfMath.compileFilter(android8, "com.other.app"))
        assertNull(PerfMath.compileReason(android8, "org.oceanlive.nova"))
        assertEquals("speed", PerfMath.compileFilter(android9, "org.oceanlive.nova"))
        assertEquals("cmdline", PerfMath.compileReason(android9, "org.oceanlive.nova"))
        assertEquals("quicken", PerfMath.compileFilter(android9, "com.other.app"))
        assertNull(PerfMath.compileFilter(android9, "not.installed"))
        assertNull(PerfMath.compileFilter("", "org.oceanlive.nova"))
        assertTrue(PerfMath.fullyCompiled("speed"))
        assertTrue(PerfMath.fullyCompiled("everything"))
        assertFalse(PerfMath.fullyCompiled("speed-profile"))
        assertFalse(PerfMath.fullyCompiled("quicken"))
        assertFalse(PerfMath.fullyCompiled(null))
    }

    @Test fun theCompileCommandIsDetachedAndNeverForced() {
        val c = org.oceanlive.nova.icc.Grants.compileCommand("org.oceanlive.nova")
        assertTrue(c.startsWith("nohup cmd package compile -m speed org.oceanlive.nova "))
        assertTrue(c.trimEnd().endsWith("&"))
        assertFalse(c.contains(" -f"))
        // every stream off the ADB connection, stdin included, or the ADB command stays open until the compile ends
        assertTrue(c, c.contains("</dev/null"))
        assertTrue(c, c.contains(">/data/local/tmp/") && c.contains("2>&1"))
        // only compiles: never installs, uninstalls or clears anything
        assertFalse(Regex("""\b(install|uninstall|clear|reset)\b""").containsMatchIn(c))
    }

    @Test fun startHistory() {
        var text: String? = null
        for (i in 1..12) text = PerfMath.addRecord(text, PerfMath.StartRecord(100L + i / 6, 1000L + i, 2000L, i % 2 == 0, i.toLong()))
        val all = PerfMath.decode(text)
        assertEquals(10, all.size)                       // the newest ten
        assertEquals(3L, all.first().atMs)
        assertEquals(12L, all.last().atMs)
        assertTrue(all.last().compiled)
        // a broken line is skipped, the rest still read
        assertEquals(1, PerfMath.decode("garbage\n101,1500,2500,1,7").size)
        assertEquals(0, PerfMath.decode(null).size)
        // the median of this version's starts only
        val r = listOf(1500L, 900L, 3000L).map { PerfMath.StartRecord(7, it, -1, true, 0) } + PerfMath.StartRecord(6, 100, -1, true, 0)
        assertEquals(1500L, PerfMath.medianCold(r, 7))
        assertNull(PerfMath.medianCold(r, 8))
    }

    @Test fun theLogLine() {
        val line = PerfMath.logLine(101019, PerfMath.StartMarks(1000, 1200, 1700, 2500, 3000), true,
            PerfMath.frames(floatArrayOf(10f, 20f)), 150_000, 40_000, 30_000, 20_000, 46_500_000, 0)
        assertTrue(line, line.startsWith("start v101019 cold=1500ms home=2000ms"))
        assertTrue(line, line.contains("compiled=speed"))
        assertTrue(line, line.contains("pss=153.6 MB"))
        assertTrue(line, line.contains("apk=46.5 MB"))
        assertEquals("–", PerfMath.mb(null))
    }

    @Test fun whenTheCompileStartsAndNovaRestarts() {
        assertTrue(CompilePolicy.mayStart(-1, 5, parked = true, gearKnown = true, speedKmh = 0.0))
        assertFalse(CompilePolicy.mayStart(5, 5, parked = true, gearKnown = true, speedKmh = 0.0))        // done for this version
        assertFalse(CompilePolicy.mayStart(-1, 5, parked = false, gearKnown = true, speedKmh = 0.0))      // in D at a light
        assertTrue(CompilePolicy.mayStart(-1, 5, parked = false, gearKnown = false, speedKmh = null))     // no car data at all
        assertFalse(CompilePolicy.mayStart(-1, 5, parked = false, gearKnown = false, speedKmh = 40.0))    // moving
        // only once the car has stood for QUIET_MS without a break: a P read right after a restart isn't enough
        assertFalse(CompilePolicy.mayStart(-1, 5, parked = true, gearKnown = true, speedKmh = 0.0, stillForMs = 0))
        assertFalse(CompilePolicy.mayStart(-1, 5, parked = true, gearKnown = true, speedKmh = 0.0, stillForMs = CompilePolicy.QUIET_MS - 1))
        assertTrue(CompilePolicy.mayStart(-1, 5, parked = true, gearKnown = true, speedKmh = 0.0, stillForMs = CompilePolicy.QUIET_MS))
        assertFalse(CompilePolicy.mayStart(-1, 5, parked = false, gearKnown = true, speedKmh = 0.0, stillForMs = 600_000))
        assertTrue(CompilePolicy.stillNow(parked = false, gearKnown = false, speedKmh = 1.0))
        assertFalse(CompilePolicy.stillNow(parked = false, gearKnown = true, speedKmh = 0.0))
        fun restart(parked: Boolean = true, front: Boolean = true, idle: Long = 200_000, cam: Boolean = false, overlay: Boolean = false,
                    guiding: Boolean = false, voice: Boolean = false, install: Boolean = false, audio: Boolean = false,
                    staying: Boolean = false) =
            CompilePolicy.mayRestart(parked, front, idle, cam, overlay, guiding, voice, install, audio, staying)
        assertTrue(restart())
        assertFalse(restart(parked = false))
        assertFalse(restart(front = false))
        assertFalse(restart(idle = 30_000))
        assertFalse(restart(cam = true))
        assertFalse(restart(overlay = true))
        assertFalse(restart(guiding = true))
        assertFalse(restart(audio = true))           // Nova's own radio or music would be cut off
        assertFalse(restart(voice = true))
        assertFalse(restart(install = true))
        assertFalse(restart(staying = true))         // camping or dog mode: a restart would end it
    }

    @Test fun startWorkWaitsForTheFirstFrame() {
        val q = StartQueue<String>()
        assertFalse(q.add("gps"))
        assertFalse(q.add("chores"))
        assertEquals(listOf("gps", "chores"), q.openNow())
        assertTrue(q.open)
        assertTrue(q.add("late"))                       // after opening: runs at once
        assertEquals(emptyList<String>(), q.openNow())  // opening twice runs nothing twice
    }

    @Test fun theBackdropDrift() {
        assertEquals(0f, org.oceanlive.nova.ui.driftPhase(0), 0f)
        assertEquals(.5f, org.oceanlive.nova.ui.driftPhase(10_000), 1e-6f)
        assertEquals(1f, org.oceanlive.nova.ui.driftPhase(20_000), 1e-6f)
        assertEquals(.5f, org.oceanlive.nova.ui.driftPhase(30_000), 1e-6f)
        assertEquals(0f, org.oceanlive.nova.ui.driftPhase(40_000), 1e-6f)
        assertEquals(.25f, org.oceanlive.nova.ui.driftPhase(45_000), 1e-6f)
    }
}
