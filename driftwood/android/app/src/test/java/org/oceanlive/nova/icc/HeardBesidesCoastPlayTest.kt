package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.media.LastPlayer

/** The track keys go to what is heard, over CoastPlay's screen too, and never to two at once. */
class HeardBesidesCoastPlayTest {
    private val coast = "com.coastplay"; private val music = "com.apple.android.music"; private val bt = "com.android.bluetooth"
    private fun besides(vararg p: Pair<String, Boolean>) = LastPlayer().besidesCoast(p.toList(), CoastPlaySwap.PACKAGES, 0)

    @Test fun whoIsHeard() {
        assertTrue(coast in CoastPlaySwap.PACKAGES)
        assertTrue(besides(music to true, coast to false)); assertTrue(besides(music to true))
        assertFalse("CoastPlay plays", besides(music to true, coast to true)); assertFalse(besides(music to false)); assertFalse(besides())
        assertFalse("the phone, which CoastPlay has too", besides(bt to true))
    }

    /** The head unit with CarPlay's map in front, its own music paused behind it, and [pkg]'s session in [state] (PlaybackState). */
    private inner class Screen {
        val last = LastPlayer(); private val states = linkedMapOf(coast to 2, music to 0); var at = 0L
        fun now(pkg: String, state: Int, ms: Long = 1_000) {
            at += ms
            if (state == 3 && states[pkg] != 3) last.isNow(pkg, state, 32L or 16L or 512L, watched = true) { true }
            states[pkg] = state
            aside = last.besidesCoast(states.map { it.key to CarButtons.sessionActive(it.value) }, CoastPlaySwap.PACKAGES, at)
        }
        var aside = false; private set
        /** Whose a track press is: Driftwood's, and who gets it from there; or CoastPlay's own. */
        fun press(): String {
            if (CarKeyLog.scope(true, FiskerLauncher.State.REMOVED, coast, coast = !aside, overAutoKit = true) != CarKeyLog.Scope.ALL) return "CoastPlay's own"
            return CarButtons.bestSession(states.map { (p, s) -> CarButtons.Session(p, s, CarButtons.sessionFront(p, coast, true, aside), p == last.player.value?.pkg) })
                .let { states.keys.elementAt(it!!) }
        }
    }

    @Test fun playGoesBackToWhatWasPaused() {
        val s = Screen(); assertEquals("CoastPlay's own", s.press())
        s.now(music, 3); assertEquals(music, s.press())
        s.now(music, 2); assertEquals("play after pause", music, s.press())
        s.now(music, 1, 60_000); assertEquals("some say stopped", music, s.press())
        s.now(music, 3); assertEquals(music, s.press())
        // CarPlay's music started on its screen: from then on the keys are about that, paused or not
        s.now(music, 2); s.now(coast, 6); assertEquals("CoastPlay's own", s.press()); s.now(coast, 3); s.now(coast, 2); assertEquals("CoastPlay's own", s.press())
    }

    @Test fun aQuickSecondNext() {
        val s = Screen(); s.now(music, 3)
        for (between in listOf(10, 6, 8, 0)) { s.now(music, between, 200); assertEquals("$between", music, s.press()) }
        s.now(music, 3); assertEquals(music, s.press())
    }

    /** Whoever comes back to the car and sees CarPlay means CarPlay; so does whoever closed that player, or pressed for another one. */
    @Test fun aPauseEnds() {
        val s = Screen(); s.now(music, 3); s.now(music, 2)
        s.now(coast, 2, LastPlayer.KEPT_MS - 1); assertEquals(music, s.press())
        s.now(coast, 2, 1); assertEquals("CoastPlay's own", s.press())
        s.now(coast, 2); assertEquals("and it doesn't come back by itself", "CoastPlay's own", s.press())
        val l = LastPlayer(); l.isNow(music, 3, 0, watched = true) { true }
        assertTrue(l.besidesCoast(listOf(music to true, coast to false), CoastPlaySwap.PACKAGES, 0)); assertFalse(l.besidesCoast(listOf(coast to false), CoastPlaySwap.PACKAGES, 1))
        l.isNow(music, 3, 0, watched = true) { true }; assertTrue(l.besidesCoast(listOf(music to true, bt to false), CoastPlaySwap.PACKAGES, 2))
        l.isNow(bt, 2, 0, watched = true) { true }; assertFalse(l.besidesCoast(listOf(music to false, bt to false), CoastPlaySwap.PACKAGES, 3))
    }

    @Test fun whoIsOnScreen() {
        for (aside in listOf(false, true)) {
            assertEquals(!aside, CarButtons.sessionFront(coast, null, coast = true, aside)); assertEquals(!aside, CarButtons.sessionFront(coast, coast, coast = false, aside))
            assertFalse(CarButtons.sessionFront(music, music, coast = true, aside)); assertTrue(CarButtons.sessionFront(music, music, coast = false, aside))
        }
        // Media counts the states in between as well, and the sender asks who is on screen here
        assertTrue("active = CarButtons.sessionActive(state?.state)" in java.io.File("src/main/java/org/oceanlive/nova/media/Media.kt").readText())
        assertTrue("CarButtons.sessionFront(m.packageName, front, coast, aside)" in java.io.File("src/main/java/org/oceanlive/nova/icc/CarButtonsRunner.kt").readText())
    }

    @Test fun notBeforeCoastPlayHasReadIt() {
        val next = CarButtons.Action.NEXT_TRACK
        assertTrue(CarKeyLog.notYetListed(CarKeyLog.Scope.ALL, next, listed = false)); assertFalse(CarKeyLog.notYetListed(CarKeyLog.Scope.ALL, next, listed = true))
        assertFalse(CarKeyLog.notYetListed(CarKeyLog.Scope.ALL, CarButtons.Action.VOLUME_UP, listed = false))
        val reader = java.io.File("src/main/java/org/oceanlive/nova/icc/CarKeyLogReader.kt").readText()
        assertTrue("if (coast() && CarKeyLog.notYetListed(scope, action, code in listed)) return false" in reader)
        assertTrue("CoastPlay hears of it", "Media.besidesCoast)" in java.io.File("src/main/java/org/oceanlive/nova/icc/SettingsProvider.kt").readText())
    }

    /** CarPlay's music behind a map, and the car's Bluetooth still says that the same phone plays an old song. */
    @Test fun carPlayBeforeBluetooth() {
        fun best(vararg s: CarButtons.Session) = CarButtons.bestSession(s.toList())
        assertEquals(1, best(CarButtons.Session(bt, 3, false, true), CarButtons.Session(coast, 3, false, false)))
        assertEquals("without CarPlay's music it is Bluetooth as before", 0, best(CarButtons.Session(bt, 3, false, false), CarButtons.Session(coast, 2, false, false)))
        assertEquals(1, best(CarButtons.Session(music, 3, false, false), CarButtons.Session(bt, 3, false, false)))
    }
}
