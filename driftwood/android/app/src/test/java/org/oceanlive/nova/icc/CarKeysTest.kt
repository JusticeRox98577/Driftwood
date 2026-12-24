package org.oceanlive.nova.icc

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CarButtons.Action
import org.oceanlive.nova.icc.CarKeys.Decision

/** The car's hardware keys as Android key events: defaults, what is taken, repeats, learn mode, held-key latching. */
class CarKeysTest {
    private val d = CarKeys.Config()

    @Test fun defaults() {
        assertEquals(Action.VOLUME_UP, d.action(287)); assertEquals(Action.VOLUME_DOWN, d.action(288))
        assertEquals(Action.VOLUME_UP, d.action(291)); assertEquals(Action.VOLUME_DOWN, d.action(292))
        assertEquals(Action.PLAY_PAUSE, d.action(289))
        assertEquals(Action.NOTHING, d.action(290))                       // right wheel: the car's cruise is there
        assertEquals(Action.NEXT_TRACK, d.action(CarKeys.MEDIA_NEXT))      // left pad inner (likely)
        assertEquals(Action.PREVIOUS_TRACK, d.action(CarKeys.MEDIA_PREVIOUS))
        assertNull(d.action(301))                                         // unknown: nobody mapped it
    }

    @Test fun unmappedAndNothingPass() {
        assertEquals(Decision.PASS, CarKeys.decide(301, d, mediaToInApp = false))
        assertEquals(Decision.PASS, CarKeys.decide(301, d, mediaToInApp = true))
        assertEquals(Decision.PASS, CarKeys.decide(290, d, mediaToInApp = false))     // Nothing: never hidden
        assertEquals(Decision.PASS, CarKeys.decide(287, d.with(287, Action.NOTHING), false))
        // standard keys Driftwood never maps pass too (back, d-pad, letters)
        for (code in listOf(4, 19, 20, 21, 22, 23, 29, 66)) assertEquals("$code", Decision.PASS, CarKeys.decide(code, d, false))
    }

    @Test fun naturalMediaKeysGoToTheSessionOrTheInAppPlayer() {
        for (code in listOf(CarKeys.MEDIA_NEXT, CarKeys.MEDIA_PREVIOUS, CarKeys.MEDIA_PLAY_PAUSE, CarKeys.MEDIA_PLAY, CarKeys.MEDIA_PAUSE)) {
            assertEquals("$code", Decision.PASS, CarKeys.decide(code, d, mediaToInApp = false))
            assertEquals("$code", Decision.IN_APP, CarKeys.decide(code, d, mediaToInApp = true))
        }
        // a media key remapped to something else is Driftwood's
        assertEquals(Decision.CONSUME, CarKeys.decide(CarKeys.MEDIA_NEXT, d.with(CarKeys.MEDIA_NEXT, Action.VOLUME_UP), false))
        // the left wheel press doing play/pause is not a media key: Driftwood takes it
        assertEquals(Decision.CONSUME, CarKeys.decide(289, d, false))
    }

    @Test fun carKeysAreConsumed() {
        for (code in listOf(287, 288, 291, 292)) assertEquals("$code", Decision.CONSUME, CarKeys.decide(code, d, false))
        assertEquals(Decision.CONSUME, CarKeys.decide(301, d.with(301, Action.HOME), false))     // learned
        assertEquals(Decision.CONSUME, CarKeys.decide(290, d.with(290, Action.ROTATE_SCREEN), false))
    }

    @Test fun repeatsOnlyForRepeatingActions() {
        assertTrue(CarKeys.acts(down = true, repeatCount = 0, Action.PLAY_PAUSE))
        assertFalse(CarKeys.acts(down = true, repeatCount = 3, Action.PLAY_PAUSE))
        assertTrue(CarKeys.acts(down = true, repeatCount = 3, Action.VOLUME_UP))
        assertFalse(CarKeys.acts(down = false, repeatCount = 0, Action.VOLUME_UP))      // ups never act
    }

    @Test fun learnedChoicesRoundTrip() {
        val c = d.with(301, Action.HOME).with(290, Action.PLAY_PAUSE).with(287, Action.NOTHING)
        val saved = CarKeys.toSaved(c)
        assertEquals("HOME", saved["carKeys.301"]); assertEquals("NOTHING", saved["carKeys.287"])
        assertEquals(c, CarKeys.fromSaved(saved))
        assertEquals(Action.HOME, CarKeys.fromSaved(saved).action(301))
        // learned codes are listed after the car's own
        val codes = c.codes()
        assertEquals(CarKeys.LISTED, codes.take(CarKeys.LISTED.size)); assertTrue(301 in codes)
        assertEquals(codes.size, codes.distinct().size)
    }

    @Test fun junkIsIgnored() {
        val c = CarKeys.fromSaved(mapOf("carKeys.287" to "LAUNCH", "carKeys.abc" to "HOME", "carKeys.0" to "HOME",
            "carKeys.70000" to "HOME", "carKeys.288" to null, "other.301" to "HOME", "carKeys.301" to "HOME"))
        assertEquals(mapOf(301 to Action.HOME), c.chosen)
        assertEquals(Action.VOLUME_UP, c.action(287))                       // junk: its default
        assertEquals(CarKeys.Config(), CarKeys.fromSaved(emptyMap()))
    }

    @Test fun labels() {
        assertEquals("Volume roller up", CarKeys.label(287))
        assertEquals("Key 301", CarKeys.label(301))
        assertEquals("Key 301 (key 301)", CarKeys.Seen.Key(301).label)
    }

    // ---- a held key is taken or passed as a whole ----

    private fun pick(d: Decision) = if (d == Decision.PASS) CarKeys.Pick.PASS else CarKeys.Pick(d, Action.PLAY_PAUSE)

    @Test fun aKeysDecisionHoldsFromDownToUp() {
        val l = CarKeys.Latch()
        var playing = false
        // play/pause flips "playing" on its own down: the up must not be decided afresh
        fun fresh() = pick(if (playing) Decision.IN_APP else Decision.PASS)
        playing = true
        val down = l.on(85, true, 0) { fresh() }
        playing = false                                                   // the in-app player paused on the down
        val rep = l.on(85, true, 1) { fresh() }
        val up = l.on(85, false, 0) { fresh() }
        assertEquals(Decision.IN_APP, down.decision); assertEquals(down, rep); assertEquals(down, up)
        // and the other way round: a passed down's up passes, even if the key would be taken now
        playing = false
        assertFalse(l.on(85, true, 0) { fresh() }.taken)
        playing = true
        assertFalse(l.on(85, false, 0) { fresh() }.taken)
    }

    @Test fun aRemapWhileHeldDoesNotSplitThePress() {
        val l = CarKeys.Latch()
        var cfg = CarKeys.Config()
        fun fresh(code: Int) = CarKeys.decide(code, cfg, false).let { if (it == Decision.PASS) CarKeys.Pick.PASS else CarKeys.Pick(it, cfg.action(code)) }
        val down = l.on(301, true, 0) { fresh(301) }
        assertFalse(down.taken)
        cfg = cfg.with(301, Action.HOME)                                  // learned while held
        assertFalse(l.on(301, false, 0) { fresh(301) }.taken)
        // the next press uses the new choice
        assertEquals(Action.HOME, l.on(301, true, 0) { fresh(301) }.action)
        assertTrue(l.on(301, false, 0) { fresh(301) }.taken)
    }

    @Test fun orphanRepeatsAndUpsPass() {
        val l = CarKeys.Latch()
        var asked = 0
        val consume = { asked++; CarKeys.Pick(Decision.CONSUME, Action.VOLUME_UP) }
        assertFalse(l.on(287, true, 2, consume).taken)                      // its down went elsewhere
        assertFalse(l.on(287, false, 0, consume).taken)
        assertEquals(0, asked)
        // keys are independent
        assertTrue(l.on(287, true, 0, consume).taken)
        assertFalse(l.on(288, false, 0, consume).taken)
        assertTrue(l.on(287, false, 0, consume).taken)
    }

    /** The floating window closes what is open when Back is let go, once. */
    @Test fun backCountsWhenItIsLetGo() {
        assertTrue(isBackPress(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, canceled = false))
        assertFalse(isBackPress(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK, canceled = false))
        assertFalse(isBackPress(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, canceled = true))
        assertFalse(isBackPress(KeyEvent.ACTION_UP, 287, canceled = false))
    }
}
