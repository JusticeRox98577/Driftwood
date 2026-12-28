package org.oceanlive.nova.message

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CameraPlace
import org.oceanlive.nova.ui.NovaLooks
import org.oceanlive.nova.ui.contrast
import java.io.File

/** Driftwood's short messages: where the pill stands, how long, whose turn it is, and that nothing else says them. */
class MessageRulesTest {
    // ---- where ----

    /** CoastPlay's meaning of its "Notification height": 0 the lower edge, 50 the middle, 100 the upper edge. */
    @Test fun theHeightIsCoastPlays() {
        for (screen in listOf(1920, 1080, 600, 480)) for (pill in listOf(56, 140, 260)) {
            assertEquals("its foot on the lower edge", screen - pill, MessageRules.top(0, screen, pill))
            assertEquals("its top on the upper edge", 0, MessageRules.top(100, screen, pill))
            assertEquals("in the middle", (screen - pill) / 2, MessageRules.top(50, screen, pill), 1)
            val steps = (0..100).map { MessageRules.top(it, screen, pill) }
            assertTrue("never off the screen", steps.all { it in 0..screen - pill })
            for ((a, b) in steps.zipWithNext()) assertEquals("even steps, upwards", (screen - pill) / 100f, (a - b).toFloat(), 1f)
        }
        assertEquals("the height it has when nothing is said, on the car", 75, MessageRules.top(CoastPlayHeight.DEFAULT, 1920, 50))
        assertEquals(MessageRules.top(100, 1920, 50), MessageRules.top(900, 1920, 50))
        assertEquals("one taller than the screen begins at its top", 0, MessageRules.top(0, 100, 140))
    }

    private fun assertEquals(why: String, a: Int, b: Int, by: Int) = assertTrue("$why: $a, $b", Math.abs(a - b) <= by)

    /** The car's camera picture, with its X, stays free: the message goes to the side it was nearer to. */
    @Test fun theCameraPictureStaysFree() {
        val picture = CameraPlace.TOP until CameraPlace.TOP + CameraPlace.HEIGHT; val gap = 10
        for (pill in listOf(50, 90, 200)) for (percent in 0..100) {
            val free = MessageRules.top(percent, 1920, pill); val top = MessageRules.top(percent, 1920, pill, picture, gap)
            assertTrue("$percent %", top + pill <= picture.first || top > picture.last)
            assertTrue(top in 0..1920 - pill)
            if (free + pill < picture.first - gap || free > picture.last + gap) assertEquals("not moved for nothing", free, top)
        }
        assertEquals(picture.first - gap - 50, MessageRules.top(68, 1920, 50, picture, gap))
        assertEquals(picture.last + 1 + gap, MessageRules.top(48, 1920, 50, picture, gap))
    }

    // ---- how long ----

    @Test fun longerWordsStayLonger() {
        assertEquals(3_000L, MessageRules.showMs("Fan off"))
        val lengths = listOf("Volume 12", "Workshop Mode is off, all is well", "x".repeat(90), "x".repeat(400)).map { MessageRules.showMs(it) }
        assertEquals(lengths.sorted(), lengths)
        assertTrue("nothing stays for good", lengths.last() <= 9_000L)
        assertTrue("20 letters a second at most", MessageRules.showMs("x".repeat(120)) >= 6_000L)
    }

    // ---- whose turn ----

    private val a = Message("Volume 12", MessageIcon.VOLUME)
    private val b = Message("Volume 13", MessageIcon.VOLUME)

    @Test fun theNewestReplacesTheOneThatShows() {
        val t = MessageTurn()
        t.say(a, 0, reverse = false); assertEquals(a, t.look(0, false))
        t.say(b, 1_000, reverse = false); assertEquals(b, t.look(1_000, false))
        assertEquals("its own whole time", b, t.look(3_999, false))
        assertNull("and no queue behind it", t.look(4_000, false)); assertNull(t.message)
    }

    @Test fun theSameAgainOnlyStaysLonger() {
        val t = MessageTurn()
        t.say(a, 0, false); t.say(a, 2_500, false)
        assertEquals(a, t.look(5_400, false)); assertNull(t.look(5_500, false))
    }

    @Test fun aTapEndsIt() {
        val t = MessageTurn(); t.say(a, 0, false); t.dismiss()
        assertNull(t.look(1, false)); assertNull(t.message)
    }

    @Test fun nothingLiesOverTheReverseCamera() {
        val t = MessageTurn()
        t.say(a, 0, reverse = true); assertNull(t.look(0, true))
        t.say(b, 500, reverse = true); assertNull(t.look(60_000, true)); assertTrue(t.waiting)
        assertEquals("the newest, once the car is out of it", b, t.look(61_000, false))
        assertEquals("for its whole time", b, t.look(63_999, false)); assertNull(t.look(64_000, false))
        // Reverse while one shows: gone at once, back after it
        t.say(a, 70_000, false); assertEquals(a, t.look(70_100, false)); assertNull(t.look(70_200, true)); assertEquals(a, t.look(90_000, false))
    }

    // ---- CoastPlay's height ----

    @Test fun coastPlaysAnswer() {
        assertEquals("no CoastPlay, or an older one", 96, CoastPlayHeight.of(null))
        assertEquals(0, CoastPlayHeight.of(0)); assertEquals(40, CoastPlayHeight.of(40)); assertEquals(100, CoastPlayHeight.of(100))
        assertEquals(96, CoastPlayHeight.of(-1)); assertEquals(96, CoastPlayHeight.of(101))
    }

    @Test fun coastPlayIsAskedOnceAndWhenItSaysSo() {
        val ask = CoastPlayHeight.Ask()
        assertTrue(ask.due(0)); assertFalse("still asking", ask.due(1_000))
        assertTrue("no answer: again, but not at every message", ask.due(600_000))
        ask.answered(); assertFalse(ask.due(90_000_000))
        ask.changed(); assertTrue(ask.due(90_000_001))
    }

    // ---- what it looks like ----

    @Test fun everyLookIsReadable() {
        val looks = NovaLooks.all + NovaLooks.Galaxy + listOf(NovaLooks.Driftwood, NovaLooks.Stock).map { it.after(night = true) }
        for (l in looks) for (i in MessageIcon.entries) MessageColours.of(l, i).let { c ->
            assertEquals("${l.title}: solid", 1f, c.fill.alpha, 0f)
            assertTrue("${l.title}: words", contrast(c.ink, c.fill) >= 7)
            assertTrue("${l.title}: $i", contrast(c.icon, c.fill) >= 3)
        }
    }

    // ---- nobody else ----

    /** Every short message goes through Messages. Android's own toast stays where there may be no window for it, and after crashes. */
    @Test fun noOtherToasts() {
        val allowed = setOf("message/Messages.kt", "CrashGuard.kt")
        val found = listOf("main", "iccFast", "noBackup").map { File("src/$it/java") }.filter { it.isDirectory }.flatMap { root ->
            root.walkTopDown().filter { it.extension == "kt" || it.extension == "java" }
                .filter { Regex("""Toast\s*\.\s*makeText|[^A-Za-z]Toast\(\s*[a-z]""").containsMatchIn(it.readText()) }
                .map { it.relativeTo(root).invariantSeparatorsPath.removePrefix("org/oceanlive/nova/") }.toList()
        }.toSet()
        assertEquals("use message/Messages.kt instead of Android's Toast", allowed, found)
    }
}
