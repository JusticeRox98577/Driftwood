package org.oceanlive.nova.dashcam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class DashcamPlanTest {
    private val MIN = 60_000L
    private val GB = 1024L * 1024 * 1024

    @Test fun namesRoundTripAndForeignFilesAreIgnored() {
        val t = 1_796_800_000_000L - (1_796_800_000_000L % 1000)
        val n = DashcamPlan.clipName(t)
        assertTrue(n.startsWith("NOVA_") && n.endsWith(".mp4"))
        assertEquals(t, DashcamPlan.startOf(n))
        assertNull(DashcamPlan.startOf("holiday.mp4"))
        assertNull(DashcamPlan.startOf("NOVA_notadate.mp4"))
        val clips = DashcamPlan.clips(mapOf(n to 5L, "holiday.mp4" to 9L, DashcamPlan.clipName(t - MIN) to 4L))
        assertEquals(listOf(t - MIN, t), clips.map { it.startMs })
    }

    private fun loop(n: Int, size: Long) = (0 until n).map { DashcamPlan.Clip(DashcamPlan.clipName(it * MIN), size, it * MIN) }

    @Test fun deletesOldestUntilUnderBudget() {
        val clips = loop(10, 1 * GB)
        val gone = DashcamPlan.toDelete(clips, budgetBytes = 6 * GB, freeBytes = null, reserveBytes = 0)
        assertEquals(clips.take(4), gone)
    }

    @Test fun deletesWhenTheStickIsNearlyFullEvenUnderBudget() {
        val clips = loop(5, 1 * GB)
        val gone = DashcamPlan.toDelete(clips, budgetBytes = 100 * GB, freeBytes = GB / 2, reserveBytes = 2 * GB)
        assertEquals(clips.take(2), gone)   // 0.5 + 1 + 1 >= 2 GB free
    }

    @Test fun neverDeletesTheTwoNewest() {
        val clips = loop(3, 10 * GB)
        val gone = DashcamPlan.toDelete(clips, budgetBytes = 0, freeBytes = 0, reserveBytes = GB)
        assertEquals(clips.take(1), gone)
        assertTrue(DashcamPlan.toDelete(loop(2, 10 * GB), 0, 0, GB).isEmpty())
    }

    @Test fun saveTakesClipsOverlappingTheLastMinute() {
        val clips = (0..3).map { DashcamPlan.Clip(DashcamPlan.clipName(it * 2 * MIN), 1, it * 2 * MIN) }   // 2-minute clips
        val now = 6 * MIN + 20_000          // 20 s into the clip that started at 6 min
        val saved = DashcamPlan.toSave(clips, now, windowMs = MIN, clipMs = 2 * MIN)
        assertEquals(listOf(4 * MIN, 6 * MIN), saved.map { it.startMs })
    }

    @Test fun picksTheWantedThenExternalThenBackCamera() {
        val front = DashcamPlan.Cam("0", DashcamPlan.FACING_FRONT, emptyList())
        val back = DashcamPlan.Cam("1", DashcamPlan.FACING_BACK, emptyList())
        val ext = DashcamPlan.Cam("5", DashcamPlan.FACING_EXTERNAL, emptyList())
        assertEquals("0", DashcamPlan.pickCamera(listOf(front, back, ext), "0")?.id)
        assertEquals("5", DashcamPlan.pickCamera(listOf(front, back, ext), "gone")?.id)
        assertEquals("1", DashcamPlan.pickCamera(listOf(front, back), null)?.id)
        assertEquals("0", DashcamPlan.pickCamera(listOf(front), null)?.id)
        assertNull(DashcamPlan.pickCamera(emptyList(), null))
    }

    @Test fun picksTheLargestSizeUpTo1080p() {
        assertEquals(1920 to 1080, DashcamPlan.pickSize(listOf(640 to 480, 1920 to 1080, 3840 to 2160)))
        assertEquals(920 to 512, DashcamPlan.pickSize(listOf(920 to 512)))
        assertEquals(1080 to 1920, DashcamPlan.pickSize(listOf(1080 to 1920)))          // portrait counts too
        assertEquals(2560 to 1440, DashcamPlan.pickSize(listOf(3840 to 2160, 2560 to 1440)))   // all too big: smallest
        assertNull(DashcamPlan.pickSize(emptyList()))
    }

    @Test fun bitrateStaysInRange() {
        assertEquals(2_000_000, DashcamPlan.bitrate(320, 240))
        assertEquals(10_000_000, DashcamPlan.bitrate(3840, 2160))
        assertTrue(DashcamPlan.bitrate(1920, 1080) in 7_000_000..8_000_000)
    }

    @Test fun blockerExplainsWhatIsMissing() {
        assertEquals("Off", DashcamPlan.blocker(false, true, true, true))
        assertEquals("Needs the camera permission", DashcamPlan.blocker(true, true, false, true))
        assertEquals("Choose a USB stick first, or record to the car's storage", DashcamPlan.blocker(true, false, true, true))
        assertEquals("No camera that Driftwood can record", DashcamPlan.blocker(true, true, true, false))
        assertNull(DashcamPlan.blocker(true, true, true, true))
    }

    @Test fun recordsOnlyInDriveAndNotJustAfterReverse() {
        assertEquals(false, DashcamPlan.cameraAllowed(drive = false, lastReverseMs = null, nowMs = 1000))   // P, N, R, unknown
        assertEquals(false, DashcamPlan.cameraAllowed(true, lastReverseMs = 1000, nowMs = 1000 + DashcamPlan.REVERSE_HOLD_MS - 1))
        assertEquals(true, DashcamPlan.cameraAllowed(true, lastReverseMs = 1000, nowMs = 1000 + DashcamPlan.REVERSE_HOLD_MS))
        assertEquals(true, DashcamPlan.cameraAllowed(true, lastReverseMs = null, nowMs = 5))
    }

    @Test fun internalStorageNeverFillsTheCar() {
        val gb = 1024L * 1024 * 1024
        assertTrue(DashcamPlan.tooFull(true, 2 * gb, 3 * gb))
        assertTrue(DashcamPlan.tooFull(true, null, 3 * gb))
        assertFalse(DashcamPlan.tooFull(true, 4 * gb, 3 * gb))
        assertFalse(DashcamPlan.tooFull(false, 0, 3 * gb))   // a USB stick is trimmed, not paused
    }

    @Test fun internalLoopKeepsOnlyTheNewestTwoOverBudget() {
        val mb = 1024L * 1024
        val loop = (0 until 10).map { DashcamPlan.Clip(DashcamPlan.clipName(1_800_000_000_000L + it * 300_000L), 300 * mb, 1_800_000_000_000L + it * 300_000L) }
        val gone = DashcamPlan.toDelete(loop, 2048 * mb, 10_000 * mb, 3072 * mb, keepNewest = 2)
        assertEquals(4, gone.size)                       // 3000 MB -> 1800 MB, under the 2 GB budget
        assertEquals(loop.take(4), gone)
        val low = DashcamPlan.toDelete(loop, 100_000 * mb, 1000 * mb, 3072 * mb, keepNewest = 2)
        assertEquals(7, low.size)                        // low space: delete oldest until 3 GB free (+300 MB each)
    }

    @Test fun internalTrimNeverDeletesTheCurrentClipEvenWithAWrongClock() {
        val mb = 1024L * 1024
        fun clip(t: Long, size: Long) = DashcamPlan.Clip(DashcamPlan.clipName(t), size, t)
        val old = (0 until 7).map { clip(1_800_000_000_000L + it * 300_000L, 300 * mb) }   // an earlier drive, 2026
        val prev = clip(1_500_000_000_000L, 300 * mb)                                       // this drive, clock reset
        val cur = clip(1_500_000_300_000L, 0)
        val loop = old + prev + cur
        val gone = DashcamPlan.toDeleteInOrder(loop, listOf(prev.name, cur.name), 2048 * mb, 10_000 * mb, 3072 * mb)
        assertFalse(cur in gone); assertFalse(prev in gone)
        assertEquals(old.take(2), gone)                  // 2400 MB -> 1800 MB, oldest of the earlier drive first
        val longDrive = (0 until 8).map { clip(1_500_000_000_000L + it * 300_000L, 300 * mb) }
        val g2 = DashcamPlan.toDeleteInOrder(longDrive, longDrive.map { it.name }, 1024 * mb, null, 0)
        assertEquals(longDrive.take(5), g2)              // this drive's own clips go in the order they were made
    }

    @Test fun savedNamesNeverReplace() {
        val n = "NOVA_20261210_120000.mp4"
        assertEquals(n, DashcamPlan.freeName(n) { false })
        assertEquals("NOVA_20261210_120000 (1).mp4", DashcamPlan.freeName(n) { it == n })
        assertEquals("NOVA_20261210_120000 (2).mp4", DashcamPlan.freeName(n) { it == n || it.endsWith("(1).mp4") })
        assertNull(DashcamPlan.startOf("NOVA_20261210_120000 (1).mp4"))   // the loop never deletes a renamed saved clip
    }

    @Test fun aLongDriveNeverFillsTheStick() {
        val drive = (0 until 40).map { DashcamPlan.Clip(DashcamPlan.clipName(1_800_000_000_000L + it * 120_000L), 150_000_000L, 1_800_000_000_000L + it * 120_000L) }
        val names = drive.map { it.name }
        // over the budget: this drive's oldest clips go, its last two stay
        val gone = DashcamPlan.toDeleteInOrder(drive, names, 3_000_000_000L, null, 0)
        assertEquals(drive.take(20), gone)
        // the stick is full although the loop is under its budget (other files on it)
        assertEquals(drive.take(3), DashcamPlan.toDeleteInOrder(drive, names, Long.MAX_VALUE, 100_000_000L, 524_288_000L))
        assertEquals(38, DashcamPlan.toDeleteInOrder(drive, names, 0, 0, Long.MAX_VALUE).size)
    }
}
