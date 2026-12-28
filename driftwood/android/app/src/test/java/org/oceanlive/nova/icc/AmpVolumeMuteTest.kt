package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.AmpMute.State

/** Speakers on/off by touch (icc/AmpVolumeMute.kt). */
class AmpVolumeMuteTest {
    @Test fun aTapMutesAndLeavesTheLevelAlone() {
        val off = AmpMute.toggle(State(), 17, byMute = true)
        assertEquals(true, off.amp); assertNull(off.level); assertEquals(State(true, 17, seen = false), off.state)
        val on = AmpMute.toggle(off.state, 17, byMute = true)
        assertEquals(false, on.amp); assertNull(on.level); assertFalse(on.state.muted)
    }

    /** Where the mute may not go out yet: the level 0, and nothing to the amplifier's mute; back on is the same everywhere. */
    @Test fun withoutTheMuteItIsTheLevel() {
        val off = AmpMute.toggle(State(), 17, byMute = false)
        assertTrue(off.mute); assertNull(off.amp); assertEquals(0, off.level); assertEquals(State(true, 17, seen = true), off.state)
        assertEquals(off.state, AmpMute.observe(off.state, 0, amp = false))
        for (by in listOf(true, false)) AmpMute.toggle(off.state, 0, by).let { assertEquals(false, it.amp); assertEquals(17, it.level); assertFalse(it.state.muted) }
        assertFalse(AmpMute.observe(off.state, 9, amp = false).muted)      // somebody sent a level
    }

    /** The level sent again and again by somebody else (Fisker's launcher) doesn't turn muted speakers on: only the amplifier's own mute counts. */
    @Test fun aLevelSentElsewhereDoesNotUndoIt() {
        val off = AmpMute.toggle(State(), 5, byMute = true).state
        for (level in listOf(5, 5, 9, null)) assertEquals(off.copy(seen = true), AmpMute.observe(off, level, amp = true))
        assertTrue(AmpMute.isMuted(off, 5))
    }

    /** After the mute was sent, a reading counts once it has said the same: one that is late or never changes turns nothing round. */
    @Test fun aReadingCountsOnceItHasFollowed() {
        val off = AmpMute.toggle(State(), 12, byMute = true).state
        assertEquals(off, AmpMute.observe(off, 12, amp = false))
        val seen = AmpMute.observe(off, 12, amp = true)
        assertTrue(seen.muted); assertFalse(AmpMute.observe(seen, 12, amp = false).muted)
        val on = AmpMute.toggle(seen, 12, byMute = true).state
        assertEquals(on, AmpMute.observe(on, 12, amp = true))
        assertTrue(AmpMute.observe(AmpMute.observe(on, 12, amp = false), 12, amp = true).muted)
        // the first reading of all: a car that always reads muted isn't shown as off
        assertFalse(AmpMute.observe(State(), 12, amp = true).muted)
    }

    /** Up to 2.5.2 "off" was the level 0: after the update the remembered level still comes back. */
    @Test fun speakersOffFromAnOlderVersionComeBack() {
        val old = State(true, 17)
        assertEquals(old, AmpMute.observe(old, 0, amp = false))
        val on = AmpMute.toggle(old, 0, byMute = true)
        assertFalse(on.mute); assertEquals(17, on.level); assertFalse(on.state.muted)
        assertEquals("the level can't be read", 17, AmpMute.toggle(old, null, byMute = true).level)
    }

    @Test fun rememberedZeroOrUnknownRestoresTen() {
        assertEquals(10, AmpMute.toggle(State(true, 0), 0, true).level)
        assertEquals(10, AmpMute.toggle(State(true, null), 0, true).level)
        assertNull(AmpMute.toggle(State(true, null), null, true).level)      // no reading: unmuted, and no level made up
        // turned down to 0 by hand, then tapped: back on at 10 at most, however loud it once was
        assertEquals(10, AmpMute.toggle(State(), 0, true).level); assertEquals(10, AmpMute.toggle(State(false, 30), 0, true).level)
        assertEquals(6, AmpMute.toggle(State(false, 6), 0, true).level)
    }

    /** Turned down (or up with the slider) while off: that is what comes back. */
    @Test fun aLevelSentWhileOffIsTheOneRemembered() {
        val off = State(true, 30)
        assertEquals(5, AmpMute.sent(off, 5).saved)
        assertEquals(1, AmpMute.toggle(AmpMute.sent(AmpMute.sent(off, 1), 0), 0, true).level)
        assertEquals(10, AmpMute.sent(off, 0).saved); assertEquals(10, AmpMute.sent(State(true), 0).saved)
        assertEquals("only while off", State(false, 30), AmpMute.sent(State(false, 30), 5))
    }

    @Test fun levelsAreClampedToTheRange() {
        assertEquals(40, AmpMute.toggle(State(), 55, true).state.saved)
        assertEquals(10, AmpMute.restoreLevel(State(true, 55)))
        // Android's media volume (no bridge): its own smaller range
        assertEquals(7, AmpMute.restoreLevel(State(true, null), 0..7))
        assertEquals(5, AmpMute.restoreLevel(State(true, 5), 0..15))
    }

    @Test fun unreadVolumeStillMutesAndKeepsALowOldLevel() {
        val t = AmpMute.toggle(State(false, 6), null, true)
        assertTrue(t.mute)
        assertEquals(6, t.state.saved); assertEquals(10, AmpMute.toggle(State(false, 30), null, true).state.saved)
        assertTrue(AmpMute.isMuted(t.state, null))
    }

    @Test fun volumeUpWhileMutedUnmutes() {
        assertEquals(AmpMute.Toggle(null, State(false, 17), mute = false), AmpMute.upUnmutes(State(true, 17), 17, +1))
        assertEquals(17, AmpMute.upUnmutes(State(true, 17), 0, +1)!!.level)
        assertNull(AmpMute.upUnmutes(State(true, 17), 0, -1))
        assertNull(AmpMute.upUnmutes(State(false, 17), 0, +1))
    }

    @Test fun theAmplifierSaysWhetherItIsMuted() {
        assertEquals(State(false, 17, seen = true), AmpMute.observe(State(true, 17), 8, amp = false))      // turned on elsewhere
        // muted elsewhere: a tap unmutes, and it is this level that comes back
        assertEquals(State(true, 8), AmpMute.observe(State(false, 17, seen = true), 8, amp = true))
        assertEquals(State(true, null), AmpMute.observe(State(false, 17, seen = true), null, amp = true))
        assertEquals(State(true, 17), AmpMute.observe(State(true, 17), 8, amp = null))        // not read: nothing is known
        assertEquals(State(true, 17), AmpMute.observe(State(true, 17), null, amp = false))
        assertEquals(true, AmpMute.reading("1")); assertEquals(true, AmpMute.reading("2")); assertEquals(false, AmpMute.reading("0"))
        assertNull(AmpMute.reading(null)); assertNull(AmpMute.reading("ERR x"))
    }

    @Test fun slashShownForZeroOrMuted() {
        assertTrue(AmpMute.isMuted(State(), 0))
        assertTrue(AmpMute.isMuted(State(true, 3), 9))
        assertTrue(AmpMute.isMuted(State(true, 3), null))
        assertFalse(AmpMute.isMuted(State(), null)); assertFalse(AmpMute.isMuted(State(), 9))
    }

    @Test fun words() {
        assertEquals("Speakers off", AmpMute.note(mute = true, 17))
        assertEquals("Speakers on: volume 17", AmpMute.note(mute = false, 17)); assertEquals("Speakers on", AmpMute.note(mute = false, null))
    }

    /** The runner sends the mute that AmpMute says; and the strip's number follows every volume change from here. */
    @Test fun theRunnerDoesSo() {
        fun src(f: String) = java.io.File("src/main/java/org/oceanlive/nova/$f").readText()
        val r = src("icc/CarButtonsRunner.kt")
        assertTrue(r.contains("t.amp?.let { VhalBridge.writeMute(it) }"))
        for (up in listOf("VOLUME_UP -> volume(+1, repeat)", "VOLUME_DOWN -> volume(-1, repeat)"))
            assertTrue(up, r.contains("$up { v, m -> ClimateOverlay.volumeShown(v, m) }"))
        assertTrue(src("ui/QuickControls.kt").let { it.contains("CarButtonsRunner.slideTo(") && !it.contains("writeVolume(") })
    }
}
