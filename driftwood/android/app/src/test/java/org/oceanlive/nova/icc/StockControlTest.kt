package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.ClimateControl.StockControl
import org.oceanlive.nova.icc.ClimateControl.VentControl
import org.oceanlive.nova.link.Gear
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The stock climate page's other controls: exactly its properties and values, and only where they may go out. */
class StockControlTest {
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val sets get() = synchronized(sent) { sent.filter { it.startsWith("SET") } }

    private fun bridge(owner: Boolean = true, reply: (String) -> String? = { "OK" }) {
        VhalBridge.resetForTest()
        VhalBridge.ownerBuild = { owner }
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; reply(l) }
        StockClimate.clock = { System.nanoTime() / 1_000_000 }
    }

    @After fun tearDown() { VhalBridge.resetForTest(); VhalBridge.climateSent = null; StockClimate.setForPreview(null); ClimateActions.resetSeatsForTest()
        OwnerPreview.setNewControlsForTest(false) }

    private fun id(name: String) = VhalProps.byName.getValue("FISKER_BUS1_$name").id

    @Test fun everyIdAndValueIsTheStockPages() {
        val want = mapOf(
            StockControl.POWER to Triple(557843898, 557847245, setOf(1, 2)),
            StockControl.SYNC to Triple(557843867, 557842707, setOf(1)),
            StockControl.REAR_LEFT_SEAT to Triple(557843844, 557843011, setOf(1, 2, 3, 4)),
            StockControl.REAR_RIGHT_SEAT to Triple(557843845, 557843012, setOf(1, 2, 3, 4)),
            StockControl.REAR_LOCK to Triple(557843855, 557843025, setOf(0, 1)),
        )
        assertEquals(StockControl.entries.toSet(), want.keys)
        for ((c, w) in want) {
            val p = VhalProps.byName.getValue(c.prop)
            assertEquals(c.name, w.first, p.id)
            assertEquals(c.name, w.second, VhalProps.byName.getValue(c.status).id)
            assertEquals(c.name, w.third, c.values)
            assertTrue(c.prop, VhalBridge.WriteRules.writable(p))
            assertEquals(c.name, "I", p.t)
        }
        val vents = mapOf(
            VentControl.LEFT to listOf(557843713, 557843714, 557842718, 557842719),
            VentControl.MID_LEFT to listOf(557843716, 557843717, 557842721, 557842722),
            VentControl.MID_RIGHT to listOf(557843719, 557843720, 557842724, 557842725),
            VentControl.RIGHT to listOf(557843722, 557843723, 557842727, 557842728),
        )
        assertEquals(VentControl.entries.toSet(), vents.keys)
        for ((v, w) in vents) {
            assertEquals(v.name, w, listOf(v.upDown, v.leftRight, v.upDownStatus, v.leftRightStatus).map { VhalProps.byName.getValue(it).id })
            for (n in listOf(v.upDown, v.leftRight)) assertTrue(n, VhalBridge.WriteRules.writable(VhalProps.byName.getValue(n)))
        }
    }

    /** They are a list of their own: the screens that show and poll every [ClimateControl.Control] get nothing new. */
    @Test fun theOldListIsAsItWas() {
        assertEquals(listOf("AC", "AUTO", "RECIRC", "FRONT_DEFROST", "REAR_DEFROST", "WHEEL_HEAT", "DRIVER_SEAT_HEAT", "PASSENGER_SEAT_HEAT", "FAN", "AIRFLOW"),
            ClimateControl.Control.entries.map { it.name })
        assertNull(ClimateControl.of("FISKER_BUS1_ICC_DRVRSYNCREQ"))
        assertNull(ClimateControl.of(ClimateControl.MARKER))
    }

    @Test fun nothingIsConfirmedBeforeItsTestInTheCar() {
        assertTrue(StockControl.entries.none { it.confirmed })
        assertTrue("pointed, closed and opened in a car", ClimateControl.VENTS_CONFIRMED)
        val none = StockClimate.offers(owner = false)
        assertEquals(StockClimate.Offers(power = false, sync = false, vents = true, rearSeats = false, rearLock = false, airbag = false), none)
        assertEquals(StockClimate.Offers(power = true, sync = true, vents = true, rearSeats = true, rearLock = true, airbag = true), StockClimate.offers(owner = true))
    }

    /** The public build, the testers' one, and the owner's with its switch off. */
    @Test fun withoutTheOwnersSwitchNoneOfThemGoesOut() {
        bridge(owner = false)
        for (c in StockControl.entries) for (v in c.values) assertTrue("$c $v", VhalBridge.writeStock(c, v) is VhalBridge.Result.Err)
        assertEquals(emptyList<String>(), sent.toList())                       // not even the bridge was asked
        // the vents are confirmed: they don't ask for the switch
        for (v in VentControl.entries) {
            assertTrue(VhalBridge.writeVent(v, 6, 6).isOk)
            assertTrue(VhalBridge.writeVent(v, null, 12).isOk)
        }
        assertEquals(12, sets.size)
    }

    @Test fun onlyTheseValues() {
        bridge()
        for (c in StockControl.entries) for (v in -1..8) if (v !in c.values) assertTrue("$c $v", VhalBridge.writeStock(c, v) is VhalBridge.Result.Err)
        for (v in VentControl.entries) for ((y, x) in listOf(0 to 6, 6 to 0, 12 to 6, 6 to 12, 13 to 6, 6 to 13, null to 6, null to 13, null to 0))
            assertTrue("$v $y/$x", VhalBridge.writeVent(v, y, x) is VhalBridge.Result.Err)
        assertEquals(emptyList<String>(), sets)
    }

    @Test fun oneCommandAloneInAnyGear() {
        bridge()
        VhalBridge.gear = { Gear.D }
        assertTrue(VhalBridge.writeStock(StockControl.POWER, 2).isOk)
        assertTrue(VhalBridge.writeStock(StockControl.REAR_LEFT_SEAT, 1).isOk)
        assertTrue(VhalBridge.writeStock(StockControl.REAR_LOCK, 0).isOk)
        assertEquals(listOf("SETI 557843898 2", "SETI 557843844 1", "SETI 557843855 0"), sets)     // no marker before a seat
    }

    @Test fun neverInDemoOnTheMainThreadOrDuringAnUpdate() {
        bridge()
        fun refused(why: String) {
            for (c in StockControl.entries) assertTrue(why, VhalBridge.writeStock(c, c.values.first()) is VhalBridge.Result.Err)
            assertTrue(why, VhalBridge.writeVent(VentControl.LEFT, 6, 6) is VhalBridge.Result.Err)
        }
        VhalBridge.demo = { true }; refused("demo"); VhalBridge.demo = { false }
        VhalBridge.onMainThread = { true }; refused("main thread"); VhalBridge.onMainThread = { false }
        VhalBridge.flashing = { true }; refused("update")
        assertEquals(emptyList<String>(), sets)
    }

    @Test fun aVentIsUpDownThenLeftRight() {
        bridge()
        assertTrue(VhalBridge.writeVent(VentControl.MID_RIGHT, 1, 11).isOk)
        assertTrue(VhalBridge.writeVent(VentControl.LEFT, null, 12).isOk)
        assertEquals(listOf("SETI 557843719 1", "SETI 557843720 11", "SETI 557843714 12"), sets)
        sent.clear()
        VhalBridge.transport = VhalBridge.Transport { l -> sent += l; if (l.startsWith("SETI 557843713")) "ERR busy" else "OK" }
        assertTrue(VhalBridge.writeVent(VentControl.LEFT, 6, 6) is VhalBridge.Result.Err)
        assertEquals(listOf("SETI 557843713 6"), sets)                         // the first one failed: not half a direction
    }

    @Test fun seatCodesBothWays() {
        assertEquals(listOf(4, 3, 2, 1), (0..3).map { ClimateControl.seatCode(it) })
        assertEquals(listOf(null, 3, 2, 1, 0, null), (0..5).map { ClimateControl.seatLevel(it) })
        assertNull(ClimateControl.seatLevel(null))
    }

    /** Automatic heated seats must see the owner's own hand on a front seat, with the level it stands for. */
    @Test fun aFrontSeatTellsTheAutomaticSeats() {
        bridge()
        val told = java.util.Collections.synchronizedList(mutableListOf<Pair<ClimateControl.Control, Int>>())
        VhalBridge.climateSent = { c, v -> told += c to v }
        assertTrue(press { StockClimate.frontSeat(true, 3, it) }.isOk); assertTrue(press { StockClimate.frontSeat(false, 0, it) }.isOk)
        assertTrue(press { StockClimate.rearSeat(true, 3, it) }.isOk); assertTrue(press { StockClimate.power(true, it) }.isOk)
        assertEquals(listOf(ClimateControl.Control.DRIVER_SEAT_HEAT to 3, ClimateControl.Control.PASSENGER_SEAT_HEAT to 0), told.toList())
    }

    // ---- the page's presses ----

    /** Runs [press] and waits for its answer. */
    private fun press(press: ((VhalBridge.Result) -> Unit) -> Unit): VhalBridge.Result {
        val done = CountDownLatch(1)
        var r: VhalBridge.Result? = null
        press { r = it; done.countDown() }
        assertTrue("no answer", done.await(5, TimeUnit.SECONDS))
        return r!!
    }

    @Test fun powerOffTakesTheFrontDefrostAlong() {
        bridge { l -> if (l == "GETI ${id("ECC_MAXFRNTDEFRST")}") "OK 1" else "OK" }
        assertTrue(press { StockClimate.power(false, it) }.isOk)
        assertEquals(listOf("SETI 557843898 1", "SETI 557843872 1", "SETI 557843898 2"), sets)
    }

    /** The windshield defrost and the fan are neighbours on the lower screen's strip: a tap on each, one after the other, and the defrost's toggle goes out once. */
    @Test fun theClimateOffRightAfterTheDefrost() {
        val defrost = "SETI 557843872 1"; val off = "SETI 557843898 2"; var now = 1_000_000L
        for ((was, reads, toggles) in listOf(Triple(true, "OK 1", 1), Triple(false, "OK 0", 1), Triple(false, "OK 1", 2), Triple(null, "OK 1", 1))) {
            sent.clear(); StockClimate.setForPreview(null)
            bridge { l -> if (l == "GETI ${id("ECC_MAXFRNTDEFRST")}") reads else "OK" }
            now += 60_000; StockClimate.clock = { now }
            assertTrue(press { ClimateActions.frontDefrost(was, it) }.isOk); now += 1_500
            assertTrue(press { StockClimate.power(false, it) }.isOk)
            assertEquals("was $was", toggles, sets.count { it == defrost }); assertEquals(off, sets.last())
        }
        // two on the climate page, each the other way
        sent.clear(); StockClimate.setForPreview(null); now += 60_000
        repeat(2) { assertTrue(press { ClimateActions.frontDefrost(true, it) }.isOk); now += 200 }
        now += 800; assertTrue(press { StockClimate.power(false, it) }.isOk)
        assertEquals("off, on again, and off with the climate", 3, sets.count { it == defrost })
    }

    @Test fun powerOffAloneWithTheDefrostOffOrNotRead() {
        for (reading in listOf("OK 0", "ERR nothing")) {
            sent.clear()
            bridge { l -> if (l == "GETI ${id("ECC_MAXFRNTDEFRST")}") reading else "OK" }
            assertTrue(press { StockClimate.power(false, it) }.isOk)
            assertEquals(reading, listOf("SETI 557843898 2"), sets)
        }
        sent.clear()
        assertTrue(press { StockClimate.power(true, it) }.isOk)
        assertEquals(listOf("SETI 557843898 1"), sets)
    }

    @Test fun syncOnSwitchesTheClimateOnFirstAndNeverTogglesTheWrongWay() {
        var reads = "OK 0"; var now = 1_000_000L
        StockClimate.setForPreview(null)
        bridge { l -> if (l == "GETI ${id("ECC_SYNCSTS")}") reads else "OK" }
        StockClimate.clock = { now }
        assertTrue(press { StockClimate.sync(true, it) }.isOk)
        assertEquals(listOf("SETI 557843898 1", "SETI 557843867 1"), sets)
        // a second quick tap, the car still reading as before: another toggle would switch it off again
        sent.clear(); now += 1_100
        assertEquals(StockClimate.STILL_FOLLOWING, (press { StockClimate.sync(true, it) } as VhalBridge.Result.Err).message)
        assertEquals(emptyList<String>(), sets)
        now += 3_000; reads = "OK 1"
        assertTrue(press { StockClimate.sync(true, it) }.isOk)                  // on already (pressed on the car): nothing
        assertEquals(emptyList<String>(), sets)
        assertTrue(press { StockClimate.sync(false, it) }.isOk)
        assertEquals(listOf("SETI 557843867 1"), sets)
    }

    /** A toggle, and a lock that has two ways: without a reading a tap could do the opposite, so it does nothing and says so. */
    @Test fun nothingGoesOutBlind() {
        for (reading in listOf("ERR nothing", "OK", "OK x")) {
            sent.clear(); StockClimate.setForPreview(null); bridge { reading }
            for (on in listOf(true, false)) assertEquals(StockClimate.NOT_READ, (press { StockClimate.sync(on, it) } as VhalBridge.Result.Err).message)
            assertEquals("not even the climate's own switch before it", emptyList<String>(), sets)
        }
        bridge()
        assertEquals(StockClimate.NOT_READ, (press { StockClimate.rearLock(null, it) } as VhalBridge.Result.Err).message)
        assertEquals(emptyList<String>(), sets)
        // the page hands on what it reads: the other way from there, or that it doesn't know
        assertTrue("StockClimate.rearLock(r.rearLocked?.not()," in java.io.File("src/main/java/org/oceanlive/nova/ui/StockClimateScreen.kt").readText())
        // with the owner's switch off the tap still says where that is
        bridge(owner = false)
        assertEquals(OwnerPreview.newControlsOff, (press { StockClimate.rearLock(null, it) } as VhalBridge.Result.Err).message)
    }

    /** A wrong airbag mark is worse than none: until it was compared with the car's own, the owner's switch decides. */
    @Test fun theAirbagMarkOnlyWithTheOwnersSwitch() {
        assertFalse(ClimateControl.AIRBAG_CONFIRMED)
        assertFalse(StockClimate.showsAirbag(offered = true, switchOn = false)); assertTrue(StockClimate.showsAirbag(offered = true, switchOn = true))
        for (on in listOf(true, false)) assertFalse("not offered in this build", StockClimate.showsAirbag(offered = false, switchOn = on))
        assertTrue(StockClimate.showsAirbag(offered = true, switchOn = false, confirmed = true))
        val code = java.io.File("src/main/java/org/oceanlive/nova/ui/StockReadings.kt").readText()
        assertTrue("it follows the switch while the page is open", "OwnerPreview.newControlsSwitch.collectAsState()" in code.substringAfter("fun rememberAirbag()").substringBefore("\n}"))
    }

    /** The defrost's press is a toggle and its reading lags: two quick taps on the air pill end it once, never on again. */
    @Test fun twoQuickTapsOnTheAirPillEndTheDefrostOnce() {
        var now = 1_000_000L
        StockClimate.setForPreview(null)
        bridge { l -> if (l == "GETI ${id("ECC_MAXFRNTDEFRST")}") "OK 1" else "OK" }          // it goes on saying "on"
        StockClimate.clock = { now }
        val defrost = "SETI 557843872 1"; val air = { m: Int -> "SETI ${id("ICC_DRVRBLOWMODREQ")} $m" }
        assertTrue(press { StockClimate.airflow(3, it) }.isOk)
        assertEquals("the defrost ends before the air goes to the feet", listOf(defrost, air(3)), sets.filter { it != "SETI 557843898 1" })
        now += 1_100
        assertTrue(press { StockClimate.airflow(1, it) }.isOk)
        now += 1_100
        assertTrue(press { StockClimate.airflow(null, it) }.isOk)                              // its own tab: only the defrost
        assertEquals(1, sets.count { it == defrost })
        assertEquals(listOf(air(3), air(1)), sets.filter { it.startsWith("SETI ${id("ICC_DRVRBLOWMODREQ")}") })
        // long after, and still on: switched on again on the car's own buttons, so it ends again
        now += 5_000
        assertTrue(press { StockClimate.airflow(2, it) }.isOk)
        assertEquals(2, sets.count { it == defrost })
        // the climate off, right after: the defrost went off with that press already
        now += 1_100
        assertTrue(press { StockClimate.power(false, it) }.isOk)
        assertEquals(2, sets.count { it == defrost }); assertEquals("SETI 557843898 2", sets.last())
        assertTrue(StockClimate.endsDefrost(true, 3_000)); assertFalse(StockClimate.endsDefrost(true, 2_999))
        assertFalse(StockClimate.endsDefrost(false, 60_000)); assertFalse(StockClimate.endsDefrost(null, 60_000))
        // just switched on, and it reads so: that is to be ended; just switched off, or nobody knows: not once more; and never against the reading
        assertTrue(StockClimate.endsDefrost(true, 1_000, to = true)); assertFalse(StockClimate.endsDefrost(true, 1_000, to = false)); assertFalse(StockClimate.endsDefrost(true, 1_000, to = null))
        for (reads in listOf(false, null)) for (to in listOf(true, false, null)) assertFalse(StockClimate.endsDefrost(reads, 1_000, to))
        assertTrue("the car has followed by now", StockClimate.endsDefrost(true, 3_000, to = false))
    }

    @Test fun theAirPillLeavesADefrostThatIsOffAlone() {
        for (reading in listOf("OK 0", "ERR nothing")) {
            sent.clear(); StockClimate.setForPreview(null)
            bridge { l -> if (l == "GETI ${id("ECC_MAXFRNTDEFRST")}") reading else "OK" }
            assertTrue(press { StockClimate.airflow(4, it) }.isOk)
            assertFalse(reading, "SETI 557843872 1" in sets)
        }
    }

    /** Nothing goes out for a seat while the car saves its battery. */
    @Test fun noSeatHeatWhileTheBatteryIsLow() {
        StockClimate.setForPreview(null, offers = StockClimate.offers(owner = true))
        bridge { l -> if (l == "GETI ${id("BCM_APPLIANCECLSLVL")}") "OK 3" else "OK" }
        for (r in listOf(press { StockClimate.frontSeat(true, 3, it) }, press { StockClimate.rearSeat(true, 0, it) }))
            assertTrue((r as VhalBridge.Result.Err).message.contains("battery"))
        assertEquals(emptyList<String>(), sets)
        for (level in listOf("OK 1", "OK 0", "ERR nothing")) {
            sent.clear()
            bridge { l -> if (l == "GETI ${id("BCM_APPLIANCECLSLVL")}") level else "OK" }
            assertTrue(level, press { StockClimate.frontSeat(false, 1, it) }.isOk)
            assertEquals(level, listOf("SETI 557843898 1", "SETI 557843843 3"), sets)
        }
    }

    @Test fun seatsAndLock() {
        bridge()
        StockClimate.setForPreview(null, offers = StockClimate.offers(owner = true))
        assertTrue(press { StockClimate.frontSeat(true, 3, it) }.isOk)
        assertTrue(press { StockClimate.rearSeat(false, 0, it) }.isOk)
        assertTrue(press { StockClimate.rearLock(true, it) }.isOk)
        assertTrue(press { StockClimate.rearLock(false, it) }.isOk)
        assertEquals(listOf("SETI 557843898 1", "SETI 557843836 1", "SETI 557843845 4", "SETI 557843855 0", "SETI 557843855 1"), sets)
        assertEquals(3, ClimateActions.seats.value[true])
    }

    /** The front seats were tried in the car: in every build, with the switch or without, the press of the other climate screens. */
    @Test fun theFrontSeatsGoOutInEveryBuild() {
        for (owner in listOf(false, true)) for (level in 0..3) {
            sent.clear(); bridge(owner); StockClimate.setForPreview(null)
            assertTrue(press { StockClimate.frontSeat(false, level, it) }.isOk)
            assertEquals(ClimateControl.commands(ClimateControl.Control.PASSENGER_SEAT_HEAT, level), sets)
            assertEquals("SETI 557843843 ${4 - level}", sets.last())
            assertEquals(level, ClimateActions.seats.value[false])
        }
    }

    // ---- the owner's switch ----

    /** Every press of a control nobody has tried. */
    private val new: List<Pair<String, ((VhalBridge.Result) -> Unit) -> Unit>> = listOf(
        "power on" to { d -> StockClimate.power(true, d) }, "power off" to { d -> StockClimate.power(false, d) },
        "sync on" to { d -> StockClimate.sync(true, d) }, "sync off" to { d -> StockClimate.sync(false, d) },
        "rear left" to { d -> StockClimate.rearSeat(true, 3, d) }, "rear right" to { d -> StockClimate.rearSeat(false, 0, d) },
        "lock" to { d -> StockClimate.rearLock(true, d) }, "unlock" to { d -> StockClimate.rearLock(false, d) },
    )

    /** The owner's car with its switch off: nothing is read or sent (not even the front defrost's toggle), and the tap says where the switch is. */
    @Test fun switchedOffATapSaysWhereTheSwitchIs() {
        bridge { "OK 1" }                                                       // the front defrost reads on
        VhalBridge.ownerBuild = { OwnerPreview.newControls }                    // the real question, not a test's answer
        assertFalse(OwnerPreview.newControls)
        for ((name, tap) in new) assertEquals(name, OwnerPreview.newControlsOff, (press(tap) as VhalBridge.Result.Err).message)
        assertEquals(emptyList<String>(), sent.toList())
        // the vents are no longer new
        assertTrue(press { StockClimate.vent(StockClimate.Vent.LEFT, 0, 0, it) }.isOk); assertTrue(press { StockClimate.closeVent(StockClimate.Vent.RIGHT, it) }.isOk)
        sent.clear()
        assertTrue("New car controls" in OwnerPreview.NEW_CONTROLS_OFF && "Developer tools" in OwnerPreview.NEW_CONTROLS_OFF && "\n" !in OwnerPreview.NEW_CONTROLS_OFF)
        // by the names Settings has on OV Oops' pages
        val tools = org.oceanlive.nova.ui.StockName.of("Developer tools")
        assertTrue("Settings, ${tools.label}, More, Developer tools" in OwnerPreview.NEW_CONTROLS_OFF)
        // there are no Developer tools without Developer options: then that comes first
        assertEquals(OwnerPreview.NEW_CONTROLS_NO_TOOLS, OwnerPreview.newControlsOff(dev = false, oops = true, list = false)); assertEquals(OwnerPreview.NEW_CONTROLS_OFF, OwnerPreview.newControlsOff(dev = true, oops = true, list = false))
        assertEquals("Settings, ${org.oceanlive.nova.ui.StockFirst.DEVELOPER.under.label}", OwnerPreview.NEW_CONTROLS_NO_TOOLS.substringAfter(": "))
        try { OwnerPreview.devOptions = { false }; OwnerPreview.oops = { true }
            assertEquals(OwnerPreview.NEW_CONTROLS_NO_TOOLS, (press { StockClimate.power(true, it) } as VhalBridge.Result.Err).message)
        } finally { OwnerPreview.devOptions = { true }; OwnerPreview.oops = { org.oceanlive.nova.ui.Stock.on } }
        // the switch on, and at once each of them goes out
        org.junit.Assume.assumeTrue(OwnerPreview.untriedCommands)
        OwnerPreview.setNewControlsForTest(true)
        for ((name, tap) in new) { sent.clear(); StockClimate.setForPreview(null); press(tap).let { r -> assertTrue("$name $r", r.isOk) } }
        assertTrue(sets.isNotEmpty())
        OwnerPreview.setNewControlsForTest(false)
        sent.clear()
        assertTrue(press { StockClimate.power(true, it) } is VhalBridge.Result.Err); assertEquals(emptyList<String>(), sent.toList())
    }
}
