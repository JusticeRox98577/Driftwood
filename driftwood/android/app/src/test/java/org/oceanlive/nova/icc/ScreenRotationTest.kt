package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.icc.ScreenRotation.Decision
import org.oceanlive.nova.icc.ScreenRotation.Orientation
import org.oceanlive.nova.icc.ScreenRotation.Wait

/** Turning the centre screen: the gear, the state machine, the timeout, and the exact values allowed. */
class ScreenRotationTest {
    @After fun tearDown() = VhalBridge.resetForTest()

    @Test fun refusedWhileDriving() {
        assertEquals(Decision.Refuse("Not while driving"), ScreenRotation.request(drives = true, busy = false, pos = 1))
        assertTrue(ScreenRotation.request(drives = true, busy = false, pos = null) is Decision.Refuse)
    }

    /** The driver's own turn goes out with a gear that can't be read, not while the car drives; the one after a start in Park only. */
    @Test fun theDriversTurnOnlyWaitsWhileTheCarDrives() {
        val sent = mutableListOf<String>()
        VhalBridge.resetForTest()
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; "OK" }
        VhalBridge.gear = { null }
        assertTrue(ScreenRotator.send(Orientation.LANDSCAPE) != null)
        assertTrue(sent.none { it.startsWith("SET") })
        assertNull(ScreenRotator.send(Orientation.LANDSCAPE, byDriver = true))
        assertEquals(2, sent.count { it.startsWith("SET") })
        sent.clear(); VhalBridge.drives = { true }
        assertTrue(ScreenRotator.send(Orientation.LANDSCAPE, byDriver = true) != null)
        VhalBridge.drives = { false }; VhalBridge.demo = { true }
        assertTrue(ScreenRotator.send(Orientation.LANDSCAPE, byDriver = true) != null)
        assertTrue(sent.none { it.startsWith("SET") })
        // nothing but the turn gets through that way
        assertNotNull(VhalBridge.WriteRules.checkProp(VhalProps.byName.getValue("FISKER_BUS1_ICC_DRVRSEATHEATGREQ"), "1", null, driverTurns = true))
    }

    @Test fun refusedWhileBusyMovingOrUnread() {
        assertTrue(ScreenRotation.request(drives = false, busy = true, pos = 1) is Decision.Refuse)
        assertTrue(ScreenRotation.request(drives = false, busy = false, pos = 7) is Decision.Refuse)
        assertTrue(ScreenRotation.request(drives = false, busy = false, pos = null) is Decision.Refuse)
        assertTrue(ScreenRotation.request(drives = false, busy = false, pos = 0) is Decision.Refuse)
        assertTrue(ScreenRotation.request(drives = false, busy = false, pos = 3) is Decision.Refuse)
    }

    @Test fun goToggles() {
        assertEquals(Decision.Go(Orientation.LANDSCAPE), ScreenRotation.request(false, false, 1))
        assertEquals(Decision.Go(Orientation.PORTRAIT), ScreenRotation.request(false, false, 2))
    }

    @Test fun waitsForThePositionThenTimesOutToWhatItReads() {
        assertEquals(Wait.Waiting, ScreenRotation.poll(Orientation.LANDSCAPE, 300, 7))
        assertEquals(Wait.Waiting, ScreenRotation.poll(Orientation.LANDSCAPE, 9_999, 1))
        assertEquals(Wait.Done(Orientation.LANDSCAPE), ScreenRotation.poll(Orientation.LANDSCAPE, 2_000, 2))
        assertEquals(Wait.Done(Orientation.PORTRAIT), ScreenRotation.poll(Orientation.PORTRAIT, 20_000, 1))
        // timed out: Android follows what POS_ROTATOR reads (portrait still), or is left alone when it reads nothing useful
        assertEquals(Wait.TimedOut(Orientation.PORTRAIT), ScreenRotation.poll(Orientation.LANDSCAPE, ScreenRotation.TIMEOUT_MS, 1))
        assertEquals(Wait.TimedOut(null), ScreenRotation.poll(Orientation.LANDSCAPE, ScreenRotation.TIMEOUT_MS, 7))
        assertEquals(Wait.TimedOut(null), ScreenRotation.poll(Orientation.LANDSCAPE, ScreenRotation.TIMEOUT_MS, null))
    }

    @Test fun androidSettings() {
        assertEquals(listOf("accelerometer_rotation" to 0, "user_rotation" to 1), ScreenRotation.androidSettings(Orientation.LANDSCAPE, false))
        for (other in listOf(false, true))
            assertEquals(listOf("accelerometer_rotation" to 0, "user_rotation" to 0), ScreenRotation.androidSettings(Orientation.PORTRAIT, other))
        assertEquals("settings put system accelerometer_rotation 0; settings put system user_rotation 1",
            ScreenRotation.shellCommand(Orientation.LANDSCAPE, false))
    }

    /** On a right-hand-drive car the screen turned and the picture was upside down. */
    @Test fun rightHandDriveTurnsTheOtherWay() {
        assertEquals(listOf("accelerometer_rotation" to 0, "user_rotation" to 3), ScreenRotation.androidSettings(Orientation.LANDSCAPE, true))
        assertTrue(ScreenRotation.shellCommand(Orientation.LANDSCAPE, true).endsWith("user_rotation 3"))
        // the car's own word before Driftwood's Driving side, the driver's before both
        assertTrue(ScreenRotation.otherWay(null, true, rhd = false)); assertFalse(ScreenRotation.otherWay(null, false, rhd = true))
        assertTrue(ScreenRotation.otherWay(null, null, rhd = true)); assertFalse(ScreenRotation.otherWay(null, null, rhd = false))
        assertFalse(ScreenRotation.otherWay(false, true, rhd = true)); assertTrue(ScreenRotation.otherWay(true, false, rhd = false))
    }

    /** A text that says neither side is no answer: it never beats what the driver has set. */
    @Test fun whichSideTheWheelIsOn() {
        for (right in listOf("right", "Right_Hand\n", "RIGHT")) assertEquals(right, true, ScreenRotation.wheelRight(right))
        for (left in listOf("left", " Left_Hand")) assertEquals(left, false, ScreenRotation.wheelRight(left))
        for (none in listOf(null, "", " ", "unknown", "1", "N60")) assertNull("$none", ScreenRotation.wheelRight(none))
        assertEquals(true, ScreenRotation.setRight("1\n")); for (none in listOf(null, "", "0", "2", "11", "(failed)")) assertNull("$none", ScreenRotation.setRight(none))
    }

    @Test fun notes() {
        assertEquals("Screen landscape", ScreenRotation.doneNote(Orientation.LANDSCAPE, true))
        assertTrue("couldn't" in ScreenRotation.doneNote(Orientation.LANDSCAPE, false))
        assertTrue("set to portrait" in ScreenRotation.timeoutNote(Orientation.LANDSCAPE, Orientation.PORTRAIT, true))
        assertTrue("couldn't" in ScreenRotation.timeoutNote(Orientation.LANDSCAPE, Orientation.PORTRAIT, false))
        assertTrue("not read" in ScreenRotation.timeoutNote(Orientation.LANDSCAPE, null, null))
    }

    @Test fun onlyExactlyTheTestedWrites() {
        assertEquals(listOf(ScreenRotation.TARGET to "90.0", ScreenRotation.COMMAND to "1"), ScreenRotation.writes(Orientation.LANDSCAPE))
        assertEquals(listOf(ScreenRotation.TARGET to "0.0", ScreenRotation.COMMAND to "1"), ScreenRotation.writes(Orientation.PORTRAIT))
        for (o in Orientation.entries) for ((p, v) in ScreenRotation.writes(o)) assertTrue(ScreenRotation.allowed(p, v))
        assertFalse(ScreenRotation.allowed(ScreenRotation.TARGET, "45.0"))
        assertFalse(ScreenRotation.allowed(ScreenRotation.TARGET, "90"))
        assertFalse(ScreenRotation.allowed(ScreenRotation.COMMAND, "0"))
        assertFalse(ScreenRotation.allowed("FISKER_BUS1_ICC_CID_POS_LEARN", "1"))
        assertFalse(ScreenRotation.allowed("FISKER_BUS1_ICC_CID_ROT_SPEED", "1"))
    }

    @Test fun writeRulesLockTheRotatorOnEveryPath() {
        val target = VhalProps.byName.getValue(ScreenRotation.TARGET)
        val command = VhalProps.byName.getValue(ScreenRotation.COMMAND)
        val rules = VhalBridge.WriteRules
        assertNull(rules.checkProp(target, "90.0", Gear.P)); assertNull(rules.checkProp(target, "0.0", Gear.P))
        assertNull(rules.checkProp(target, "90", Gear.P))                 // the same value, written another way
        for (v in listOf("45.0", "-90.0", "180", "1000", "-0.0", "0.5")) assertNotNull(v, rules.checkProp(target, v, Gear.P))
        assertNull(rules.checkProp(command, "1", Gear.P))
        for (v in listOf("0", "2", "65535")) assertNotNull(v, rules.checkProp(command, v, Gear.P))
        assertNull(rules.value(target, "45.0")); assertNull(rules.value(command, "0"))
        // Park only, like every head-unit command
        for (g in listOf(Gear.D, Gear.R, Gear.N, null)) assertNotNull("$g", rules.checkProp(target, "90.0", g))
        // the calibration and the speed are never writable
        for (n in listOf("FISKER_BUS1_ICC_CID_POS_LEARN", "FISKER_BUS1_ICC_CID_ROT_SPEED")) {
            val p = VhalProps.byName.getValue(n)
            assertFalse(n, rules.writable(p)); assertNotNull(n, rules.checkProp(p, "1", Gear.P))
        }
    }

    @Test fun writePropSendsOnlyTheAllowedValues() {
        val sent = mutableListOf<String>()
        VhalBridge.resetForTest()
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; "OK" }
        VhalBridge.gear = { Gear.P }
        val target = VhalProps.byName.getValue(ScreenRotation.TARGET)
        assertTrue(VhalBridge.writeProp(target, "45.0") is VhalBridge.Result.Err)
        assertTrue(sent.none { it.startsWith("SET") })
        assertTrue(VhalBridge.writeProp(target, "90.0").isOk)
        assertEquals(listOf("SETF 559941074 90.0"), sent.filter { it.startsWith("SET") })
    }
}
