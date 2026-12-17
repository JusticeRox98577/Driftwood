package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateAutoOnStart.Act
import org.oceanlive.nova.icc.ClimateAutoOnStart.AutoNode
import org.oceanlive.nova.icc.ClimateAutoOnStart.AutoState
import org.oceanlive.nova.icc.ClimateAutoOnStart.Level
import org.oceanlive.nova.icc.ClimateAutoOnStart.Phase
import org.oceanlive.nova.icc.ClimateAutoOnStart.Seen
import org.oceanlive.nova.icc.ClimateAutoOnStart.Learn
import org.oceanlive.nova.icc.ClimateAutoOnStart.StartCheck
import org.oceanlive.nova.icc.ClimateAutoOnStart.StopKind

class ClimateAutoOnStartTest {
    private val c = ClimateAutoOnStart
    private val off = AutoNode(selected = false, checked = false, checkable = false, clickable = true, enabled = true)
    private val on = off.copy(selected = true)
    private fun seen(parked: Boolean = true, front: Boolean = true, notice: String? = null, menu: Boolean = true,
                     panel: Boolean = false, auto: AutoNode? = null, takenOver: Boolean = false) =
        Seen(parked, front, notice, menu, panel, auto, takenOver)

    @Test fun autoStateNeedsProof() {
        assertEquals(AutoState.ON, c.autoState(on, false))
        assertEquals(AutoState.ON, c.autoState(off.copy(checked = true), false))
        assertEquals(AutoState.UNKNOWN, c.autoState(off, false))          // never seen it marked: can't tell
        assertEquals(AutoState.OFF, c.autoState(off, true))
        assertEquals(AutoState.OFF, c.autoState(off.copy(checkable = true), false))
    }

    @Test fun refusesWhenNotParked() {
        for (p in Phase.entries) {
            val a = c.decide(p, seen(parked = false, panel = true, auto = off), true, false)
            assertTrue(a is Act.Stop && a.kind == StopKind.LEAVE_SCREEN)   // never moves the screen while not parked
        }
    }

    @Test fun stopsAtAnyNotice() {
        val a = c.decide(Phase.OPENING, seen(notice = "Press brake pedal to activate", panel = true, auto = off), true, false)
        assertTrue(a is Act.Stop && a.why.contains("Press brake pedal"))
    }

    @Test fun stepSelection() {
        assertEquals(Act.Wait, c.decide(Phase.OPENING, seen(front = false), true, false))
        assertEquals(Act.TapMenu, c.decide(Phase.OPENING, seen(), true, false))
        assertEquals(Act.Wait, c.decide(Phase.MENU_TAPPED, seen(), true, false))            // menu pressed once only
        assertEquals(Act.Wait, c.decide(Phase.MENU_TAPPED, seen(panel = true, auto = null), true, false))
        assertEquals(Act.TapAuto, c.decide(Phase.MENU_TAPPED, seen(panel = true, auto = off), true, false))
        // panel already open (the app remembered it): straight to AUTO
        assertEquals(Act.TapAuto, c.decide(Phase.OPENING, seen(menu = false, panel = true, auto = off), true, false))
    }

    @Test fun alreadyOnIsLeftAlone() {
        assertTrue(c.decide(Phase.MENU_TAPPED, seen(panel = true, auto = on), false, false) is Act.Finish)
        assertTrue(c.decide(Phase.MENU_TAPPED, seen(panel = true, auto = on), true, false) is Act.Finish)
    }

    @Test fun learnsOnlyBothStatesInOwnerRuns() {
        val none = Learn(false, false)
        assertEquals(none, c.learnFrom(none, on, ownerRun = false))              // never at car start
        assertEquals(none, c.learnFrom(none, off, ownerRun = true))              // off before on teaches nothing
        val sawOn = c.learnFrom(none, on, ownerRun = true)
        assertEquals(Learn(true, false), sawOn)
        assertFalse(sawOn.readable)                                              // one marked look is not enough
        val both = c.learnFrom(sawOn, off, ownerRun = true)
        assertTrue(both.readable)
        assertEquals(none, c.learnFrom(none, off.copy(checkable = true, checked = true), ownerRun = true))   // real checkbox
    }

    @Test fun pressThatDoesntShowForgets() {
        val a = c.decide(Phase.AUTO_TAPPED, seen(panel = true, auto = off), true, true)
        assertTrue(a is Act.Stop && a.kind == StopKind.PRESS_DIDNT_SHOW)
    }

    @Test fun driverTakingOverLeavesTheScreen() {
        val a = c.decide(Phase.MENU_TAPPED, seen(takenOver = true), true, false)
        assertTrue(a is Act.Stop && a.kind == StopKind.LEAVE_SCREEN)
    }

    @Test fun unexpectedScreenStopsAfterGrace() {
        // after pressing Climate: neither the panel nor the menu
        assertEquals(Act.Wait, c.decide(Phase.MENU_TAPPED, seen(menu = false), true, false, looksInPhase = 1))
        assertTrue(c.decide(Phase.MENU_TAPPED, seen(menu = false), true, false, looksInPhase = c.GRACE_LOOKS) is Act.Stop)
        assertTrue(c.decide(Phase.MENU_TAPPED, seen(front = false), true, false, looksInPhase = c.GRACE_LOOKS) is Act.Stop)
        // the menu still showing while the panel loads: keep waiting
        assertEquals(Act.Wait, c.decide(Phase.MENU_TAPPED, seen(), true, false, looksInPhase = c.GRACE_LOOKS))
    }

    @Test fun unknownStateIsNeverPressed() {
        val a = c.decide(Phase.MENU_TAPPED, seen(panel = true, auto = off), false, false)
        assertTrue(a is Act.Stop && a.kind == StopKind.UNREADABLE)
    }

    @Test fun greyedOutIsNotPressed() {
        assertTrue(c.decide(Phase.MENU_TAPPED, seen(panel = true, auto = off.copy(enabled = false)), true, false) is Act.Stop)
    }

    @Test fun neverPressesAutoTwice() {
        assertEquals(Act.Wait, c.decide(Phase.AUTO_TAPPED, seen(panel = true, auto = off), true, false))
        assertTrue(c.decide(Phase.AUTO_TAPPED, seen(panel = true, auto = off), true, true) is Act.Stop)
        assertTrue(c.decide(Phase.AUTO_TAPPED, seen(panel = true, auto = on), true, false) is Act.Finish)
    }

    @Test fun timeoutStopsWithReason() {
        val a = c.decide(Phase.OPENING, seen(menu = false), true, true)
        assertTrue(a is Act.Stop && a.why.contains("Climate button"))
        val b = c.decide(Phase.MENU_TAPPED, seen(), true, true)
        assertTrue(b is Act.Stop && b.why.contains("climate screen"))
        val d = c.decide(Phase.OPENING, seen(front = false), true, true)
        assertTrue(d is Act.Stop && d.why.contains("front"))
    }

    @Test fun tapsOnlyTheButtonOrASmallParent() {
        assertEquals(0, c.pickTap(listOf(Level(true, 100), Level(true, 10_000))))
        assertEquals(1, c.pickTap(listOf(Level(false, 100), Level(true, 180))))
        assertNull(c.pickTap(listOf(Level(false, 100), Level(true, 300))))       // a row of buttons: no
        assertNull(c.pickTap(listOf(Level(false, 100), Level(true, 100_000))))   // the whole panel: no
        assertNull(c.pickTap(listOf(Level(false, 0), Level(true, 10))))
        assertNull(c.pickTap(emptyList()))
    }

    @Test fun neverHyperOrSpeedWarningOrConfirm() {
        val forbidden = listOf("Hyper", "Confirm", "OK", "Speed Limit Assistance")
        assertTrue(c.isForbidden("Hyper", null, forbidden))
        assertTrue(c.isForbidden(null, " ok ", forbidden))
        assertTrue(c.isForbidden("Speed Limit Assistance", null, forbidden))
        assertFalse(c.isForbidden("AUTO", null, forbidden))
        assertTrue(c.FORBIDDEN_LABEL.containsAll(listOf("fsr_settings_driving_rb_hyper", "fsr_settings_driving_hyper_drive_mode",
            "fsr_settings_fi_pilot_speed_limit_control_header")))
        assertTrue(c.FORBIDDEN_LABEL.containsAll(c.NOTICE_LABEL))
        assertTrue(c.AUTO_LABEL.none { it.contains("hyper") || it.contains("speed") })
    }

    @Test fun startOnlyLearnedParkedOncePerStart() {
        fun chk(enabled: Boolean = true, learned: Boolean = true, known: Boolean = true, parked: Boolean = true,
                boot: String? = "b2", last: String? = "b1", waited: Long = 0) = c.startCheck(enabled, learned, known, parked, boot, last, waited)
        assertEquals(StartCheck.Run, chk())
        assertEquals(StartCheck.Skip(null), chk(enabled = false))
        assertEquals(StartCheck.Skip(null), chk(boot = "b1"))
        assertTrue(chk(learned = false) is StartCheck.Skip)                          // no flash at start before learning
        assertTrue(chk(parked = false) is StartCheck.Skip)
        assertEquals(StartCheck.WaitForGear, chk(known = false, parked = false))
        val late = chk(known = false, parked = false, waited = c.GEAR_WAIT_MS)
        assertTrue(late is StartCheck.Skip && late.why!!.contains("gear"))
    }

    @Test fun autoGetsItsFullTimeToShow() {
        assertTrue(c.AUTO_CONFIRM_MS >= 2_500)
        assertTrue(c.BUDGET_MS >= 10_000)
    }
}
