package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.AmpMute.State

/** Speakers on/off by touch (icc/AmpVolumeMute.kt). */
class AmpVolumeMuteTest {
    @Test fun muteRemembersTheLevelAndSendsZero() {
        val t = AmpMute.toggle(State(), 17)
        assertTrue(t.mute)
        assertEquals(0, t.level)
        assertEquals(State(true, 17), t.state)
    }

    @Test fun secondTapPutsTheLevelBack() {
        val t = AmpMute.toggle(State(true, 17), 0)
        assertFalse(t.mute)
        assertEquals(17, t.level)
        assertFalse(t.state.muted)
    }

    @Test fun offOnOffOnRoundTrip() {
        var s = State()
        var vol = 22
        repeat(3) {
            val off = AmpMute.toggle(s, vol); s = off.state; assertEquals(0, off.level); vol = off.level
            val on = AmpMute.toggle(s, vol); s = on.state; assertEquals(22, on.level); vol = on.level
        }
    }

    @Test fun rememberedZeroOrUnknownRestoresTen() {
        assertEquals(10, AmpMute.toggle(State(true, 0), 0).level)
        assertEquals(10, AmpMute.toggle(State(true, null), 0).level)
        assertEquals(10, AmpMute.toggle(State(true, null), null).level)
        // turned down to 0 by hand, then tapped: back on at 10
        assertEquals(10, AmpMute.toggle(State(), 0).level)
    }

    @Test fun levelsAreClampedToTheRange() {
        assertEquals(40, AmpMute.toggle(State(), 55).state.saved)
        assertEquals(10, AmpMute.restoreLevel(State(true, 55)))
        // Android's media volume (no bridge): its own smaller range
        assertEquals(7, AmpMute.restoreLevel(State(true, null), 0..7))
        assertEquals(5, AmpMute.restoreLevel(State(true, 5), 0..15))
    }

    @Test fun unreadVolumeStillMutesAndKeepsTheOldLevel() {
        val t = AmpMute.toggle(State(false, 12), null)
        assertTrue(t.mute)
        assertEquals(12, t.state.saved)
        assertTrue(AmpMute.isMuted(t.state, null))
    }

    @Test fun volumeUpWhileMutedUnmutes() {
        assertEquals(17, AmpMute.upUnmutes(State(true, 17), 0, +1))
        assertEquals(17, AmpMute.upUnmutes(State(true, 17), null, +1))
        assertNull(AmpMute.upUnmutes(State(true, 17), 0, -1))
        assertNull(AmpMute.upUnmutes(State(false, 17), 0, +1))
        assertNull(AmpMute.upUnmutes(State(true, 17), 5, +1))
    }

    @Test fun turnedUpElsewhereClearsMuted() {
        assertEquals(State(false, 17), AmpMute.observe(State(true, 17), 8))
        assertEquals(State(true, 17), AmpMute.observe(State(true, 17), 0))
        assertEquals(State(true, 17), AmpMute.observe(State(true, 17), null))
    }

    @Test fun slashShownForZeroOrMutedUnread() {
        assertTrue(AmpMute.isMuted(State(), 0))
        assertFalse(AmpMute.isMuted(State(true, 3), 9))
        assertTrue(AmpMute.isMuted(State(true, 3), null))
        assertFalse(AmpMute.isMuted(State(), null))
    }
}
