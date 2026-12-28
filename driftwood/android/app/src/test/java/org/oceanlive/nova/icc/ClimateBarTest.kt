package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateBar.Choice
import org.oceanlive.nova.icc.ClimateBar.Shown
import org.oceanlive.nova.icc.ClimateBar.Tap
import org.oceanlive.nova.icc.FiskerLauncher.State
import org.oceanlive.nova.ui.QsInputs
import org.oceanlive.nova.ui.QsTileId
import org.oceanlive.nova.ui.QsTiles
import java.io.File

/** The climate bar: Driftwood's or Fisker's, from the choice, Fisker's launcher, the strip setting and safe start. */
class ClimateBarTest {
    @Test fun parsesTheStoredChoice() {
        assertEquals(Choice.FISKER, ClimateBar.parse("FISKER"))
        assertEquals(Choice.DRIFTWOOD, ClimateBar.parse("DRIFTWOOD"))
        assertEquals(Choice.DRIFTWOOD, ClimateBar.parse("NOVA"))        // the old swap button's name for Driftwood's
        assertEquals(Choice.DRIFTWOOD, ClimateBar.parse(null))
        assertEquals(Choice.DRIFTWOOD, ClimateBar.parse("garbage"))
        assertEquals("climateStripMode", ClimateBar.PREF)
    }

    @Test fun fiskerOnlyWhileItsLauncherIsThere() {
        assertEquals(Shown.FISKER, ClimateBar.decide(Choice.FISKER, State.INSTALLED, stripOn = true, safeStart = false).shown)
        for (st in listOf(State.REMOVED, State.UNINSTALLED, State.UNKNOWN, null)) {
            val d = ClimateBar.decide(Choice.FISKER, st, stripOn = true, safeStart = false)
            assertEquals("never an empty display ($st)", Shown.DRIFTWOOD, d.shown)
            assertFalse(d.fiskerSelectable)
            assertEquals(Choice.FISKER, d.choice)                     // kept for when it's back
        }
        assertEquals(ClimateBar.FISKER_UNAVAILABLE, ClimateBar.decide(Choice.DRIFTWOOD, State.REMOVED, true, false).note)
        assertEquals(ClimateBar.FISKER_UNAVAILABLE, ClimateBar.decide(Choice.DRIFTWOOD, State.UNINSTALLED, true, false).note)
        assertNull(ClimateBar.decide(Choice.DRIFTWOOD, State.INSTALLED, true, false).note)
        assertNull(ClimateBar.decide(Choice.DRIFTWOOD, null, true, false).note)   // not read yet: nothing to say
        assertEquals("Fisker's climate bar isn't available (Fisker's launcher is hidden)", ClimateBar.FISKER_UNAVAILABLE)
    }

    @Test fun driftwoodChoiceIsAlwaysDriftwood() {
        for (st in listOf(State.INSTALLED, State.REMOVED, State.UNINSTALLED, State.UNKNOWN, null))
            for (safe in listOf(false, true))
                assertEquals(Shown.DRIFTWOOD, ClimateBar.decide(Choice.DRIFTWOOD, st, true, safe).shown)
    }

    @Test fun stripOffDrawsNothingWhateverTheChoice() {
        for (ch in Choice.entries) for (st in listOf(State.INSTALLED, State.REMOVED, null)) {
            val d = ClimateBar.decide(ch, st, stripOn = false, safeStart = false)
            assertEquals(Shown.OFF, d.shown)
            assertFalse(d.canChange); assertFalse(d.fiskerSelectable)
            assertEquals(Tap.OPEN_SETTINGS, ClimateBar.tap(d))
        }
        assertEquals("Driftwood while driving", ClimateBar.SETTINGS_GROUP)
    }

    @Test fun safeStartKeepsTheBarAndLocksTheTile() {
        // the strip keeps running in a safe start (CrashGuard.kt): the choice holds by the same rules, nothing changes it
        assertEquals(Shown.FISKER, ClimateBar.decide(Choice.FISKER, State.INSTALLED, true, safeStart = true).shown)
        assertEquals(Shown.DRIFTWOOD, ClimateBar.decide(Choice.FISKER, State.REMOVED, true, safeStart = true).shown)
        val d = ClimateBar.decide(Choice.DRIFTWOOD, State.INSTALLED, true, safeStart = true)
        assertFalse(d.canChange); assertFalse(d.fiskerSelectable)
        assertEquals(Tap.PAUSED, ClimateBar.tap(d))
    }

    /** Settings on Stock names both bars: a tap that can't be followed says why and changes nothing. */
    @Test fun aNamedBarOnlyWhereItCanShow() {
        for (st in listOf(State.REMOVED, State.UNINSTALLED, State.UNKNOWN, null)) {
            assertEquals("$st", ClimateBar.FISKER_UNAVAILABLE, ClimateBar.refused(fisker = true, st, safeStart = false))
            assertNull("$st", ClimateBar.refused(fisker = false, st, safeStart = false))
        }
        assertNull(ClimateBar.refused(fisker = true, State.INSTALLED, safeStart = false))
        for (f in listOf(true, false)) assertEquals(ClimateBar.SAFE_START_NOTE, ClimateBar.refused(f, State.INSTALLED, safeStart = true))
    }

    @Test fun tapSwapsOrSaysWhy() {
        val both = ClimateBar.decide(Choice.DRIFTWOOD, State.INSTALLED, true, false)
        assertTrue(both.canChange); assertTrue(both.fiskerSelectable)
        assertEquals(Tap.SWAP, ClimateBar.tap(both))
        assertEquals(Choice.FISKER, ClimateBar.swapped(both))
        val fisker = ClimateBar.decide(Choice.FISKER, State.INSTALLED, true, false)
        assertEquals(Tap.SWAP, ClimateBar.tap(fisker))
        assertEquals(Choice.DRIFTWOOD, ClimateBar.swapped(fisker))
        // hidden launcher: the choices, Fisker's disabled with its note
        assertEquals(Tap.SHOW_CHOICES, ClimateBar.tap(ClimateBar.decide(Choice.DRIFTWOOD, State.REMOVED, true, false)))
        assertEquals(Tap.SHOW_CHOICES, ClimateBar.tap(ClimateBar.decide(Choice.FISKER, null, true, false)))
    }

    @Test fun tileStateSaysWhatShows() {
        assertEquals("Driftwood", ClimateBar.tileState(ClimateBar.decide(Choice.DRIFTWOOD, State.INSTALLED, true, false)))
        assertEquals("Fisker's", ClimateBar.tileState(ClimateBar.decide(Choice.FISKER, State.INSTALLED, true, false)))
        assertEquals("Driftwood (Fisker's unavailable)", ClimateBar.tileState(ClimateBar.decide(Choice.FISKER, State.REMOVED, true, false)))
        assertEquals("Driftwood (Fisker's unavailable)", ClimateBar.tileState(ClimateBar.decide(Choice.DRIFTWOOD, State.UNINSTALLED, true, false)))
        assertEquals("Driftwood's strip is off", ClimateBar.tileState(ClimateBar.decide(Choice.FISKER, State.INSTALLED, false, false)))
    }

    @Test fun theCarScreensButtonsTapOnlyFiskersOwnStrip() {
        // Driftwood's window up: never a tap at Fisker's places, also when the bridge just went away and the rule says Fisker's
        for (s in Shown.entries) for (b in listOf(true, false, null)) assertFalse("$s $b", ClimateBar.tapFiskers(true, s, b))
        assertTrue(ClimateBar.tapFiskers(false, Shown.FISKER, true))
        for (b in listOf(false, null)) assertTrue(ClimateBar.tapFiskers(false, Shown.OFF, b))   // strip off, no bridge: the tap is the only way
        assertFalse(ClimateBar.tapFiskers(false, Shown.OFF, true))                              // the bridge does it, whatever is shown
    }

    @Test fun quickSettingsTileOnlyWithAClimateDisplay() {
        assertFalse(QsTiles.build(QsInputs()).any { it.id == QsTileId.CLIMATE_BAR })
        val d = ClimateBar.decide(Choice.FISKER, State.INSTALLED, true, false)
        val tiles = QsTiles.build(QsInputs(driverDisplay = true, carData = "Car's own", climateBar = d))
        val t = tiles.first { it.id == QsTileId.CLIMATE_BAR }
        assertEquals("Climate bar", t.label); assertEquals("Fisker's", t.state)
        assertNull(t.on); assertTrue(t.more)                    // a long press shows both choices
        assertEquals(listOf(QsTileId.LOOK, QsTileId.DRIVER_DISPLAY, QsTileId.CLIMATE_BAR, QsTileId.CAR_DATA, QsTileId.SETTINGS, QsTileId.HOME),
            tiles.map { it.id })
    }

    /** The overlay goes away only through the decision, and the bar's choice is the old key, written nowhere else. */
    @Test fun overlayFollowsTheDecision() {
        val src = File("src/main/java/org/oceanlive/nova/icc/ClimateOverlay.kt").readText()
        assertTrue(src.contains("if (decision(c).shown == ClimateBar.Shown.FISKER) { removeAll(); return }"))
        val writers = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("ClimateBar.PREF, ") }.map { it.name }.toList()
        assertEquals(listOf("ClimateOverlay.kt"), writers)
    }
}
