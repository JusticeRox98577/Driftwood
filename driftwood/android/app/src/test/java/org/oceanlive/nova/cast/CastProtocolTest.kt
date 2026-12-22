package org.oceanlive.nova.cast

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastProtocolTest {
    @Test fun headerAndTouchRoundTrip() {
        val b = ByteArrayOutputStream(); val out = DataOutputStream(b)
        CastProtocol.writeHeader(out, 1280, 720)
        CastProtocol.writeTouch(out, CastProtocol.Touch(CastProtocol.DOWN, .25f, .75f))
        val inp = DataInputStream(ByteArrayInputStream(b.toByteArray()))
        assertEquals(1280 to 720, CastProtocol.readHeader(inp))
        assertEquals(CastProtocol.Touch(CastProtocol.DOWN, .25f, .75f), CastProtocol.readTouch(inp))
    }

    @Test fun fitsALandscapeBoxOnThePortraitScreen() {
        // a 1280x720 box on the ICC's 1080x1804 app area: full width, centred vertically
        assertArrayEquals(intArrayOf(0, 598, 1080, 608), CastProtocol.fit(1280, 720, 1080, 1804))
        val box = CastProtocol.fit(1280, 720, 1080, 1804)
        assertEquals(.5f to .5f, CastProtocol.toPicture(540f, 902f, box))
        assertNull(CastProtocol.toPicture(540f, 100f, box))   // the black bar above
    }

    @Test fun encodesAtMost1280OnTheLongSide() {
        assertEquals(1280 to 720, CastProtocol.encodeSize(1920, 1080))
        assertEquals(1024 to 600, CastProtocol.encodeSize(1024, 600))
        assertEquals(720 to 1280, CastProtocol.encodeSize(1080, 1920))
    }
    private fun down(x: Float, y: Float) = CastProtocol.Touch(CastProtocol.DOWN, x, y)

    @Test fun touchesLandWhereTheyWereMade() {
        // 1920x1080 shown as 1280x720: the whole picture is the screen, the navigation bar included
        assertEquals(960f to 540f, CastProtocol.toScreen(down(.5f, .5f), 1280, 720, 1920, 1080))
        assertEquals(1919f to 1079f, CastProtocol.toScreen(down(1f, 1f), 1280, 720, 1920, 1080))
        // turned to portrait while the picture stays landscape: the screen sits in the middle, 405 of 1280 wide
        val mid = CastProtocol.toScreen(down(.5f, .5f), 1280, 720, 1080, 1920)!!
        assertEquals(540f, mid.first, 2f); assertEquals(960f, mid.second, 2f)                    // half a pixel of the picture is 1.3 of the screen
        assertNull(CastProtocol.toScreen(down(.1f, .5f), 1280, 720, 1080, 1920))                 // on the bar beside it
        val moved = CastProtocol.toScreen(CastProtocol.Touch(CastProtocol.MOVE, .1f, .5f), 1280, 720, 1080, 1920)!!
        assertEquals(0f, moved.first, 0f)                                                        // slid off: the edge
        assertNull(CastProtocol.toScreen(down(.5f, .5f), 0, 0, 1080, 1920))
    }

    @Test fun nobodySeesTheBoxUntilItsOwnerAllowsIt() {
        val q = ShowQuestion()
        assertEquals(ShowQuestion.Answer.ASK, q.arrived("192.168.1.20"))
        assertEquals(ShowQuestion.Answer.NO, q.arrived("192.168.1.66"))      // one question at a time
        assertEquals(ShowQuestion.Answer.ASK, q.arrived("192.168.1.20"))     // the same car connected again
        q.answered("192.168.1.20", true)
        assertEquals(ShowQuestion.Answer.YES, q.arrived("192.168.1.20"))
        assertEquals(ShowQuestion.Answer.ASK, q.arrived("192.168.1.66"))     // each address by itself
        q.answered("192.168.1.66", false)
        assertEquals(ShowQuestion.Answer.NO, q.arrived("192.168.1.66"))
        assertEquals(ShowQuestion.Answer.ASK, q.arrived("192.168.1.30"))
        q.answered("192.168.1.30", null)                                     // nobody answered: it may ask again
        assertEquals(ShowQuestion.Answer.ASK, q.arrived("192.168.1.30"))
        assertEquals(ShowQuestion.Answer.NO, ShowQuestion().arrived(""))
        // allowed before, asked about again while another one is shown: the last answer counts
        q.answered("192.168.1.20", false)
        assertEquals(ShowQuestion.Answer.NO, q.arrived("192.168.1.20"))
        q.answered("192.168.1.20", true)
        assertEquals(ShowQuestion.Answer.YES, q.arrived("192.168.1.20"))
    }

    @Test fun aSecondCarsQuestionIsNotPushedAwayEither() {
        val q = ShowQuestion()
        for (car in listOf("192.168.1.20", "192.168.1.30")) { q.arrived(car); q.answered(car, true) }
        // both allowed and one is shown: the other is asked about, and while it is, a third device isn't
        assertEquals(ShowQuestion.Answer.ASK, q.arrived("192.168.1.30", free = false))
        assertEquals(ShowQuestion.Answer.NO, q.arrived("192.168.1.66"))
        q.answered("192.168.1.30", null)                                     // no answer: still an allowed one
        assertEquals(ShowQuestion.Answer.YES, q.arrived("192.168.1.30"))
        // the other way round: the third device's question stays until it is answered, and then the next may ask
        assertEquals(ShowQuestion.Answer.ASK, q.arrived("192.168.1.66"))
        assertEquals(ShowQuestion.Answer.NO, q.arrived("192.168.1.30", free = false))
        assertEquals(ShowQuestion.Answer.YES, q.arrived("192.168.1.20"))     // the one being shown comes back at once
        q.answered("192.168.1.66", false)
        assertEquals(ShowQuestion.Answer.ASK, q.arrived("192.168.1.30", free = false))
    }

    @Test fun triesTheBoxAgainLessOften() {
        assertEquals(2_000L, BoxViewActivity.retryMs(0)); assertEquals(4_000L, BoxViewActivity.retryMs(1))
        assertEquals(15_000L, BoxViewActivity.retryMs(3)); assertEquals(15_000L, BoxViewActivity.retryMs(99))
    }
    @Test fun nobodyTakesOverTheScreenThatIsShown() {
        assertEquals(true, CastService.mayTakeOver(false, null, "192.168.43.5"))
        assertEquals(true, CastService.mayTakeOver(true, "192.168.43.5", "192.168.43.5"))     // the same screen, back after a drop
        assertEquals(false, CastService.mayTakeOver(true, "192.168.43.5", "192.168.43.77"))
        assertEquals(false, CastService.mayTakeOver(true, null, null))
    }
}
