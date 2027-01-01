package org.oceanlive.nova.icc

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.ClimateControl.StockControl
import org.oceanlive.nova.icc.ClimateControl.VentControl
import org.oceanlive.nova.link.Gear
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The stock climate page's other controls: exactly its properties and values, and only where they may go out. */
class StockControlTest {
    private val sent = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val sets get() = synchronized(sent) { sent.filter { it.startsWith("SET") } }

    /**
     * [reply]: what the car answers. It follows each of these controls at once ([follows]), as its reading shows, unless [reply]
     * has its own word on that reading.
     */
    private fun bridge(follows: Boolean = true, reply: (String) -> String? = { "OK" }) {
        VhalBridge.resetForTest()
        StockClimate.followMs = 2
        val reads = java.util.concurrent.ConcurrentHashMap<Int, String>()
        VhalBridge.transport = VhalBridge.Transport { l ->
            sent += l
            val p = l.split(' '); val said = reply(l)
            for (c in StockControl.entries) if (follows && p[0] == "SETI" && p[1].toInt() == VhalProps.byName.getValue(c.prop).id && said?.startsWith("OK") == true) VhalProps.byName.getValue(c.status).id.let { s ->
                reads[s] = if (c == StockControl.SYNC && reads[s] == "1") "0" else if (c == StockControl.SYNC) "1" else p[2]
            }
            if (p[0] == "GETI" && said == "OK") reads[p[1].toInt()]?.let { "OK $it" } ?: said else said
        }
        StockClimate.clock = { System.nanoTime() / 1_000_000 }
    }

    @After fun tearDown() { VhalBridge.resetForTest(); VhalBridge.climateSent = null; StockClimate.followMs = 500; StockClimate.setForPreview(null); ClimateActions.resetSeatsForTest() }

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

    @Test fun confirmedControlsDoNotTriggerTheFirstUseNotice() {
        assertEquals(setOf(StockControl.POWER, StockControl.SYNC), StockControl.entries.filter { it.confirmed }.toSet()); assertFalse(ClimateControl.AIRBAG_CONFIRMED)
        // so the page says it, once, by the names on it; and nothing any more of one that is confirmed, or that the car hasn't got
        val all = StockClimate.Offers.ALL; val logic = org.oceanlive.nova.ui.StockClimateLogic
        assertEquals("New, not tried in every car yet: Rear and the rear seats", logic.news(all))
        assertNull(logic.news(StockClimate.Offers.FIRST))
        assertEquals("New, not tried in every car yet: Rear", logic.news(all.copy(power = false, sync = false, rearLeft = false, rearRight = false)))
        assertEquals("New, not tried in every car yet: SYNC", logic.news(all) { it != StockControl.SYNC }); assertNull(logic.news(all) { true })
    }

    // ---- which of them this car has ----

    private fun reads(vararg r: Pair<StockControl, String?>, other: String? = "1") = r.associate { (c, v) -> c.status to v } + (LiveCatalog.FAN to other)

    /** Climate power and SYNC are there until the car has answered three times without them; the rear seats and the rear panel come with their first reading, and one that came stays. */
    @Test fun whatTheCarDoesntReportIsntThere() {
        val none = arrayOf<Pair<StockControl, String?>>(StockControl.POWER to null, StockControl.SYNC to null, StockControl.REAR_LEFT_SEAT to null, StockControl.REAR_RIGHT_SEAT to null, StockControl.REAR_LOCK to null)
        val car = StockClimate.CarHas()
        repeat(9) { assertEquals("the bridge is down: that says nothing about the car", StockClimate.Offers.FIRST, car.heard(reads(*none, other = null))) }
        repeat(2) { assertEquals(StockClimate.Offers.FIRST, car.heard(reads(*none))) }
        assertEquals("three answers without them", StockClimate.Offers(power = false, sync = false, rearLeft = false, rearRight = false, rearLock = false), car.heard(reads(*none)))
        // late is better than never, and one look that misses it takes nothing away
        assertTrue(car.heard(reads(StockControl.POWER to "2")).power); repeat(5) { assertTrue(car.heard(reads(*none)).power) }
        // a car without the hardware says 0 for a seat, which is none of its levels; the rear panel's 0 is "locked"
        val sport = StockClimate.CarHas(); val r = reads(StockControl.POWER to "1", StockControl.SYNC to "0", StockControl.REAR_LEFT_SEAT to "0", StockControl.REAR_RIGHT_SEAT to "7", StockControl.REAR_LOCK to "3")
        assertEquals(StockClimate.Offers.FIRST, sport.heard(r)); assertEquals(StockClimate.Offers.ALL, sport.heard(reads(StockControl.REAR_LEFT_SEAT to "4", StockControl.REAR_RIGHT_SEAT to "1", StockControl.REAR_LOCK to "0")))
        // a rear panel that has only ever said 0 and doesn't move: after the second press that changed nothing its key goes, until it says 1
        assertTrue("once may be anything", sport.lockStayed().rearLock); assertFalse(sport.lockStayed().rearLock); assertFalse(sport.heard(reads(StockControl.REAR_LOCK to "0")).rearLock)
        assertTrue(sport.heard(reads(StockControl.REAR_LOCK to "1")).rearLock); assertTrue("it is there", sport.lockStayed().rearLock)
        // asked for something else: nothing is learned
        val other = StockClimate.CarHas(); repeat(9) { assertEquals(StockClimate.Offers.FIRST, other.heard(mapOf(LiveCatalog.FAN to "3"))) }
    }

    /** They go out in every build, and the bridge asks for no switch; the vents as well. */
    @Test fun everyBuildHasThem() {
        bridge()
        for (build in listOf(true, false)) { VhalBridge.ownerBuild = { build }
            for (c in StockControl.entries) for (v in c.values) assertTrue("$c $v", VhalBridge.writeStock(c, v).isOk)
            for (v in VentControl.entries) { assertTrue(VhalBridge.writeVent(v, 6, 6).isOk); assertTrue(VhalBridge.writeVent(v, null, 12).isOk) }
        }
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

    @Test fun fanHoldWakesClimateWithoutTogglingAutoOff() {
        val mode = ClimateControl.Control.AUTO
        val autoRead = "GETI ${VhalProps.byName.getValue(LiveCatalog.CLIMATE_STATUS.getValue(mode)).id}"
        val powerRead = "GETI ${VhalProps.byName.getValue(StockControl.POWER.status).id}"
        val commands = ClimateControl.commands(mode, 1)
        for (startingAuto in listOf(true, false)) for (startingPower in listOf(false, true)) {
            StockClimate.setForPreview(null); sent.clear()
            var enabled = startingAuto
            var powered = startingPower
            bridge { line ->
                when (line) {
                    autoRead -> if (enabled) "OK 1" else "OK 0"
                    powerRead -> if (powered) "OK 1" else "OK 2"
                    commands.first() -> { powered = true; "OK" }
                    commands.last() -> { enabled = !enabled; "OK" }
                    else -> "OK"
                }
            }
            assertTrue(press { StockClimate.autoOn(false, it) }.isOk)
            assertTrue(powered && enabled)
            assertEquals(when { !startingAuto -> commands; !startingPower -> commands.take(1); else -> emptyList() }, sets)
        }
        sent.clear(); bridge { "OK" }
        assertEquals(StockClimate.NOT_READ, (press { StockClimate.autoOn(false, it) } as VhalBridge.Result.Err).message)
        assertTrue(sets.isEmpty())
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
        var slow = true
        bridge { l -> if (l == "SETI 557843867 1" && !slow) reads = "OK 0"; if (l == "GETI ${id("ECC_SYNCSTS")}") reads else "OK" }
        StockClimate.clock = { now }
        assertEquals(StockClimate.NOT_FOLLOWED, (press { StockClimate.sync(true, it) } as VhalBridge.Result.Err).message)
        assertEquals(listOf("SETI 557843898 1", "SETI 557843867 1"), sets)
        // a second quick tap, the car still reading as before: another toggle would switch it off again
        sent.clear(); now += 1_100
        assertEquals(StockClimate.STILL_FOLLOWING, (press { StockClimate.sync(true, it) } as VhalBridge.Result.Err).message)
        assertEquals(emptyList<String>(), sets)
        now += 3_000; reads = "OK 1"; slow = false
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
    }

    /** Only what the car's own two lamps say, and that nobody has compared it yet. */
    @Test fun theAirbagMarkSaysThatItIsUnconfirmed() {
        val bar = java.io.File("src/main/java/org/oceanlive/nova/ui/StockStatusBar.kt").readText()
        assertTrue("if (org.oceanlive.nova.OwnerPreview.tellsGuess(org.oceanlive.nova.icc.ClimateControl.AIRBAG_CONFIRMED)) StockWord(\"unconfirmed\"" in bar)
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
        assertTrue(press { StockClimate.frontSeat(true, 3, it) }.isOk)
        assertTrue(press { StockClimate.rearSeat(false, 0, it) }.isOk)
        assertTrue(press { StockClimate.rearLock(true, it) }.isOk)
        assertTrue(press { StockClimate.rearLock(false, it) }.isOk)
        assertEquals(listOf("SETI 557843898 1", "SETI 557843836 1", "SETI 557843845 4", "SETI 557843855 0", "SETI 557843855 1"), sets)
        assertEquals(3, ClimateActions.seats.value[true])
    }

    /** The press of the other climate screens. */
    @Test fun theFrontSeats() {
        for (level in 0..3) {
            sent.clear(); bridge(); StockClimate.setForPreview(null)
            assertTrue(press { StockClimate.frontSeat(false, level, it) }.isOk)
            assertEquals(ClimateControl.commands(ClimateControl.Control.PASSENGER_SEAT_HEAT, level), sets)
            assertEquals("SETI 557843843 ${4 - level}", sets.last())
            assertEquals(level, ClimateActions.seats.value[false])
        }
    }

    // ---- whether the car followed ----

    /** Every press of a control nobody has seen in a car, and what its reading says once it is done. */
    private val new: List<Triple<String, Pair<StockControl, String>, ((VhalBridge.Result) -> Unit) -> Unit>> = listOf(
        Triple("power on", StockControl.POWER to "1") { d -> StockClimate.power(true, d) }, Triple("power off", StockControl.POWER to "2") { d -> StockClimate.power(false, d) },
        Triple("sync on", StockControl.SYNC to "1") { d -> StockClimate.sync(true, d) }, Triple("sync off", StockControl.SYNC to "0") { d -> StockClimate.sync(false, d) },
        Triple("rear left", StockControl.REAR_LEFT_SEAT to "1") { d -> StockClimate.rearSeat(true, 3, d) }, Triple("rear right", StockControl.REAR_RIGHT_SEAT to "4") { d -> StockClimate.rearSeat(false, 0, d) },
        Triple("lock", StockControl.REAR_LOCK to "0") { d -> StockClimate.rearLock(true, d) }, Triple("unlock", StockControl.REAR_LOCK to "1") { d -> StockClimate.rearLock(false, d) })

    /** The command alone is no proof: "done" is what the car's own reading shows, and one that shows nothing new says so. */
    @Test fun aPressThatChangedNothingSaysSo() {
        for ((name, wants, tap) in new) {
            val (c, done) = wants; val get = "GETI ${VhalProps.byName.getValue(c.status).id}"
            // what it read before, the other way round
            val before = when (done) { "1" -> if (c == StockControl.REAR_LOCK || c == StockControl.POWER || c == StockControl.SYNC) "0" else "4"; "0", "2" -> "1"; else -> "2" }
            var reads = before; var looks = 0; var after = done
            fun car() { sent.clear(); StockClimate.setForPreview(null); looks = 0; reads = before
                bridge(follows = false) { l -> if (l == get) "OK $reads".also { if (++looks == 4) reads = after } else "OK" } }
            car(); assertTrue("$name: the car takes a moment", press(tap).isOk); assertTrue(sets.isNotEmpty())
            after = before; car(); assertEquals("$name: it reads as before", StockClimate.NOT_FOLLOWED, (press(tap) as VhalBridge.Result.Err).message); assertTrue(sets.isNotEmpty())
            // it said how it was, and nothing any more
            after = ""; car(); val r = press(tap); assertEquals("$name: it says nothing", StockClimate.NOT_SAID, (r as VhalBridge.Result.Err).message)
            // the car didn't take the command: its own answer, at once
            sent.clear(); StockClimate.setForPreview(null); bridge(follows = false) { l -> if (l == get) "OK $before" else if (l.startsWith("SETI")) "ERR busy" else "OK" }
            assertEquals(name, "busy", (press(tap) as VhalBridge.Result.Err).message)
        }
        val page = java.io.File("src/main/java/org/oceanlive/nova/ui/StockClimateScreen.kt").readText()
        for (n in listOf("key.label", "\"Rear panel lock\"", "\"\$who seat heat\"")) assertTrue("the page says it by the control's own name: $n", "stockFailed($n, note)" in page)
    }

    /** And the lock's own press tells it. */
    @Test fun aDeadRearKeyGoes() {
        val lock = "GETI ${VhalProps.byName.getValue(StockControl.REAR_LOCK.status).id}"
        bridge(follows = false) { l -> if (l == lock) "OK 0" else "OK" }
        StockClimate.heard(reads(StockControl.REAR_LOCK to "0")); assertTrue(StockClimate.offers.value.rearLock)
        repeat(2) { assertTrue(StockClimate.offers.value.rearLock); assertEquals(StockClimate.NOT_FOLLOWED, (press { d -> StockClimate.rearLock(false, d) } as VhalBridge.Result.Err).message) }
        assertFalse(StockClimate.offers.value.rearLock)
    }

    /** The rear seat's reading stays at off: with the page's own rule the key still goes high, middle, low, off, however long between the taps. */
    @Test fun aRearSeatGoesOffAlsoWhenItsReadingStaysAtOff() {
        assertFalse(ClimateControl.REAR_SEATS_CONFIRMED); val logic = org.oceanlive.nova.ui.StockClimateLogic
        for (left in listOf(true, false)) {
            val c = if (left) StockControl.REAR_LEFT_SEAT else StockControl.REAR_RIGHT_SEAT
            sent.clear(); StockClimate.setForPreview(null); bridge(follows = false) { l -> if (l == "GETI ${VhalProps.byName.getValue(c.status).id}") "OK 4" else "OK" }
            val stuck = StockClimate.Readings(rearLeftSeat = 0, rearRightSeat = 0)
            repeat(5) { i ->
                val r = press { StockClimate.rearSeat(left, logic.seatNext(logic.rearSeat(stuck, left, StockClimate.rearSeats.value))!!, it) }
                assertEquals("$i", if (i == 3) VhalBridge.Result.Ok::class else VhalBridge.Result.Err::class, r::class)
            }
            assertEquals(listOf(1, 2, 3, 4, 1).map { "SETI ${VhalProps.byName.getValue(c.prop).id} $it" }, sets); assertEquals(setOf(left), StockClimate.rearSeats.value.keys)
        }
        // what never went out counts for nothing; without an answer it may have
        StockClimate.setForPreview(null); bridge { l -> if (l.startsWith("SETI")) "ERR busy" else "OK" }; press { StockClimate.rearSeat(true, 3, it) }; assertEquals(emptyMap<Boolean, Int>(), StockClimate.rearSeats.value)
        bridge { l -> if (l.startsWith("SETI")) "" else "OK" }; press { StockClimate.rearSeat(true, 3, it) }; assertEquals(mapOf(true to 3), StockClimate.rearSeats.value)
        assertEquals("before anything was sent the reading counts", 2, logic.rearSeat(StockClimate.Readings(rearLeftSeat = 2), true, mapOf(false to 1)))
        assertEquals("once confirmed it counts first", 0, logic.rearSeat(StockClimate.Readings(rearLeftSeat = 0), true, mapOf(true to 3), readingFirst = true))
        assertTrue("StockClimateLogic.rearSeat(r, left, sent)" in java.io.File("src/main/java/org/oceanlive/nova/ui/StockClimateScreen.kt").readText())
    }

    /** The key of the climate page and of Home: the other way from what it shows, and nothing while the switch isn't read. */
    @Test fun thePowerKeyNeverGuesses() {
        val head = org.oceanlive.nova.ui.StockClimateLogic.Head.POWER
        fun tap(r: StockClimate.Readings): Pair<List<String>, String> {
            sent.clear(); StockClimate.setForPreview(null); bridge(); var said = ""
            val goes = org.oceanlive.nova.ui.stockHeadPress(head, r) { said = it }
            if (goes) { val end = System.nanoTime() + 5_000_000_000; while (sets.isEmpty() && System.nanoTime() < end) Thread.sleep(5) } else Thread.sleep(50)
            return sets.toList() to said
        }
        assertEquals(emptyList<String>() to "Climate: not read yet", tap(StockClimate.Readings(fan = 3, ac = true)))
        val on = listOf("SETI 557843898 1"); val off = listOf("SETI 557843898 2")
        assertEquals("on, and the switch says so", off, tap(StockClimate.Readings(power = true, fan = 3)).first)
        assertEquals("the fan blows, whatever the switch says", off, tap(StockClimate.Readings(power = false, fan = 3)).first)
        assertEquals(on, tap(StockClimate.Readings(power = false, fan = 0)).first); assertEquals("the A/C's reading alone keeps nobody from switching on", on, tap(StockClimate.Readings(power = false, fan = 0, ac = true)).first)
        assertEquals("on without air: off, so that no tap does nothing", off, tap(StockClimate.Readings(power = true, fan = 0)).first)
        assertEquals(true, StockClimate.runs(false, null, true)); assertEquals(false, StockClimate.runs(false, null, null)); assertEquals(null, StockClimate.runs(null, 3, true))
    }

    /** A slow bridge gets fewer looks, not more time. */
    @Test fun theLookingEndsByTheClock() {
        val get = "GETI ${VhalProps.byName.getValue(StockControl.POWER.status).id}"; var looks = 0
        bridge(follows = false) { l -> if (l == get) { looks++; Thread.sleep(120); "OK 1" } else "OK" }
        StockClimate.followMostMs = 300
        try { assertEquals(StockClimate.NOT_FOLLOWED, (press { StockClimate.power(false, it) } as VhalBridge.Result.Err).message) } finally { StockClimate.followMostMs = 6_000 }
        assertTrue("$looks", looks in 1..4)
    }

    /** Pressed again before the car followed the first: only the second one is looked at, and the first says nothing. */
    @Test fun aSecondPressTakesTheFirstOnesPlace() {
        bridge(follows = false) { l -> if (l == "GETI ${id("DSMC_REARLESEATHEATGSTS")}") "OK 1" else "OK" }; StockClimate.followMs = 60
        val first = java.util.Collections.synchronizedList(mutableListOf<VhalBridge.Result>())
        StockClimate.rearSeat(true, 1) { first += it }
        assertTrue(press { StockClimate.rearSeat(true, 3, it) }.isOk); Thread.sleep(700)
        assertEquals(emptyList<VhalBridge.Result>(), first.toList())
    }

    /** A fan that runs, or an A/C that is on, says more than a switch nobody has compared: the vents of a climate that is on are never hidden. */
    @Test fun offIsOnlyOffWhenNothingRuns() {
        assertTrue(StockClimate.off(false, 0, false)); assertTrue(StockClimate.off(false, null, null))
        for ((p, f, ac) in listOf(Triple(false, 3, false), Triple(false, 0, true), Triple(true, 0, false), Triple(null, 0, null))) assertFalse("$p $f $ac", StockClimate.off(p, f, ac))
    }
}
