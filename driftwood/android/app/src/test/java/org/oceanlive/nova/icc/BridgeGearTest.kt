package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear

/** The car's real gear signal through the bridge (BridgeGear) as the primary Park source (HeadUnit.bestGear). */
class BridgeGearTest {
    private val standing = 0
    private val rolling = 2_000      // 20 km/h in 0.01 km/h

    // ---- decoding, per value and validity ----

    @Test fun everyGearSignalValueDecodesLikeFiskersTable() {
        val expect = mapOf(0 to Gear.UNKNOWN, 1 to Gear.P, 2 to Gear.N, 3 to Gear.R, 4 to Gear.D, 5 to Gear.UNKNOWN,
            6 to Gear.D, 7 to Gear.D, 8 to Gear.UNKNOWN)
        for ((v, g) in expect) {
            assertEquals("$v", g, HeadUnit.gearSigGear(v))
            assertEquals("$v", g, HeadUnit.bridgeGear(v, 1, 0.0, 1))
        }
        assertEquals("gear_E", HeadUnit.gearSigName(6))
        assertEquals("gear_S", HeadUnit.gearSigName(7))
        for (v in listOf(-1, 9, 15, 255, 1000, Int.MAX_VALUE, Int.MIN_VALUE, null)) {
            assertEquals("$v", Gear.UNKNOWN, HeadUnit.gearSigGear(v))
            assertNotEquals("$v", Gear.P, HeadUnit.bridgeGear(v, 1, 0.0, 1))
        }
    }

    @Test fun aSignalThatIsntValidIsUnknownAndAnUnreadOneLeavesItToTheHeadUnit() {
        // the car itself says the gear isn't known: no other source's P is believed either
        for (sig in listOf(null) + (-1..9)) for (vld in listOf(0, 2, 3, -1, 255))
            assertEquals("sig=$sig vld=$vld", Gear.UNKNOWN, HeadUnit.bridgeGear(sig, vld, 0.0, 1))
        for (sig in -1..9) assertNull("sig=$sig", HeadUnit.bridgeGear(sig, null, 0.0, 1))
        assertNull(HeadUnit.bridgeGear(null, 1, 0.0, 1))           // valid flag but no signal: not trusted
        assertEquals(Gear.P, HeadUnit.bridgeGear(1, 1, 0.0, 1))
    }

    @Test fun aPWhileEspReadsMovingIsDistrusted() {
        assertEquals(Gear.UNKNOWN, HeadUnit.bridgeGear(1, 1, 3.1, 1))
        assertEquals(Gear.UNKNOWN, HeadUnit.bridgeGear(1, 1, 50.0, 1))
        assertEquals(Gear.UNKNOWN, HeadUnit.bridgeGear(1, 1, -5.0, 1))  // rolling backwards
        assertEquals(Gear.P, HeadUnit.bridgeGear(1, 1, 3.0, 1))          // the line itself still stands
        assertEquals(Gear.P, HeadUnit.bridgeGear(1, 1, 2.0, 1))
        // ESP's speed not valid: the gear signal alone (the Car API's speed check in bestGear still applies)
        assertEquals(Gear.P, HeadUnit.bridgeGear(1, 1, 50.0, 2))
        assertEquals(Gear.P, HeadUnit.bridgeGear(1, 1, null, null))
        // other gears are not touched by the speed
        assertEquals(Gear.D, HeadUnit.bridgeGear(4, 1, 50.0, 1))
        assertEquals(Gear.N, HeadUnit.bridgeGear(2, 1, 50.0, 1))
    }

    // ---- precedence ----

    @Test fun theValidSignalComesFirst() {
        // the Car API's 0 standing (would be "Gear unknown") and a log P: the signal decides
        assertEquals(Gear.D, HeadUnit.bestGear(Gear.N, Gear.P, standing, bridge = Gear.D))
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.N, null, standing, bridge = Gear.P))
        assertEquals(Gear.N, HeadUnit.bestGear(Gear.D, Gear.D, standing, bridge = Gear.N))
        assertEquals(Gear.R, HeadUnit.bestGear(Gear.P, Gear.P, standing, bridge = Gear.R))
        // the signal's UNKNOWN is never replaced by another source's P
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.P, Gear.P, standing, bridge = Gear.UNKNOWN))
    }

    @Test fun withoutAValidSignalTheExistingLogicDecides() {
        // no bridge (most cars): exactly as before
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.N, null, standing, bridge = null))     // "Gear unknown", not N
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.N, Gear.P, standing, bridge = null))
        assertEquals(Gear.D, HeadUnit.bestGear(Gear.D, null, standing, bridge = null))
        val unread = HeadUnit.bridgeGear(4, null, 0.0, 1)
        assertNull(unread)
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.N, Gear.P, standing, bridge = unread))
        // read, but not valid: never P
        for (vld in listOf(0, 2)) assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.N, Gear.P, standing, bridge = HeadUnit.bridgeGear(1, vld, 0.0, 1)))
    }

    @Test fun neverParkWhileMovingWhateverTheSource() {
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.D, null, rolling, bridge = Gear.P))
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.P, Gear.P, rolling, bridge = Gear.P))
        assertEquals(Gear.D, HeadUnit.bestGear(Gear.D, null, rolling, bridge = Gear.D))
    }

    @Test fun aShiftOutOfParkFromTheCarApiStillCountsAtOnce() {
        assertEquals(Gear.D, HeadUnit.bestGear(Gear.D, Gear.P, standing, sensorNewer = true, bridge = Gear.P))
        assertEquals(Gear.R, HeadUnit.bestGear(Gear.R, Gear.P, standing, sensorNewer = true, bridge = Gear.P))
        // an older D doesn't beat the signal's P
        assertEquals(Gear.P, HeadUnit.bestGear(Gear.D, null, standing, sensorNewer = false, bridge = Gear.P))
        // a newer Car API D never beats the signal's D/N/R either way (only P can be overruled)
        assertEquals(Gear.N, HeadUnit.bestGear(Gear.D, null, standing, sensorNewer = true, bridge = Gear.N))
    }

    /** Back in Park the Car API can keep its old D: it may overrule the bridge's P only while the shift is fresh. */
    @Test fun aStaleCarApiDriveDoesntHideParkForGood() {
        fun at(ageMs: Long) = HeadUnit.bestGear(Gear.D, null, standing, sensorNewer = true, bridge = Gear.P, sensorChangeAgeMs = ageMs)
        assertEquals(Gear.D, at(0)); assertEquals(Gear.D, at(HeadUnit.BRIDGE_LAG_MS))
        assertEquals(Gear.P, at(HeadUnit.BRIDGE_LAG_MS + 1)); assertEquals(Gear.P, at(3_600_000))
        // while it rolls it is never P, however old the shift
        assertEquals(Gear.UNKNOWN, HeadUnit.bestGear(Gear.D, null, rolling, sensorNewer = true, bridge = Gear.P, sensorChangeAgeMs = 60_000))
        assertTrue("a few polls and its freshness", HeadUnit.BRIDGE_LAG_MS >= BridgeGear.FRESH_MS)
    }

    @Test fun theStateAndSignalsUseIt() {
        val s = HeadUnit.toState(0f, 0, 0, bridgeGear = Gear.P)
        assertEquals(Gear.P, s.vehicle!!.gear)
        assertEquals(Gear.UNKNOWN, HeadUnit.toState(0f, 0, 0).vehicle!!.gear)
        assertTrue(HeadUnit.toState(null, null, null, bridgeGear = Gear.D).linkUp)
        assertEquals(1.0, HeadUnit.toSignals(0f, null, 0, bridgeGear = Gear.D)[org.oceanlive.nova.car.CarKeys.DRIVE_STATE]!!, 0.0)
        assertEquals(0.0, HeadUnit.toSignals(0f, null, 0, bridgeGear = Gear.P)[org.oceanlive.nova.car.CarKeys.DRIVE_STATE]!!, 0.0)
        // the writes' gear (Park only) follows it
        assertEquals(Gear.P, VhalBridge.writeGear(s.vehicle, 100L, demo = false))
        assertNull(VhalBridge.writeGear(s.vehicle, 100L, demo = true))
    }

    // ---- the reading ----

    private fun ok(v: String) = VhalBridge.Result.Ok(v)
    private val err = VhalBridge.Result.Err(VhalBridge.NOT_AVAILABLE)

    @Test fun parseTakesTheBatchInOrder() {
        val r = BridgeGear.parse(listOf(ok("1"), ok("1"), ok("0.0"), ok("1")), 10L)!!
        assertEquals(BridgeGear.Reading(1, 1, 0.0, 1, 10L), r)
        val d = BridgeGear.parse(listOf(ok(" 4"), ok("1.0"), ok("42.5"), ok("1")), 10L)!!
        assertEquals(4, d.sig); assertEquals(1, d.valid); assertEquals(42.5, d.speedKmh!!, 0.0)
        // errors and garbage are null, never a P
        val bad = BridgeGear.parse(listOf(ok("1.5"), err, ok("NaN"), ok("x")), 10L)!!
        assertNull(bad.sig); assertNull(bad.valid); assertNull(bad.speedKmh); assertNull(bad.speedValid)
        assertNull(HeadUnit.bridgeGear(bad))
        // nothing read at all: no reading
        assertNull(BridgeGear.parse(listOf(err, err, err, err), 10L))
        assertNull(BridgeGear.parse(emptyList(), 10L))
        assertEquals(listOf("FISKER_BUS1_VCU_GEARSIG", "FISKER_BUS1_VCU_GEARSIGVLD", "FISKER_BUS1_ESP_VEHSPD",
            "FISKER_BUS1_ESP_VEHSPDVLD"), BridgeGear.NAMES)
    }

    @Test fun onlyAFreshReadingCounts() {
        val r = BridgeGear.Reading(1, 1, 0.0, 1, 1_000L)
        assertNotNull(BridgeGear.freshOf(r, 1_000L))
        assertNotNull(BridgeGear.freshOf(r, 1_000L + BridgeGear.FRESH_MS))
        assertNull(BridgeGear.freshOf(r, 1_001L + BridgeGear.FRESH_MS))
        assertNull(BridgeGear.freshOf(r, 999L))                       // from the future: not trusted
        assertNull(BridgeGear.freshOf(null, 1_000L))
    }

    @Test fun theFourAreReadOnlyTierReadableAndNeverWritable() {
        val props = BridgeGear.NAMES.map { VhalProps.byName.getValue(it) }
        assertEquals(557842842, props[0].id)
        assertEquals(0x21400199, props[1].id)
        assertNotNull(VhalBridge.batchCommands(props))
        for (p in props) {
            assertTrue(p.name, p.id in VhalProps.READ_ONLY_IDS)
            assertTrue(p.name, VhalBridge.readable(p))
            assertFalse(p.name, VhalBridge.WriteRules.writable(p))
            assertNull(p.name, GatedWrites.Target.byId(p.id))
        }
        // and BridgeGear.kt never writes anything
        val src = (java.io.File("src/main/java").let { if (it.exists()) it else java.io.File("app/src/main/java") })
            .resolve("org/oceanlive/nova/icc/BridgeGear.kt").readText()
        for (w in listOf("SETI", "SETF", "SETB", "sendGated", "writeProp", "write(")) assertFalse(w, w in src)
    }

    @Test fun pollReadsTheFourInOneBatchThroughTheBridge() {
        val car = FakeCar().install()
        try {
            car.values[BridgeGear.GEAR_SIG] = "4"
            val res = VhalBridge.readBatch(BridgeGear.NAMES.map { VhalProps.byName.getValue(it) })
            val r = BridgeGear.parse(res, 0L)
            assertEquals(Gear.D, HeadUnit.bridgeGear(r))
            assertTrue(car.sets.isEmpty())
        } finally { car.uninstall() }
    }

    // ---- the Drive log ----

    @Test fun theSourceLineSaysWhereTheGearComesFrom() {
        fun r(sig: Int?, vld: Int?, kmh: Double? = 0.0) = BridgeGear.Reading(sig, vld, kmh, 1, 0L)
        assertEquals("gear source: car gear signal (bridge)", HeadUnit.gearSource(r(1, 1), true))
        assertEquals("gear source: car gear signal (bridge), P not believed while ESP reads moving", HeadUnit.gearSource(r(1, 1, 30.0), true))
        assertTrue(HeadUnit.gearSource(r(0, 1), true).contains("gear unknown: sig=0 (Undefined_initial_value) vld=1"))
        assertEquals("gear source: car gear signal (bridge), gear unknown: the car says it isn't valid (initializing)", HeadUnit.gearSource(r(1, 0), true))
        assertEquals("gear source: car gear signal (bridge), gear unknown: the car says it isn't valid (invalid)", HeadUnit.gearSource(r(1, 2), true))
        assertEquals("gear source: head unit (gear signal validity unread)", HeadUnit.gearSource(r(1, null), true))
        assertEquals("gear source: head unit (gear signal not read lately)", HeadUnit.gearSource(null, true))
        assertEquals("gear source: head unit", HeadUnit.gearSource(null, false))
        // the speed never goes in the gear lines (they are logged once per change)
        assertEquals(HeadUnit.gearSource(r(1, 1, 30.0), true), HeadUnit.gearSource(r(1, 1, 31.0), true))
        val report = HeadUnit.gearReport(0, null, null, null, false, 0, true, Gear.P, r(1, 1, 0.4))
        assertTrue(report, report.startsWith("gear sources: gear signal sig=1 (gear_P) vld=1 | car api raw=0"))
        assertEquals(report, HeadUnit.gearReport(0, null, null, null, false, 0, true, Gear.P, r(1, 1, 1.9)))
    }

    // ---- GatedWrites: the signal's P code is now known ----

    @Test fun gatedWritesUseTheSignalsPCode() {
        val parked = GatedWrites.Readings(0, 1, 1, 0.0, 1, Gear.P, false)
        assertNull(GatedWrites.parkReason(parked))
        for (sig in listOf(0, 2, 3, 4, 5, 6, 7, 8)) assertNotNull("$sig", GatedWrites.parkReason(parked.copy(gearSig = sig)))
        assertNotNull(GatedWrites.parkReason(parked.copy(headUnitGear = Gear.UNKNOWN)))   // disagree
        assertNotNull(GatedWrites.parkReason(parked.copy(gearSigValid = 2)))
        assertNotNull(GatedWrites.parkReason(parked.copy(gearSigValid = 0)))
    }

    // ---- one missed answer ----

    /** The last reading counts until it is two seconds old, and a bridge that answered lately is asked again at once. */
    @Test fun aMissedAnswerDoesntTakeTheReadingAway() {
        val r = BridgeGear.Reading(1, 1, 0.0, 1, atMs = 10_000)
        assertEquals(r, BridgeGear.freshOf(r, 10_000 + BridgeGear.FRESH_MS)); assertNull(BridgeGear.freshOf(r, 10_001 + BridgeGear.FRESH_MS))
        assertEquals(BridgeGear.POLL_MS, BridgeGear.pauseMs(r, 12_000)); assertEquals(BridgeGear.POLL_MS, BridgeGear.pauseMs(r, 10_000 + BridgeGear.RECENT_MS))
        assertEquals("gone for good", BridgeGear.ABSENT_MS, BridgeGear.pauseMs(r, 10_001 + BridgeGear.RECENT_MS))
        assertEquals("never there (most cars)", BridgeGear.ABSENT_MS, BridgeGear.pauseMs(null, 12_000))
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc/BridgeGear.kt").let { if (it.exists()) it else java.io.File("app/src/main/java/org/oceanlive/nova/icc/BridgeGear.kt") }.readText()
        assertTrue(src.contains("if (r != null) { last = r; seen = true }"))
    }

    /** Only the car's own word is a confirmed gear; the Car API's old D, all that is left without the bridge, isn't. */
    @Test fun aGearIsConfirmedByTheCarOnly() {
        for (g in listOf(Gear.P, Gear.D, Gear.R, Gear.N)) {
            assertTrue("$g", HeadUnit.gearConfirmed(g, bridge = g, fromLog = null, sensorNewer = false, sensorChangeAgeMs = 90_000))
            assertTrue("$g", HeadUnit.gearConfirmed(g, bridge = null, fromLog = g, sensorNewer = false, sensorChangeAgeMs = 90_000))
            assertFalse("$g", HeadUnit.gearConfirmed(g, bridge = null, fromLog = null, sensorNewer = false, sensorChangeAgeMs = 0))
            assertFalse("$g changed long ago", HeadUnit.gearConfirmed(g, null, null, sensorNewer = true, sensorChangeAgeMs = HeadUnit.BRIDGE_LAG_MS + 1))
            assertTrue("$g just now", HeadUnit.gearConfirmed(g, Gear.P, null, sensorNewer = true, sensorChangeAgeMs = 500))
        }
        assertFalse(HeadUnit.gearConfirmed(Gear.UNKNOWN, Gear.UNKNOWN, null, true, 0))
        assertFalse("the bridge has the last word over the log", HeadUnit.gearConfirmed(Gear.D, Gear.P, Gear.D, false, 0))
    }
}
