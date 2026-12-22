package org.oceanlive.nova.road

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoadRecorderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val long1 = RoadProps.slot(1).longDist.name
    private val brake1 = RoadProps.slot(1).brakeLight.name

    @Test fun rows() {
        assertEquals("250,$long1,559944089,12.5,,", RoadRecorder.row(RawSample(long1, "12.5", null, 1250), 1000))
        assertEquals("0,$brake1,557846935,1,,brake on", RoadRecorder.row(RawSample(brake1, "1", null, 1000), 1000))
        assertEquals("5,$long1,559944089,,\"bad, very\",", RoadRecorder.row(RawSample(long1, null, "bad, very", 1005), 1000))
        assertEquals("\"a \"\"b\"\"\"", RoadRecorder.csv("a \"b\""))
        assertEquals("x y", RoadRecorder.csv("x\ny"))
    }

    @Test fun keepsTheNewestTen() {
        val files = (1..12).map { File("road-202612${"%02d".format(it)}-120000.csv") } + File("notes.txt")
        val gone = RoadRecorder.prune(files.shuffled(), 10)
        assertEquals(listOf("road-20261201-120000.csv", "road-20261202-120000.csv"), gone.map { it.name })
        assertTrue(RoadRecorder.prune(files.take(3), 10).isEmpty())
    }

    @Test fun recordsThreeMinutesThenStops() {
        var clock = 0L
        val dir = tmp.newFolder("road")
        for (i in 1..10) File(dir, "road-202601%02d-000000.csv".format(i)).writeText("old")
        val r = RoadRecorder(dir) { clock }
        val f = r.start("20261218-093012")
        assertNotNull(f)
        assertTrue(r.recording)
        for (t in 0L..200_000L step 500) { clock = t; r.onSample(RawSample(long1, "20.0", null, t)) }
        assertFalse(r.recording)                       // stopped by itself after 180 s
        val lines = f!!.readLines()
        assertEquals(RoadRecorder.HEADER, lines[0])
        assertEquals(RoadRecorder.COLUMNS, lines[1])
        assertEquals(360, lines.size - 2)                 // 0..179.5 s
        assertTrue(lines.drop(2).all { it.split(',').size == 6 })
        // at most ten recordings are kept, the new one among them
        val left = dir.listFiles()!!.filter { it.name.startsWith("road-") }
        assertEquals(10, left.size)
        assertTrue(left.any { it.name == "road-20261218-093012.csv" })
        // nothing but values and times: no VIN, no location
        assertFalse(f.readText().contains("VIN", ignoreCase = true))
    }

    @Test fun theTimeIsUpWithoutSamplesToo() {
        var now = 1_000L
        val r = RoadRecorder(tmp.newFolder()) { now }
        val f = r.start("20261222-120000")!!
        r.onSample(RawSample(long1, "12.5", null, 1_100))
        r.flush()                                             // the page went away: what was read is in the file
        assertEquals(3, f.readLines().size)
        assertTrue(r.recording)
        now += RoadRecorder.MAX_MS
        assertFalse(r.recording)
        r.flush(); r.onSample(RawSample(long1, "13", null, now))
        assertEquals(3, f.readLines().size)
    }
}
