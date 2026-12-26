package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.oceanlive.nova.icc.GatedWrites.Outcome
import org.oceanlive.nova.icc.GatedWrites.Readings
import org.oceanlive.nova.icc.GatedWrites.Target
import org.oceanlive.nova.link.Gear
import java.io.File

class GatedWritesTest {
    private lateinit var car: FakeCar
    private val parked = Readings(flashFlag = 0, gearSig = 1, gearSigValid = 1, speedKmh = 0.0, speedValid = 1,
        headUnitGear = Gear.P, demo = false, parkingBrake = 2)
    private val now = 5_000_000L

    @Before fun setUp() { car = FakeCar().install() }
    @After fun tearDown() = car.uninstall()

    private fun freshTap(at: Long = now) = GatedWrites.Token("test", at, confirmed = true)
    /** A value of [t] that starts or changes something (not a release). */
    private fun startValue(t: Target): Int = t.values.first { it !in t.releases }
    private fun check(t: Target, v: Int, r: Readings = parked, token: GatedWrites.Token? = freshTap(), locked: String? = null,
                      lastAt: Long? = null, epb: Int? = 2) = GatedWrites.check(t, v, r, token, locked, lastAt, now, epb)

    // ---- the list ----

    @Test fun theTwelveAndTheirWhitelists() {
        assertEquals(12, Target.GATED.size)
        assertEquals(VhalProps.GATED_IDS, Target.GATED.map { it.id }.toSet())
        for (t in Target.entries) assertEquals(t.propName, t.id, VhalProps.byName.getValue(t.propName).id)
        assertEquals(setOf(1, 2), Target.WORKSHOP_MODE.values)
        assertEquals("1 only after its own bench test", setOf(2), Target.KL15_PREVENT.values)
        assertEquals(setOf(0, 1), Target.SPEED_UNIT.values)
        assertEquals(setOf(0, 1), Target.SPEED_UNIT_DISPLAY.values)
        assertEquals((0..15).toSet(), Target.CHIMES.values)
        assertEquals(setOf(0, 1), Target.OVERLAY.values)
        assertEquals(setOf(0, 2, 3), Target.VIEW_REQ.values)
        assertEquals(setOf(0, 1), Target.CAM_CANCEL.values)
        assertEquals(setOf(0, 3), Target.TOUCH_OP.values)
        // none of them is a read-only, stay-off or unknown property, nor a head-unit command of the generic writer
        for (t in Target.entries) {
            assertFalse(t.propName, t.id in VhalProps.READ_ONLY_IDS)
            assertFalse(t.propName, VhalBridge.WriteRules.writable(VhalProps.byName.getValue(t.propName)))
        }
        // nothing about driving: no ADAS, brake, steering, motor, gear, OTA or HV switching name
        for (t in Target.entries) for (bad in listOf("ADAS", "BRK", "BRAKE", "EPB", "ESP", "STEER", "EPS", "MCU", "TORQ",
                "GEAR", "DRVMOD", "REGEN", "EPEDL", "ACCEL", "SPDLIM", "AIRBAG", "ODO", "KEY", "OTA", "V2L", "DCDC"))
            assertFalse("${t.propName} $bad", bad in t.propName)
    }

    @Test fun everyGatedIdRefusesValuesOutsideItsWhitelist() {
        val tries = (-5..20) + listOf(255, 1000, 4096, 28671, 32767, 32768, 65535, 70000, Int.MAX_VALUE, Int.MIN_VALUE)
        for (t in Target.entries) for (v in tries) if (!t.allows(v)) {
            assertNotNull("$t $v", check(t, v))
            assertTrue("$t $v", VhalBridge.sendGated(t.id, v) is VhalBridge.Result.Err)
        }
        assertTrue(car.sent.isEmpty())
    }

    @Test fun everyGatedIdRefusesOutsideParkWhileMovingWithoutATapAndWhileFlashing() {
        for (t in Target.entries) {
            val v = startValue(t)
            assertNull("$t", check(t, v))
            // gear: anything but a known P, an invalid gear signal, Demo
            for (g in listOf(Gear.UNKNOWN, Gear.R, Gear.N, Gear.D)) assertNotNull("$t $g", check(t, v, parked.copy(headUnitGear = g)))
            for (g in listOf(null, Gear.UNKNOWN, Gear.R, Gear.N, Gear.D))
                assertNotNull("$t $g", check(t, v, parked.copy(gearSig = null, gearSigValid = null, headUnitGear = g)))
            assertNotNull("$t", check(t, v, parked.copy(gearSigValid = 2)))
            assertNotNull("$t", check(t, v, parked.copy(gearSigValid = 0)))
            assertNotNull("$t", check(t, v, parked.copy(gearSig = 4)))
            assertNotNull("$t half read", check(t, v, parked.copy(gearSig = null)))
            assertNotNull("$t half read", check(t, v, parked.copy(gearSigValid = null)))
            assertNotNull("$t", check(t, v, parked.copy(demo = true)))
            // moving, or a speed that isn't known to be valid
            assertNotNull("$t", check(t, v, parked.copy(speedKmh = 3.0)))
            assertNotNull("$t", check(t, v, parked.copy(speedKmh = -1.0)))
            assertNotNull("$t", check(t, v, parked.copy(speedKmh = null)))
            assertNotNull("$t", check(t, v, parked.copy(speedKmh = Double.NaN)))
            assertNotNull("$t", check(t, v, parked.copy(speedValid = 0)))
            assertNotNull("$t", check(t, v, parked.copy(speedValid = null)))
            // a tap: none, used, too old
            assertNotNull("$t", check(t, v, token = null))
            assertNotNull("$t", check(t, v, token = freshTap().also { it.used = true }))
            assertNotNull("$t", check(t, v, token = GatedWrites.Token("test", now - GatedWrites.TOKEN_TTL_MS - 1)))
            assertNotNull("$t", check(t, v, token = freshTap(now - GatedWrites.CONFIRM_TTL_MS - 1)))
            // an update being flashed (or the flag unread)
            assertNotNull("$t", check(t, v, parked.copy(flashFlag = 1)))
            assertNotNull("$t", check(t, v, parked.copy(flashFlag = null)))
            // the rate limit
            if (t.minGapMs > 0) {
                assertNotNull("$t", check(t, v, lastAt = now - t.minGapMs + 1))
                assertNull("$t", check(t, v, lastAt = now - t.minGapMs))
            }
        }
        // workshop mode and the KL15 flag: not while they are locked, not without the owner's confirmation, the parking brake
        // and the gear signal itself; the others work without any of them
        for (t in Target.entries) {
            val v = startValue(t); val strict = t == Target.WORKSHOP_MODE || t == Target.KL15_PREVENT
            assertEquals("$t", strict, check(t, v, locked = "locked") != null)
            assertEquals("$t", strict, check(t, v, token = GatedWrites.Token("test", now)) != null)
            assertEquals("$t", strict, check(t, v, parked.copy(parkingBrake = 1)) != null)
            assertEquals("$t", strict, check(t, v, parked.copy(parkingBrake = null)) != null)
            assertEquals("$t", strict, check(t, v, epb = null) != null)
            assertEquals("$t", strict, check(t, v, parked.copy(gearSig = null, gearSigValid = null)) != null)
        }
    }

    /** What the real build ships with: workshop mode locked, whoever taps, until its test in the car is written down. */
    @Test fun workshopModeIsLockedUntilItsBenchTest() {
        assertFalse(GatedWrites.WORKSHOP_BENCH_TESTED); assertNull(GatedWrites.EPB_APPLIED)
        GatedWrites.benchTested = GatedWrites.WORKSHOP_BENCH_TESTED; GatedWrites.epbApplied = GatedWrites.EPB_APPLIED
        assertNotNull(GatedWrites.workshopLocked())
        assertTrue(GatedWrites.workshopOn(true, GatedWrites.confirm("test")) is Outcome.Refused)
        assertTrue(car.sets.isEmpty())
        GatedWrites.benchTested = true
        assertNotNull("the brake's code alone still locks it", GatedWrites.workshopLocked())
        GatedWrites.epbApplied = 2; GatedWrites.ownerBuild = { false }
        assertNotNull(GatedWrites.workshopLocked())
        // turning it off is never locked
        assertTrue(GatedWrites.workshopOff("t") is Outcome.Done)
        assertEquals(listOf("$ws 2"), car.sets)
    }

    @Test fun releasesGoOutInAnyGearAndInDemoButNotInParkWhileFlashing() {
        val moving = parked.copy(headUnitGear = Gear.D, speedKmh = 80.0)
        val releases = mapOf(Target.VIEW_REQ to 0, Target.CAM_CANCEL to 0, Target.TOUCH_OP to 0, Target.WORKSHOP_MODE to 2,
            )
        assertEquals(releases.keys, Target.entries.filter { it.releases.isNotEmpty() }.toSet())
        for ((t, v) in releases) {
            assertNull("$t", check(t, v, moving, token = null, locked = "locked"))
            val flashed = parked.copy(flashFlag = 1)
            // the cancel's 0 alone always goes: only sent after its 1, which must not stay
            val always = t == Target.CAM_CANCEL
            assertEquals("$t", always, check(t, v, flashed, token = null) == null)
            // no update is installed while the car is driven: the flag's value is its idle one, and nothing is held back
            for (r in listOf(flashed.copy(speedKmh = 3.0), flashed.copy(speedKmh = -20.0), flashed.copy(gearSig = 4), flashed.copy(gearSig = 3),
                    flashed.copy(gearSig = 2, speedKmh = null))) {
                assertNull("$t $r", check(t, v, r, token = null))
                for (s in t.values - t.releases) assertNotNull("$t=$s: never a start", check(t, s, r))
            }
            // not shown by the car's own valid signals: still held back
            for (r in listOf(flashed.copy(speedKmh = 2.9), flashed.copy(speedKmh = 50.0, speedValid = 0), flashed.copy(speedKmh = 50.0, speedValid = null),
                    flashed.copy(gearSig = 4, gearSigValid = 0), flashed.copy(gearSig = 4, gearSigValid = null), flashed.copy(gearSig = 0),
                    flashed.copy(headUnitGear = Gear.D)))
                assertEquals("$t $r", always, check(t, v, r, token = null) == null)
            assertNull("$t: an unread flag doesn't leave it on", check(t, v, moving.copy(flashFlag = null), token = null))
            assertNull("$t: nor does Demo", check(t, v, parked.copy(demo = true), token = null))
        }
        // through the bridge: everything unread, Demo on
        for (n in listOf(GatedWrites.FLASH_FLAG, GatedWrites.GEAR_SIG, GatedWrites.GEAR_SIG_VLD, GatedWrites.SPEED)) car.values.remove(n)
        VhalBridge.demo = { true }; VhalBridge.gear = { null }
        assertTrue(GatedWrites.workshopOff("t") is Outcome.Done)
        assertTrue(GatedWrites.cameraAutoClose("t").isOk)
        assertEquals(listOf("$ws 2", "SETI ${0x21400794} 0"), car.sets)
    }

    @Test fun theRealGearSignalDecidesPark() {
        assertNull(check(Target.OVERLAY, 1, parked))
        assertNull(check(Target.OVERLAY, 1, parked.copy(headUnitGear = null)))            // the signal alone is enough
        assertNotNull(check(Target.OVERLAY, 1, parked.copy(gearSig = 4)))                 // not P, whatever the head unit says
        assertNotNull(check(Target.OVERLAY, 1, parked.copy(headUnitGear = Gear.D)))       // disagree
        for (v in listOf(0, 2, 3, 255)) assertNotNull("$v", check(Target.OVERLAY, 1, parked.copy(gearSigValid = v)))
        // a car that reports neither the signal nor its validity: the head unit's gear, but never for workshop mode
        val none = parked.copy(gearSig = null, gearSigValid = null)
        assertNull(check(Target.OVERLAY, 1, none))
        assertNotNull(check(Target.OVERLAY, 1, none.copy(headUnitGear = null)))
        assertNotNull(check(Target.WORKSHOP_MODE, 1, none))
        assertNotNull(check(Target.WORKSHOP_MODE, 1, parked.copy(headUnitGear = null)))
    }

    // ---- workshop mode and the KL15 flag ----

    @Test fun kl15OrderRule() {
        assertNotNull(GatedWrites.kl15Reason(2, workshopRequested = false, feedback = 9))
        assertNotNull(GatedWrites.kl15Reason(2, workshopRequested = true, feedback = null))
        for (fb in 0..8) assertNotNull(GatedWrites.kl15Reason(2, workshopRequested = true, feedback = fb))
        assertNull(GatedWrites.kl15Reason(2, workshopRequested = true, feedback = 9))
        for (v in listOf(0, 1, 3)) assertNotNull("$v", GatedWrites.kl15Reason(v, workshopRequested = true, feedback = 9))
    }

    private val ws = "SETI ${0x214012a7}"
    private val kl15 = "SETI ${0x214012a6}"

    @Test fun kl15NeverBeforeWorkshopModeReadsActive() {
        // the feedback never turns Active: workshop mode is switched back off, the KL15 flag is never sent
        val o = GatedWrites.workshopOn(agreed = true, token = GatedWrites.confirm("test"))
        assertTrue(o is Outcome.Failed)
        assertEquals(listOf("$ws 1", "$ws 2"), car.sets)
        assertTrue(car.sets.none { it.startsWith(kl15) })
        // no feedback at all: the same
        car.sent.clear(); car.values.remove(GatedWrites.WORKSHOP_FEEDBACK); car.clock += 10_000
        assertTrue(GatedWrites.workshopOn(true, GatedWrites.confirm("test")) is Outcome.Failed)
        assertTrue(car.sets.none { it.startsWith(kl15) })
    }

    @Test fun workshopOnThenKl15OnceActive() {
        var kl15SentWhileActive = true
        car.onSet = { n, v ->
            if (n == Target.WORKSHOP_MODE.propName && v == "1") car.values[GatedWrites.WORKSHOP_FEEDBACK] = "9"
            if (n == Target.KL15_PREVENT.propName && v == "2" && car.values[GatedWrites.WORKSHOP_FEEDBACK] != "9") kl15SentWhileActive = false
        }
        assertEquals(Outcome.Done, GatedWrites.workshopOn(true, GatedWrites.confirm("test")))
        assertEquals(listOf("$ws 1", "$kl15 2"), car.sets)
        assertTrue(kl15SentWhileActive)
        // every write logged with its reason, speed and gear
        val e = GatedWrites.entries()
        assertEquals(listOf(Target.WORKSHOP_MODE.propName, Target.KL15_PREVENT.propName), e.map { it.prop })
        assertTrue(e.all { it.speedKmh == 0.0 && "hu=P" in it.gear && it.reason.isNotBlank() && it.answer == "OK" })
        // off: WORKSHOPMODE 2 in any gear, without a tap; the KL15 flag's 1 is never sent
        car.sent.clear()
        VhalBridge.gear = { Gear.D }
        assertTrue(GatedWrites.workshopOff("left Park") is Outcome.Done)
        assertEquals(listOf("$ws 2"), car.sets)
    }

    /** Fisker ignores the feedback for 2.3 s after a request: an old Active in that time isn't an answer. */
    @Test fun anOldActiveReadingIsNotAnAnswer() {
        car.values[GatedWrites.WORKSHOP_FEEDBACK] = "9"
        val t0 = car.clock
        val real = car.onSet
        car.onSet = { n, v -> real(n, v); if (n == Target.KL15_PREVENT.propName) assertTrue(car.clock - t0 >= GatedWrites.FEEDBACK_IGNORE_MS) }
        assertEquals(Outcome.Done, GatedWrites.workshopOn(true, GatedWrites.confirm("test")))
        // stale at first, then the car says no: the KL15 flag never goes out
        car.clock += 60_000; car.sent.clear(); car.onSet = real
        val sent = car.clock
        VhalBridge.sleep = { car.clock += it }
        GatedWrites.sleep = { car.clock += it; if (car.clock - sent >= 1_000) car.values[GatedWrites.WORKSHOP_FEEDBACK] = "1" }
        assertTrue(GatedWrites.workshopOn(true, GatedWrites.confirm("test")) is Outcome.Failed)
        assertEquals(listOf("$ws 1", "$ws 2"), car.sets)
    }

    /** Leaving Park, a released parking brake or the end of camping mode during the wait: off at once, no KL15 flag. */
    @Test fun workshopStartStopsAtOnceWhenParkOrCampingEnds() {
        var on = true
        for ((why, change) in listOf<Pair<String, () -> Unit>>(
            "gear signal" to { car.values[GatedWrites.GEAR_SIG] = "4" },
            "gear validity" to { car.values[GatedWrites.GEAR_SIG_VLD] = "0" },
            "gear unread" to { car.values.remove(GatedWrites.GEAR_SIG) },
            "head unit" to { VhalBridge.gear = { Gear.R } },
            "parking brake" to { car.values[GatedWrites.PARKING_BRAKE] = "1" },
            "camping ended" to { on = false },
        )) {
            car.uninstall(); car = FakeCar().install(); on = true
            car.onSet = { n, v -> if (n == Target.WORKSHOP_MODE.propName && v == "1") car.values[GatedWrites.WORKSHOP_FEEDBACK] = "9" }
            var sentAt = 0L
            GatedWrites.sleep = { car.clock += it; if (sentAt == 0L) { sentAt = car.clock; change() } }
            assertTrue(why, GatedWrites.workshopOn(true, GatedWrites.confirm("test")) { on } is Outcome.Failed)
            assertEquals(why, listOf("$ws 1", "$ws 2"), car.sets)
            assertTrue("$why: at once", car.clock - sentAt < 1_000)
            assertFalse(why, GatedWrites.powerOffAsked)
        }
        // it ends right when the feedback turned Active: still no KL15 flag
        car.uninstall(); car = FakeCar().install(); on = true
        car.onSet = { n, v -> if (n == Target.WORKSHOP_MODE.propName && v == "1") car.values[GatedWrites.WORKSHOP_FEEDBACK] = "9" }
        val real = VhalBridge.transport
        val feedback = "GETI ${VhalProps.byName.getValue(GatedWrites.WORKSHOP_FEEDBACK).id}"
        VhalBridge.transport = VhalBridge.Transport { l -> if (l == feedback) on = false; real.exchange(l) }
        assertTrue(GatedWrites.workshopOn(true, GatedWrites.confirm("test")) { on } is Outcome.Failed)
        assertFalse("it was read", on)
        assertEquals(listOf("$ws 1", "$ws 2"), car.sets)
    }

    @Test fun workshopModeIsRefusedUnlessEverythingHolds() {
        fun tryOn(agreed: Boolean = true, noTap: Boolean = false): Outcome {
            car.clock += 10_000
            return GatedWrites.workshopOn(agreed, if (noTap) null else GatedWrites.confirm("test"))
        }
        car.values[GatedWrites.WORKSHOP_AVAILABLE] = "0"; assertTrue(tryOn() is Outcome.Refused)
        car.values.remove(GatedWrites.WORKSHOP_AVAILABLE); assertTrue(tryOn() is Outcome.Refused)
        car.values[GatedWrites.WORKSHOP_AVAILABLE] = "2"
        GatedWrites.ownerBuild = { false }; assertTrue(tryOn() is Outcome.Refused); GatedWrites.ownerBuild = { true }
        assertTrue(tryOn(agreed = false) is Outcome.Refused)
        assertTrue(tryOn(noTap = true) is Outcome.Refused)
        car.values[GatedWrites.FLASH_FLAG] = "1"; assertTrue(tryOn() is Outcome.Refused); car.values[GatedWrites.FLASH_FLAG] = "0"
        car.values[GatedWrites.SPEED] = "4.5"; assertTrue(tryOn() is Outcome.Refused); car.values[GatedWrites.SPEED] = "0.0"
        car.values[GatedWrites.SPEED_VLD] = "0"; assertTrue(tryOn() is Outcome.Refused); car.values[GatedWrites.SPEED_VLD] = "1"
        car.values[GatedWrites.GEAR_SIG_VLD] = "2"; assertTrue(tryOn() is Outcome.Refused); car.values[GatedWrites.GEAR_SIG_VLD] = "1"
        car.values[GatedWrites.GEAR_SIG] = "4"; assertTrue(tryOn() is Outcome.Refused)
        car.values.remove(GatedWrites.GEAR_SIG); assertTrue(tryOn() is Outcome.Refused); car.values[GatedWrites.GEAR_SIG] = "1"
        VhalBridge.gear = { Gear.UNKNOWN }; assertTrue(tryOn() is Outcome.Refused); VhalBridge.gear = { Gear.P }
        car.values[GatedWrites.PARKING_BRAKE] = "1"; assertTrue(tryOn() is Outcome.Refused); car.values[GatedWrites.PARKING_BRAKE] = "2"
        car.clock += 10_000
        assertTrue("a Start tap alone isn't enough", GatedWrites.workshopOn(true, GatedWrites.tap("test")) is Outcome.Refused)
        VhalBridge.demo = { true }; assertTrue(tryOn() is Outcome.Refused); VhalBridge.demo = { false }
        assertTrue(car.sets.isEmpty())
        // everything holds
        car.onSet = { n, v -> if (n == Target.WORKSHOP_MODE.propName && v == "1") car.values[GatedWrites.WORKSHOP_FEEDBACK] = "9" }
        assertEquals(Outcome.Done, tryOn())
        assertEquals(listOf("$ws 1", "$kl15 2"), car.sets)
    }

    // ---- settings ----

    @Test fun speedUnitWritesThePairAndChecksIt() {
        val unit = 0x214005ac; val disp = 0x21400589
        assertEquals(Outcome.Done, GatedWrites.setSpeedUnit(1, GatedWrites.tap("test")))
        assertEquals(listOf("SETI $unit 1", "SETI $disp 1"), car.sets)
        // too soon, a used tap, a bad value: nothing more
        assertTrue(GatedWrites.setSpeedUnit(0, GatedWrites.tap("test")) is Outcome.Refused)
        car.clock += 2_000
        val used = GatedWrites.tap("test").also { it.used = true }
        assertTrue(GatedWrites.setSpeedUnit(0, used) is Outcome.Refused)
        assertTrue(GatedWrites.setSpeedUnit(2, GatedWrites.tap("test")) is Outcome.Refused)
        assertEquals(2, car.sets.size)
        // the car doesn't take it: both go back
        car.sent.clear()
        car.onSet = { n, _ -> if (n == GatedWrites.SPEED_UNIT_PAIR) car.values[n] = "1" }
        assertTrue(GatedWrites.setSpeedUnit(0, GatedWrites.tap("test")) is Outcome.Failed)
        assertEquals(listOf("SETI $unit 0", "SETI $disp 0", "SETI $unit 1", "SETI $disp 1"), car.sets)
        // DISPUNIT is never written on its own
        assertTrue(VhalBridge.writeProp(VhalProps.byName.getValue(GatedWrites.SPEED_UNIT_PAIR), "0") is VhalBridge.Result.Err)
    }

    @Test fun speedUnitGoesBackToWhatEachReadAndOnlyInPark() {
        val unit = 0x214005ac; val disp = 0x21400589
        fun fresh() { car.uninstall(); car = FakeCar().install() }
        // one of the two can't be read: nothing is sent
        car.values.remove(GatedWrites.SPEED_UNIT_PAIR)
        assertTrue(GatedWrites.setSpeedUnit(1, GatedWrites.tap("test")) is Outcome.Refused)
        assertTrue(car.sets.isEmpty())
        // they differed before: each goes back to its own
        fresh(); car.values[GatedWrites.SPEED_UNIT_PAIR] = "1"
        car.onSet = { n, _ -> if (n == Target.SPEED_UNIT.propName) car.values[n] = "0" }
        assertTrue(GatedWrites.setSpeedUnit(1, GatedWrites.tap("test")) is Outcome.Failed)
        assertEquals(listOf("SETI $unit 1", "SETI $disp 1", "SETI $unit 0", "SETI $disp 1"), car.sets)
        // the car left Park meanwhile: nothing more is written
        fresh()
        car.onSet = { n, _ -> if (n == Target.SPEED_UNIT_DISPLAY.propName) { car.values[n] = "0"; car.values[GatedWrites.GEAR_SIG] = "4" } }
        assertTrue(GatedWrites.setSpeedUnit(1, GatedWrites.tap("test")) is Outcome.Failed)
        assertEquals(listOf("SETI $unit 1", "SETI $disp 1"), car.sets)
    }

    @Test fun chimesKeepTheLockOptionBits() {
        assertEquals(0b1101, GatedWrites.chimes(0b1100, lockChimeOn = false, liftgateChimeOn = true))
        assertEquals(0b1110, GatedWrites.chimes(0b1111, lockChimeOn = true, liftgateChimeOn = false))
        assertEquals(0b0100, GatedWrites.chimes(0b0111, lockChimeOn = true, liftgateChimeOn = true))
        assertEquals(0b0011, GatedWrites.chimes(0b0000, lockChimeOn = false, liftgateChimeOn = false))
        for (c in 0..15) for (a in listOf(true, false)) for (b in listOf(true, false))
            assertEquals(c and 0b1100, GatedWrites.chimes(c, a, b)!! and 0b1100)
        assertNull(GatedWrites.chimes(null, true, true))
        assertNull(GatedWrites.chimes(16, true, true))
        assertNull(GatedWrites.chimes(-1, true, true))
        // on the car: reads 12, sends 13
        assertEquals(Outcome.Done, GatedWrites.setChimes(lockChimeOn = false, liftgateChimeOn = true, token = GatedWrites.tap("test")))
        assertEquals(listOf("SETI ${0x214005c2} 13"), car.sets)
        // unreadable current value: nothing is sent
        car.clock += 2_000
        car.values.remove("FISKER_BUS1_ICC_VEHIMOD")
        assertTrue(GatedWrites.setChimes(true, true, GatedWrites.tap("test")) is Outcome.Refused)
        assertEquals(1, car.sets.size)
    }

    @Test fun overlayUsesItsTapOnce() {
        val tap = GatedWrites.tap("test")
        assertEquals(Outcome.Done, GatedWrites.setOverlay(true, tap))
        assertEquals(1, GatedWrites.overlay)
        car.clock += 2_000
        assertTrue(GatedWrites.setOverlay(false, tap) is Outcome.Refused)       // the same tap again
        assertEquals(listOf("SETI ${0x2140078c} 1"), car.sets)
    }

    // ---- the camera ----

    @Test fun cameraViewAndCancelPulse() {
        val tap = GatedWrites.tap("test")
        assertTrue(GatedWrites.camera("ICC_SVS_CAMVWCNCLREQ", 0, tap, "t") is VhalBridge.Result.Err)   // no 1 yet
        assertTrue(GatedWrites.camera("ICC_SVS_CAMVWCNCLREQ", 1, tap, "t").isOk)
        assertTrue(GatedWrites.camera("ICC_SVS_CAMVWCNCLREQ", 0, null, "t").isOk)
        assertTrue(GatedWrites.camera("ICC_SVS_CAMVWCNCLREQ", 0, null, "t") is VhalBridge.Result.Err)  // the pulse is over
        assertTrue(GatedWrites.camera("ICC_VIEWREQ", 0, null, "t").isOk)
        assertTrue(GatedWrites.camera("ICC_VIEWREQ", 1, tap, "t") is VhalBridge.Result.Err)
        assertTrue(GatedWrites.camera("ICC_VIEWREQ", 2, null, "t") is VhalBridge.Result.Err)           // opening needs a tap
        assertTrue(GatedWrites.camera("ICC_WORKSHOPMODE", 2, tap, "t") is VhalBridge.Result.Err)       // only the camera here
        assertEquals(listOf("SETI ${0x21401091} 1", "SETI ${0x21401091} 0", "SETI ${0x21400794} 0"), car.sets)
        // driving: the view request 0 still goes out (Fisker closes the view above 16 km/h), opening doesn't
        car.sent.clear()
        VhalBridge.gear = { Gear.D }; car.values[GatedWrites.SPEED] = "30.0"
        assertTrue(GatedWrites.cameraAutoClose("above 16 km/h").isOk)
        assertTrue(GatedWrites.camera("ICC_VIEWREQ", 2, GatedWrites.tap("test"), "t") is VhalBridge.Result.Err)
        assertEquals(listOf("SETI ${0x21400794} 0"), car.sets)
    }

    @Test fun touchOnlyOnThe360ViewWithoutParkingAssist() {
        val on = GatedWrites.CameraScene(view360Showing = true, apaActive = false)
        val tap = GatedWrites.tap("touch")
        assertTrue(GatedWrites.touchDown(10, 10, 800, 600, on.copy(view360Showing = false), tap) is Outcome.Refused)
        assertTrue(GatedWrites.touchDown(10, 10, 800, 600, on.copy(apaActive = null), tap) is Outcome.Refused)
        assertTrue(GatedWrites.touchDown(10, 10, 800, 600, on.copy(apaActive = true), tap) is Outcome.Refused)
        assertTrue(GatedWrites.touchDown(10, 10, 800, 600, on, null) is Outcome.Refused)
        assertTrue(car.sets.isEmpty())
        assertEquals(Outcome.Done, GatedWrites.touchDown(900, -5, 800, 600, on, tap))
        assertEquals(Outcome.Done, GatedWrites.touchMove(25, -40, on, tap))
        assertEquals(Outcome.Done, GatedWrites.touchUp())
        assertEquals(listOf("SETI ${0x2140078d} 3", "SETI ${0x214007a7} 799", "SETI ${0x214007a8} 0",
            "SETI ${0x214007a9} 25", "SETI ${0x214007aa} ${32767 - 40}", "SETI ${0x2140078d} 0"), car.sets)
        assertEquals(32767 - 4095, GatedWrites.dragValue(-100_000))
        assertEquals(4095, GatedWrites.dragValue(100_000))
        // moving: no touch, but the finger-up still goes out
        car.sent.clear(); car.values[GatedWrites.SPEED] = "20.0"
        assertTrue(GatedWrites.touchDown(1, 1, 800, 600, on, GatedWrites.tap("touch")) is Outcome.Refused)
        assertEquals(Outcome.Done, GatedWrites.touchUp())
        assertEquals(listOf("SETI ${0x2140078d} 0"), car.sets)
    }

    /** A touch whose coordinates don't go through isn't left as a finger that stays down. */
    @Test fun aHalfSentTouchIsLiftedAgain() {
        val on = GatedWrites.CameraScene(view360Showing = true, apaActive = false)
        val real = VhalBridge.transport
        VhalBridge.transport = VhalBridge.Transport { l -> if (l.startsWith("SETI ${0x214007a7}")) { car.sent += l; "ERR no" } else real.exchange(l) }
        assertTrue(GatedWrites.touchDown(5, 5, 800, 600, on, GatedWrites.tap("touch")) is Outcome.Failed)
        assertEquals(listOf("SETI ${0x2140078d} 3", "SETI ${0x214007a7} 5", "SETI ${0x2140078d} 0"), car.sets)
    }

    @Test fun nothingWhileTheCarIsFlashed() {
        car.values[GatedWrites.FLASH_FLAG] = "1"
        assertTrue(GatedWrites.setOverlay(true, GatedWrites.tap("t")) is Outcome.Refused)
        assertTrue(GatedWrites.setSpeedUnit(1, GatedWrites.tap("t")) is Outcome.Refused)
        assertTrue(GatedWrites.setChimes(true, true, GatedWrites.tap("t")) is Outcome.Refused)
        assertTrue(GatedWrites.camera("ICC_VIEWREQ", 2, GatedWrites.tap("t"), "t") is VhalBridge.Result.Err)
        assertTrue(GatedWrites.cameraAutoClose("t") is VhalBridge.Result.Err)
        assertTrue(GatedWrites.touchUp() is Outcome.Refused)
        assertTrue(GatedWrites.workshopOn(true, GatedWrites.confirm("t")) is Outcome.Refused)
        assertTrue(GatedWrites.workshopOff("t") is Outcome.Refused)
        car.values.remove(GatedWrites.FLASH_FLAG)                     // unread counts as flashing too, for starts
        assertTrue(GatedWrites.setOverlay(true, GatedWrites.tap("t")) is Outcome.Refused)
        assertTrue(car.sets.isEmpty())
        // and the refusals are logged with why
        assertTrue(GatedWrites.entries().all { "refused" in it.reason && it.answer == "not sent" })
    }

    // ---- the sources ----

    private val root = File("src/main/java").let { if (it.exists()) it else File("app/src/main/java") }
    private fun sources() = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
        .map { it.relativeTo(root).path.replace(File.separatorChar, '/') to it.readText() }.toList()

    /** The gated channel and the workshop / power-off ids are used by GatedWrites alone. */
    @Test fun oneWriterOnly() {
        val all = sources()
        assertTrue(all.size > 50)
        for ((rel, code) in all) {
            val gated = rel == "org/oceanlive/nova/icc/GatedWrites.kt"
            val bridge = rel == "org/oceanlive/nova/icc/VhalBridge.kt"
            val lists = rel == "org/oceanlive/nova/icc/VhalReviewed.kt" || rel == "org/oceanlive/nova/icc/VhalProps.kt"
            if ("sendGated(" in code) assertTrue("$rel calls sendGated", gated || bridge)
            for (k in listOf("KL15PWROFFPREVFLAG", "ICC_WORKSHOPMODE", "557847206", "557847207", "0x214012a6", "0x214012a7"))
                if (k in code) assertTrue("$rel names $k", gated || lists)
        }
    }
}
