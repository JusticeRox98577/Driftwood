package org.oceanlive.nova.route

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.net.SocketTimeoutException
import java.nio.file.Files

/** The planner's time limits, bounded reads and disk cache (PoliteHttp, Deadline, RouteCache). */
class RouteHttpTest {
    @Test fun waitingForTheHostsTurnCountsAgainstTheLimit() = runBlocking {
        val m = Mutex()
        val slow = async { m.withLockIn(5_000) { delay(1_500); "slow" } }
        delay(100)
        val t0 = System.nanoTime()
        val e = runCatching { m.withLockIn(200) { "never" } }.exceptionOrNull()
        assertTrue("$e", e is SocketTimeoutException)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_200)
        assertEquals("slow", slow.await())
        assertFalse(m.isLocked)
        assertEquals("next", m.withLockIn(200) { "next" })                    // the timed-out one left nothing locked
        assertNotNull(runCatching { m.withLockIn(200) { error("x") } }.exceptionOrNull())
        assertFalse(m.isLocked)
    }

    @Test fun anErrorBodyIsReadOnlyToItsLimit() {
        var given = 0L; var checks = 0
        val endless = object : InputStream() {
            override fun read(): Int { given++; return 'x'.code }
            override fun read(b: ByteArray, off: Int, len: Int): Int { val n = minOf(len, 1_000); b.fill('x'.code.toByte(), off, off + n); given += n; return n }
        }
        assertEquals(8192, PoliteHttp.readStart(endless, 8192) { checks++ }.length)
        assertEquals(8192L, given)
        assertTrue("the time is looked at before every read", checks >= 9)
        assertEquals("{}", PoliteHttp.readStart("{}".byteInputStream(), 8192))
        assertTrue(runCatching { PoliteHttp.readStart(endless, 8192) { throw SocketTimeoutException("deadline") } }.isFailure)
    }

    @Test fun navigatesForecastHasTimeToRunWithinItsBudget() {
        val dl = Deadline(100_000 + 8_000) { 100_001 }                          // NavEnergy.forecast's 8 s, just started
        assertFalse(dl.tooLate(WeatherAlong.MIN_MS, WeatherAlong.ALONG_KEEP_MS))
        assertEquals(7_999L, dl.ms(15_000, WeatherAlong.ALONG_KEEP_MS))
        // the planner still keeps time for the chargers and the stops
        assertTrue(dl.tooLate(WeatherAlong.MIN_MS, WeatherAlong.PLAN_KEEP_MS))
    }

    private fun inTemp(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("route").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }

    @Test fun pruningLeavesAWriteInProgressAlone() = inTemp { dir ->
        val c = RouteCache(dir)
        assertTrue(c.put(RouteCache.Kind.CHARGERS, "k", "old"))
        val folder = File(dir, "chargers")
        assertEquals(1, folder.list()!!.size)                                  // no unfinished file stays behind
        val fresh = File(folder, "a.tmp").apply { writeText("x") }
        val dead = File(folder, "b.tmp").apply { writeText("x"); setLastModified(System.currentTimeMillis() - RouteCache.TMP_MAX_MS - 60_000) }
        c.prune()
        assertTrue(fresh.exists()); assertFalse(dead.exists())
        // one reply written over and over while another plan prunes: never lost
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val pruner = kotlin.concurrent.thread { while (!done.get()) c.prune() }
        try {
            repeat(300) { i ->
                assertTrue(c.put(RouteCache.Kind.CHARGERS, "k", "v$i"))
                assertEquals("v$i", c.get(RouteCache.Kind.CHARGERS, "k"))
            }
        } finally { done.set(true); pruner.join() }
    }

    @Test fun writingPrunesByItselfOnceAnHour() = inTemp { dir ->
        val folder = File(dir, "weather").apply { mkdirs() }
        fun expired(n: String) = File(folder, n).apply { writeText("1\nx"); setLastModified(System.currentTimeMillis() - 3 * RouteCache.Kind.WEATHER.ttlMs) }
        val a = expired("a.txt")
        RouteCache(dir).put(RouteCache.Kind.GEOCODE, "k", "v")
        assertFalse(a.exists())
        val b = expired("b.txt")
        RouteCache(dir).put(RouteCache.Kind.GEOCODE, "k2", "v")                 // (a cache object per call, one clock per folder)
        assertTrue(b.exists())
    }
}
