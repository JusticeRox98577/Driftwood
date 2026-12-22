package org.oceanlive.nova.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class PicturePlayerTest {
    private fun frame(n: Int, config: Boolean = false) = FrameQueue.Frame(ByteArray(n), config)

    @Test fun aFullQueueMakesTheReaderWaitAndDropsNothing() {
        val q = FrameQueue(maxFrames = 2, maxBytes = 1000)
        assertTrue(q.put(frame(1, config = true))); assertTrue(q.put(frame(2)))
        val third = CompletableFuture.supplyAsync { q.put(frame(3)) }
        assertTrue(runCatching { third.get(100, TimeUnit.MILLISECONDS) }.isFailure)      // waits
        assertTrue(q.poll(0)!!.config)
        assertTrue(third.get(2, TimeUnit.SECONDS))
        assertEquals(listOf(2, 3), List(2) { q.poll(0)!!.data.size })
        assertNull(q.poll(10))
    }

    @Test fun bytesCountTooButABigFrameStillGoes() {
        val q = FrameQueue(maxFrames = 100, maxBytes = 1000)
        assertTrue(q.put(frame(5000)))
        val next = CompletableFuture.supplyAsync { q.put(frame(10)) }
        assertTrue(runCatching { next.get(100, TimeUnit.MILLISECONDS) }.isFailure)
        q.close()                                                                        // the decoder has gone: the reader is let go
        assertFalse(next.get(2, TimeUnit.SECONDS))
        assertNull(q.poll(10))
    }

    @Test fun readsTheSizeWithItsCrop() {
        assertEquals(1280 to 720, PicturePlayer.pictureSize(1280, 736, 0, 0, 1279, 719))
        assertEquals(1280 to 720, PicturePlayer.pictureSize(1280, 720, null, null, null, null))
    }

    @Test fun aTurnedBoxHasANewSizeAndBlockPaddingIsNone() {
        assertEquals(720 to 1280, PicturePlayer.settle(1280 to 720, 720 to 1280))
        assertEquals(1280 to 720, PicturePlayer.settle(1280 to 720, 1280 to 736))
        assertEquals(720 to 1280, PicturePlayer.settle(1280 to 720, 736 to 1280))
        assertEquals(1920 to 1080, PicturePlayer.settle(1920 to 1080, 1920 to 1088))
        assertEquals(1024 to 600, PicturePlayer.settle(1280 to 720, 1024 to 600))
    }
}
