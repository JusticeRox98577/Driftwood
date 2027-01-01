package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.DogModeLogic.Phase
import org.oceanlive.nova.icc.DogModeLogic.Readings
import org.oceanlive.nova.icc.DogModeLogic.Warning
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import java.io.File

class DogModeTest {
    private val L = DogModeLogic
    private val ok = Readings(bridge = true, climateOn = true, autoOn = true, batteryPct = 80.0, setC = 21.5, outsideC = 30.0)

    @Test fun startsOnlyInPark() {
        assertNull(L.mayStart(Gear.P, demo = false))
        for (g in listOf(Gear.D, Gear.R, Gear.N)) assertEquals(L.PARK_ONLY, L.mayStart(g, demo = false))
        assertTrue(L.parked(Gear.P, false))
        assertFalse(L.parked(Gear.D, false))
    }

    @Test fun unknownGearIsNotParked() {
        assertEquals(L.PARK_ONLY, L.mayStart(null, demo = false))
        assertEquals(L.PARK_ONLY, L.mayStart(Gear.UNKNOWN, demo = false))
        assertFalse(L.parked(null, false))
        assertFalse(L.parked(Gear.UNKNOWN, false))
        // the gear dog mode goes by: no reading, a stale one, or P with a speed is unknown
        assertNull(VhalBridge.writeGear(null, null, demo = false))
        assertNull(VhalBridge.writeGear(Vehicle(Gear.P, 0, true), VhalBridge.GEAR_FRESH_MS + 1, demo = false))
        assertNull(VhalBridge.writeGear(Vehicle(Gear.P, 150, true), 100, demo = false))
        assertEquals(Gear.P, VhalBridge.writeGear(Vehicle(Gear.P, 0, true), 100, demo = false))
    }

    @Test fun demoIsRefused() {
        assertEquals(L.NO_DEMO, L.mayStart(Gear.P, demo = true))
        assertEquals("never together with camping mode", L.CAMPING_ON, L.mayStart(Gear.P, demo = false, camping = true))
        assertFalse(L.parked(Gear.P, demo = true))
        assertNull(VhalBridge.writeGear(Vehicle(Gear.P, 0, true), 100, demo = true))
        assertEquals(Phase.EXIT, L.guard(Phase.ACTIVE, L.parked(Gear.P, demo = true), ok, 20, 60_000).phase)
    }

    @Test fun batteryThreshold() {
        assertEquals(Phase.ACTIVE, L.guard(Phase.ACTIVE, true, ok.copy(batteryPct = 20.0), 20, 60_000).phase)
        val low = L.guard(Phase.ACTIVE, true, ok.copy(batteryPct = 19.0), 20, 60_000)
        assertEquals(Phase.WARNING, low.phase)
        assertEquals(listOf(Warning.BATTERY_LOW), low.warnings)
        assertEquals(Phase.ACTIVE, L.guard(Phase.ACTIVE, true, ok.copy(batteryPct = 25.0), 20, 60_000).phase)
        assertEquals(Phase.WARNING, L.guard(Phase.ACTIVE, true, ok.copy(batteryPct = 25.0), 30, 60_000).phase)
        // unknown battery: no battery warning
        assertEquals(Phase.ACTIVE, L.guard(Phase.ACTIVE, true, ok.copy(batteryPct = null), 20, 60_000).phase)
        assertEquals(20, L.DEFAULT_BATTERY_MIN)
        assertEquals(10, L.batteryMin(0))
        assertEquals(50, L.batteryMin(90))
        // back above the threshold clears it
        assertEquals(Phase.ACTIVE, L.guard(Phase.WARNING, true, ok, 20, 60_000).phase)
    }

    @Test fun climateOffWarns() {
        val s = L.guard(Phase.ACTIVE, true, ok.copy(climateOn = false, autoOn = false), 20, 60_000)
        assertEquals(Phase.WARNING, s.phase)
        assertEquals(listOf(Warning.CLIMATE_OFF), s.warnings)
        val m = L.message(s.warnings, ok.copy(climateOn = false))
        assertEquals("Climate is off", m.banner)
        assertFalse(m.headline.contains("climate is on"))
        // "the climate is on" only with the climate reading on and nothing wrong
        assertEquals(L.MESSAGE, L.message(emptyList(), ok).headline)
        assertNull(L.message(emptyList(), ok).banner)
        for (r in listOf(ok.copy(climateOn = null), ok.copy(climateOn = null, autoOn = null), ok.copy(climateOn = null, autoOn = false)))
            assertEquals(L.MESSAGE_WARNING, L.message(emptyList(), r).headline)
        assertEquals(L.CHECKING, L.message(emptyList(), ok.copy(climateOn = null, autoOn = null)).note)
        assertNull(L.message(emptyList(), ok).note)
        // both problems at once
        val both = L.guard(Phase.ACTIVE, true, ok.copy(climateOn = false, batteryPct = 10.0), 20, 60_000)
        assertEquals(listOf(Warning.CLIMATE_OFF, Warning.BATTERY_LOW), both.warnings)
        assertEquals("Climate is off · Battery low", L.message(both.warnings, ok.copy(climateOn = false)).banner)
    }

    @Test fun bridgeMissingWarns() {
        val s = L.guard(Phase.ACTIVE, true, Readings(bridge = false), 20, 0)
        assertEquals(Phase.WARNING, s.phase)
        assertEquals(listOf(Warning.CANT_CHECK), s.warnings)
        assertEquals("Can't check the climate", L.message(s.warnings, Readings(bridge = false)).banner)
        // bridge up but no climate reading: only after the grace
        val none = ok.copy(climateOn = null, autoOn = null)
        assertEquals(Phase.ACTIVE, L.guard(Phase.ACTIVE, true, none, 20, L.READ_GRACE_MS - 1).phase)
        assertEquals(listOf(Warning.CANT_CHECK), L.guard(Phase.ACTIVE, true, none, 20, L.READ_GRACE_MS).warnings)
        // AUTO reads off and the climate itself doesn't read: that is no "all is well" either
        val autoOff = ok.copy(climateOn = null, autoOn = false)
        assertEquals(Phase.ACTIVE, L.guard(Phase.ACTIVE, true, autoOff, 20, L.READ_GRACE_MS - 1).phase)
        assertEquals(listOf(Warning.CANT_CHECK), L.guard(Phase.ACTIVE, true, autoOff, 20, L.READ_GRACE_MS).warnings)
        assertEquals(L.CHECKING, L.message(emptyList(), autoOff).note)
        // AUTO on is a sign that it runs
        assertEquals(Phase.ACTIVE, L.guard(Phase.ACTIVE, true, ok.copy(climateOn = null, autoOn = true), 20, 60_000).phase)
        assertTrue(L.startPlan(Readings(bridge = false)).let { !it.pressAuto && it.hint != null })
    }

    /** The car half asleep: the gear reading goes missing. Dog mode stays up with a warning; anything that says it moved ends it. */
    @Test fun aMissingGearReadingIsNotLeavingPark() {
        assertEquals(DogModeLogic.Parking.PARKED, L.parking(Gear.P, Gear.P, 0, demo = false))
        assertEquals(DogModeLogic.Parking.LOST, L.parking(null, null, null, demo = false))
        assertEquals(DogModeLogic.Parking.LOST, L.parking(null, Gear.P, 0, demo = false))              // the last P is old
        assertEquals(DogModeLogic.Parking.LOST, L.parking(Gear.UNKNOWN, Gear.UNKNOWN, 0, demo = false))
        assertEquals(DogModeLogic.Parking.LEFT, L.parking(null, Gear.UNKNOWN, 50, demo = false))       // any speed
        assertEquals(DogModeLogic.Parking.LEFT, L.parking(null, Gear.P, 50, demo = false))
        for (g in listOf(Gear.D, Gear.R, Gear.N)) {
            assertEquals(DogModeLogic.Parking.LEFT, L.parking(g, g, 0, demo = false))
            assertEquals(DogModeLogic.Parking.LEFT, L.parking(null, g, 0, demo = false))
        }
        assertEquals(DogModeLogic.Parking.LEFT, L.parking(Gear.P, Gear.P, 0, demo = true))
        val s = L.guard(Phase.ACTIVE, true, ok, 20, 60_000, gearLost = true)
        assertEquals(Phase.WARNING, s.phase)
        assertEquals(listOf(Warning.GEAR_LOST), s.warnings)
        assertEquals("Gear reading missing", L.message(s.warnings, ok).banner)
    }

    @Test fun leavingParkEndsIt() {
        assertEquals(Phase.EXIT, L.guard(Phase.ACTIVE, parked = false, ok, 20, 60_000).phase)
        assertEquals(Phase.EXIT, L.guard(Phase.WARNING, parked = false, ok.copy(climateOn = false), 20, 60_000).phase)
        assertEquals(Phase.EXIT, L.guard(Phase.ACTIVE, L.parked(null, false), ok, 20, 60_000).phase)
        // nothing to guard when not running
        assertEquals(Phase.IDLE, L.guard(Phase.IDLE, true, ok, 20, 0).phase)
    }

    @Test fun autoPressedOnlyWhenItReadsOff() {
        assertTrue(L.startPlan(ok.copy(autoOn = false)).pressAuto)
        assertNull(L.startPlan(ok.copy(autoOn = false)).hint)
        assertTrue(L.startPlan(ok.copy(autoOn = false, climateOn = false)).pressAuto)
        assertFalse(L.startPlan(ok).pressAuto)
        val unknown = L.startPlan(ok.copy(autoOn = null))
        assertFalse(unknown.pressAuto)
        assertEquals(L.HINT_AUTO_UNKNOWN, unknown.hint)
        assertFalse(L.startPlan(Readings(bridge = false, autoOn = false)).pressAuto)   // can't reach it: nothing sent
        // AUTO on but climate off: no press (it would turn AUTO off), a hint instead
        val climateOff = L.startPlan(ok.copy(autoOn = true, climateOn = false))
        assertFalse(climateOff.pressAuto)
        assertEquals(L.HINT_CLIMATE_OFF, climateOff.hint)
    }

    /** The press goes by a reading taken just before it: only an explicit 0 counts as off; a failed read is unknown. */
    @Test fun freshReadingDecidesThePress() {
        assertEquals(false, L.explicitOnOff("0"))
        assertEquals(true, L.explicitOnOff("1"))
        for (bad in listOf(null, "", "2", "x", "0.5")) assertNull(bad, L.explicitOnOff(bad))
        // an old LiveCarData value said off, the bridge now says on: no press
        val stale = ok.copy(autoOn = false)
        assertFalse(L.startPlan(L.withFreshClimate(stale, climateOn = true, autoOn = true)).pressAuto)
        // the fresh read failed: unknown, no press, the hint
        val failed = L.startPlan(L.withFreshClimate(stale, climateOn = null, autoOn = null))
        assertFalse(failed.pressAuto)
        assertEquals(L.HINT_AUTO_UNKNOWN, failed.hint)
        assertTrue(L.startPlan(L.withFreshClimate(stale, climateOn = false, autoOn = false)).pressAuto)
    }

    @Test fun theConfirmationSaysWhatCanStopIt() {
        assertTrue(L.CONFIRM.contains("locked or goes to sleep"))
    }

    @Test fun readingsComeFromLiveCarData() {
        fun v(n: Double) = LiveCarData.Value(n.toString(), n, n.toString(), 0)
        val live = mapOf(
            L.CLIMATE_ON to v(1.0), L.AUTO_STATUS to v(0.0), LiveCatalog.SOC_SHOWN to v(55.0),
            LiveCatalog.DRIVER_SET to v(21.5), LiveCatalog.OUTSIDE to v(31.0),
        )
        val r = L.readings(true, live)
        assertEquals(Readings(true, climateOn = true, autoOn = false, batteryPct = 55.0, setC = 21.5, outsideC = 31.0), r)
        assertEquals("Set to" to 21.5, L.mainTemp(r))
        assertEquals("Outside" to 31.0, L.mainTemp(r.copy(setC = null)))
        assertNull(L.mainTemp(Readings(true)))
        assertEquals(Readings(false), L.readings(false, emptyMap()))
        // every reading dog mode uses is a LiveCatalog entry (so a VhalProps entry)
        for (p in listOf(L.CLIMATE_ON, L.AUTO_STATUS, LiveCatalog.SOC_SHOWN, LiveCatalog.SOC_USABLE, LiveCatalog.DRIVER_SET, LiveCatalog.OUTSIDE))
            assertTrue(p, LiveCatalog.byProp.containsKey(p) && VhalProps.byName.containsKey(p))
    }

    @Test fun textAndDrift() {
        assertEquals("Dog mode just started", L.elapsed(30_000))
        assertEquals("Dog mode on for 12 min", L.elapsed(12 * 60_000L))
        assertEquals("Dog mode on for 1 h 05 min", L.elapsed(65 * 60_000L))
        assertEquals("On · AUTO", L.climateText(ok))
        assertEquals("Off", L.climateText(ok.copy(climateOn = false)))
        assertEquals("—", L.climateText(Readings(true)))
        for (t in 0L..3_600_000L step 7_000L) {
            val (x, y) = L.drift(t, 28f)
            assertTrue(kotlin.math.abs(x) <= 28f && kotlin.math.abs(y) <= 28f)
        }
        val (a, _) = L.drift(0); val (b, _) = L.drift(10_000)
        assertTrue(kotlin.math.abs(a - b) < 5f)            // slow: a few dp per 10 s at most
    }

    /** The only write is the AUTO press through writeClimate; nothing else in dog mode writes to the car. */
    @Test fun writesOnlyThroughWriteClimate() {
        val root = File("src/main/java/org/oceanlive/nova").let { if (it.exists()) it else File("app/src/main/java/org/oceanlive/nova") }
        val code = listOf(File(root, "icc/DogMode.kt"), File(root, "ui/DogModeActivity.kt")).joinToString("\n") {
            it.readText().replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""//[^\n]*"""), "")
        }
        assertEquals(1, Regex("""writeClimate\(""").findAll(code).count())
        assertTrue(code.contains("writeClimate(ClimateControl.Control.AUTO, 1)"))
        for (bad in listOf("writeProp(", "VhalBridge.write(", "transport", "SETI", "SETF")) assertFalse(bad, code.contains(bad))
    }

    /** The Ocean's climate bar covers the foot of the upright screen; "Hold to exit" was half behind it (seen on a car, 2026-12-30). */
    @Test fun theExitButtonStandsOverTheClimateBar() {
        org.junit.Assert.assertEquals(72, org.oceanlive.nova.ui.dogExitFoot(44, icc = true, upright = true))
        for ((icc, upright) in listOf(true to false, false to true)) org.junit.Assert.assertEquals(28, org.oceanlive.nova.ui.dogExitFoot(44, icc, upright))
        org.junit.Assert.assertEquals(28, org.oceanlive.nova.ui.dogExitFoot(-5, icc = true, upright = true))
    }

    /** Closed by the driver, a full page of Driftwood's leads back to Driftwood; one that ends behind another app leaves that one alone. */
    @Test fun aClosedPageLeadsBackToDriftwood() {
        val due = org.oceanlive.nova.ui.BackToDriftwood::due
        org.junit.Assert.assertTrue(due(true, true)); org.junit.Assert.assertFalse(due(true, false)); org.junit.Assert.assertFalse(due(false, true))
        val src = java.io.File("src/main/java/org/oceanlive/nova")
        for (f in listOf("ui/DogModeActivity.kt", "ui/PrimeVideoActivity.kt", "cast/BoxMirrorActivity.kt", "cast/BoxViewActivity.kt"))
            org.junit.Assert.assertTrue(f, "BackToDriftwood.from(this); super.finish()" in java.io.File(src, f).readText())
    }
}
