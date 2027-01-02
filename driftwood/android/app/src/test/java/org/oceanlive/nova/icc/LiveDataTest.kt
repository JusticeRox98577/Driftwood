package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.CarKeys
import org.oceanlive.nova.icc.LiveCatalog.Group
import org.oceanlive.nova.ui.LiveText

class LiveDataTest {
    private fun r(prop: String) = LiveCatalog.byProp.getValue(prop)
    private fun fmt(prop: String, raw: String?) = LiveCatalog.format(r(prop), raw)
    private fun num(prop: String, raw: String?) = LiveCatalog.convert(r(prop), raw).number

    /** The reviewed properties, from the classified list. */
    private val forbidden: List<Pair<String, Int>> by lazy {
        javaClass.classLoader!!.getResource("vhal_forbidden.csv")!!.readText().lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split(',').let { (n, id) -> n to id.toInt() } }
    }

    // ---- the catalog: only allowed, readable properties ----

    @Test fun everyReadingIsAnAllowedReadableProperty() {
        val forbiddenNames = forbidden.map { it.first }.toSet()
        val forbiddenIds = forbidden.map { it.second }.toSet()
        for (reading in LiveCatalog.ALL) {
            val p = VhalProps.byName[reading.prop]
            assertTrue("${reading.prop} not in VhalProps", p != null)
            assertTrue("${reading.prop} not readable", VhalBridge.readable(p!!))
            assertTrue("${reading.prop} has no read command", VhalBridge.readCommand(p, 0) != null)
            assertFalse("${reading.prop} is forbidden", reading.prop in forbiddenNames || p.id in forbiddenIds)
        }
        assertEquals("no reading twice", LiveCatalog.ALL.size, LiveCatalog.ALL.map { it.prop }.toSet().size)
    }

    @Test fun nothingAboutDrivingOrUpdates() {
        val words = listOf("BRAKE", "BRK", "STEER", "EPS", "ADAS", "ACC_", "MCU", "TORQ", "GEAR", "CRASH", "AIRBAG", "OTA", "SPEED", "VSP")
        // "STEERWHL" is the heated steering wheel (comfort), the only exception
        for (reading in LiveCatalog.ALL) {
            val n = reading.prop.replace("HEATEDSTEERWHLST", "")
            assertTrue("${reading.prop} looks like a driving property", words.none { it in n })
        }
    }

    @Test fun screensNamesAreInTheCatalog() {
        val names = listOf(LiveCatalog.SOC_USABLE, LiveCatalog.SOC_SHOWN, LiveCatalog.CAPACITY, LiveCatalog.PACK_V, LiveCatalog.PACK_A,
            LiveCatalog.PACK_KW, LiveCatalog.PACK_TEMP, LiveCatalog.V12_SOC, LiveCatalog.V12_VOLTS, LiveCatalog.V12_AMP,
            LiveCatalog.CHARGE_STATE, LiveCatalog.CHARGE_KW, LiveCatalog.CHARGE_LIMIT, LiveCatalog.TIME_TO_LIMIT, LiveCatalog.TIME_TO_FULL,
            LiveCatalog.CHARGE_ADDED, LiveCatalog.RANGE_ADDED, LiveCatalog.CABLE, LiveCatalog.RANGE, LiveCatalog.RANGE_VALID,
            LiveCatalog.TRIP_KM, LiveCatalog.TRIP_KWH, LiveCatalog.TRIP_AVG, LiveCatalog.OUTSIDE, LiveCatalog.OUTSIDE_VALID,
            LiveCatalog.DRIVER_SET, LiveCatalog.PASSENGER_SET, LiveCatalog.FAN, LiveCatalog.PARTICLES, LiveCatalog.PARTICLES_VALID,
            LiveCatalog.CLOCK_HR, LiveCatalog.CLOCK_MIN, LiveCatalog.DATE_DAY, LiveCatalog.DATE_MTH, LiveCatalog.DATE_YR) +
            LiveCatalog.WINDOWS + LiveCatalog.DOORS + LiveCatalog.CLIMATE_STATUS.values
        for (n in names) assertTrue(n, n in LiveCatalog.byProp)
        // every climate control has its state reading
        assertEquals(ClimateControl.Control.entries.toSet(), LiveCatalog.CLIMATE_STATUS.keys)
    }

    @Test fun everyGroupHasListedReadings() {
        for (g in Group.entries) assertTrue(g.name, LiveCatalog.inGroup(g).isNotEmpty())
        assertFalse(LiveCatalog.inGroup(Group.ENERGY).any { it.prop == LiveCatalog.RANGE_VALID })
    }

    @Test fun confidence() {
        assertEquals(LiveCatalog.Confidence.FISKER, r(LiveCatalog.SOC_USABLE).confidence)   // not in vhal-confirmed.md yet
        assertFalse(r(LiveCatalog.SOC_USABLE).unconfirmed)
        // only what docs/vhal-confirmed.md records is CONFIRMED
        assertEquals(setOf(LiveCatalog.PACK_KW, "FISKER_BUS1_BCM_CENLOCKSWTSTS") + OpenParts.Part.entries.map { it.prop },
            LiveCatalog.ALL.filter { it.confidence == LiveCatalog.Confidence.CONFIRMED }.map { it.prop }.toSet())
        // conversions not yet observed on the car are unconfirmed
        for (p in listOf(LiveCatalog.DRIVER_SET, LiveCatalog.PASSENGER_SET, "FISKER_BUS1_DSMC_DRVRSEATHEATGSTS",
                "FISKER_BUS1_PSM_PASSSEATHEATGSTS", "FISKER_BUS1_TBOX_CONN_TYP", LiveCatalog.TIME_TO_LIMIT)) assertTrue(p, r(p).unconfirmed)
        assertTrue(r(LiveCatalog.PACK_V).unconfirmed)
    }

    // ---- conversions ----

    @Test fun numbersWithUnits() {
        assertEquals("31%", fmt(LiveCatalog.SOC_USABLE, "31"))
        assertEquals(31.0, num(LiveCatalog.SOC_USABLE, "31")!!, 0.0)
        assertEquals("398 V", fmt(LiveCatalog.PACK_V, "398.2"))
        assertEquals("12.4 V", fmt(LiveCatalog.V12_VOLTS, "12.43"))
        assertEquals("-12.5 kW", fmt(LiveCatalog.PACK_KW, "-12500"))
        assertEquals("4°C", fmt(LiveCatalog.OUTSIDE, "4.2"))
        assertEquals("1.5 kWh/100 km", LiveCatalog.withUnit("1.5", "kWh/100 km"))
    }

    @Test fun truncatedSoc() {
        // the car truncates its displayed charge (71.9 shows as 71)
        assertEquals("71%", fmt(LiveCatalog.SOC_SHOWN, "71.9"))
        assertEquals(71.0, num(LiveCatalog.SOC_SHOWN, "71.9")!!, 0.0)
    }

    @Test fun invalidAndSentinels() {
        val d = LiveCatalog.DASH
        assertEquals(d, fmt(LiveCatalog.SOC_USABLE, "101"))
        assertEquals(d, fmt(LiveCatalog.SOC_USABLE, "-1"))
        assertEquals(d, fmt(LiveCatalog.CAPACITY, "0"))
        assertEquals(d, fmt(LiveCatalog.PACK_V, "0"))
        assertEquals(d, fmt(LiveCatalog.PACK_V, "1200"))
        assertEquals(d, fmt(LiveCatalog.PACK_A, "-2500"))
        assertEquals(d, fmt(LiveCatalog.PACK_TEMP, "255"))
        assertEquals(d, fmt(LiveCatalog.V12_VOLTS, "25"))
        assertEquals(d, fmt(LiveCatalog.RANGE, "6553.5"))
        assertEquals(d, fmt(LiveCatalog.RANGE_ADDED, "65535"))
        assertEquals(d, fmt("FISKER_BUS2_VCU_VEHCHRGDCHGMOD", "7"))
        assertEquals("mode 6", fmt(LiveCatalog.CHARGE_MODE, "6"))
        assertEquals(d, fmt(LiveCatalog.FAN, "8"))
        assertEquals(d, fmt(LiveCatalog.DRIVER_SET, "0"))
        assertEquals(d, fmt(LiveCatalog.PARTICLES, "65535"))
        // unreadable, missing, not a number
        assertEquals(d, fmt(LiveCatalog.SOC_USABLE, null))
        assertEquals(d, fmt(LiveCatalog.SOC_USABLE, ""))
        assertEquals(d, fmt(LiveCatalog.SOC_USABLE, "abc"))
        assertEquals(d, fmt(LiveCatalog.SOC_USABLE, "NaN"))
        assertNull(num(LiveCatalog.SOC_USABLE, "101"))
    }

    @Test fun setTemperaturesOutsideTheRangeAreNotShown() {
        assertEquals("21.5°C", fmt(LiveCatalog.DRIVER_SET, "21.5"))
        assertEquals("17.5°C", fmt(LiveCatalog.DRIVER_SET, "17.5"))
        // no clamp: a LO / HI code isn't turned into 17.5 / 32.5
        assertEquals(LiveCatalog.DASH, fmt(LiveCatalog.DRIVER_SET, "16"))
        assertEquals(LiveCatalog.DASH, fmt(LiveCatalog.PASSENGER_SET, "40"))
    }

    @Test fun fan() {
        assertEquals("Off", fmt(LiveCatalog.FAN, "0"))
        assertEquals("3 of 7", fmt(LiveCatalog.FAN, "3"))
        assertEquals(3.0, num(LiveCatalog.FAN, "3")!!, 0.0)
    }

    @Test fun onOff() {
        assertEquals("On", fmt("FISKER_BUS1_ECC_ACSTS", "1"))
        assertEquals("Off", fmt("FISKER_BUS1_ECC_ACSTS", "0"))
        assertEquals("Off", fmt("FISKER_BUS1_ECC_ACSTS", "2"))      // only 1 is on
        assertEquals("Recirculating", fmt("FISKER_BUS1_ECC_CIRCSTS", "0"))
        assertEquals("Fresh air", fmt("FISKER_BUS1_ECC_CIRCSTS", "1"))
        // non-zero flags
        // 2 = fully connected; 1 and 0 = not plugged in (another owner's CAN captures)
        assertEquals("Plugged in", fmt(LiveCatalog.CABLE, "2"))
        assertEquals("Not plugged in", fmt(LiveCatalog.CABLE, "1"))
        assertEquals("Not plugged in", fmt(LiveCatalog.CABLE, "0"))
        assertEquals("V2V adapter", fmt(LiveCatalog.CABLE, "3"))     // adapters: not a charging cable
        assertEquals("V2L adapter", fmt(LiveCatalog.CABLE, "4"))
        assertEquals("code 5", fmt(LiveCatalog.CABLE, "5"))
        assertEquals(1.0, num(LiveCatalog.OUTSIDE_VALID, "2")!!, 0.0)
    }

    @Test fun mappedCodes() {
        assertEquals("Face and feet", fmt("FISKER_BUS1_ECC_DRVRAIROUTLMOD", "2"))
        assertEquals(LiveCatalog.DASH, fmt("FISKER_BUS1_ECC_DRVRAIROUTLMOD", "6"))
        // unknown codes are shown as their number until they're matched on the car
        assertEquals("code 9", fmt(LiveCatalog.CHARGE_STATE, "9"))
        assertEquals(3.0, num(LiveCatalog.CHARGE_STATE, "3")!!, 0.0)
        assertEquals(LiveCatalog.DASH, fmt(LiveCatalog.CHARGE_STATE, "3.5"))
        // doors
        assertEquals("Closed", fmt("FISKER_BUS1_BCM_DRFRNTDOORSTS", "0"))
        assertEquals("Open", fmt("FISKER_BUS1_BCM_DRFRNTDOORSTS", "1"))
        assertEquals("code 2", fmt("FISKER_BUS1_BCM_DRFRNTDOORSTS", "2"))
        // signal: other codes are "No signal"
        assertEquals("Full", fmt("FISKER_BUS1_TBOX_4GSIGIND", "3"))
        assertEquals("No signal", fmt("FISKER_BUS1_TBOX_4GSIGIND", "0"))
        assertEquals(0.0, num("FISKER_BUS1_TBOX_4GSIGIND", "9")!!, 0.0)
        assertEquals("5G", fmt("FISKER_BUS1_TBOX_CONN_TYP", "6"))
        assertEquals("None", fmt("FISKER_BUS1_TBOX_CONN_TYP", "4"))
    }

    @Test fun seatHeatIsReversed() {
        val p = "FISKER_BUS1_DSMC_DRVRSEATHEATGSTS"
        assertEquals("Off", fmt(p, "4")); assertEquals(0.0, num(p, "4")!!, 0.0)
        assertEquals("Level 1", fmt(p, "3")); assertEquals(1.0, num(p, "3")!!, 0.0)
        assertEquals("Level 3", fmt(p, "1")); assertEquals(3.0, num(p, "1")!!, 0.0)
        assertEquals(LiveCatalog.DASH, fmt(p, "0"))
        assertEquals(LiveCatalog.DASH, fmt(p, "5"))
        assertEquals("Off", fmt("FISKER_BUS1_BCM_HEATEDSTEERWHLST", "0"))
        assertEquals(LiveCatalog.DASH, fmt("FISKER_BUS1_BCM_HEATEDSTEERWHLST", "2"))
    }

    @Test fun doorWindows() {
        val p = "FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO"      // 0 = up, 96.5 = fully down
        assertEquals("Closed", fmt(p, "0"))
        assertEquals("Fully open", fmt(p, "96.5"))
        assertEquals("50% open", fmt(p, "48.25"))
        assertEquals(50.0, num(p, "48.25")!!, 0.01)
        assertEquals("Fully open", fmt(p, "99"))                // just past full: still fully open
        assertEquals(LiveCatalog.DASH, fmt(p, "-1"))
        assertEquals(LiveCatalog.DASH, fmt(p, "101"))
    }

    /** As the big windows, on the scale the car has shown; its own number until then. */
    @Test fun smallWindowsSayHowFarTheyAreOpen() {
        val doggy = "FISKER_BUS2_BCM_AP_TL_RIREWINPOSNINFO"; val tailgate = "FISKER_BUS2_BCM_AP_RW_WINPOSNINFO"
        val was = LiveCatalog.glassScale
        try {
            LiveCatalog.glassScale = { null }; assertEquals("92.5", fmt(doggy, "92.5"))
            LiveCatalog.glassScale = { OpenParts.Scale.ZERO }
            assertEquals("Closed", fmt(doggy, "0.0")); assertEquals("50% open", fmt(doggy, "46.5")); assertEquals("Fully open", fmt(doggy, "92.5"))
            assertEquals("Closed", fmt(tailgate, "0.0")); assertEquals("48% open", fmt(tailgate, "47.0")); assertEquals("Fully open", fmt(tailgate, "98.0"))
            LiveCatalog.glassScale = { OpenParts.Scale.HIGH }
            assertEquals("Closed", fmt(doggy, "127.5")); assertEquals("Fully open", fmt(doggy, "0"))
        } finally { LiveCatalog.glassScale = was }
        // the lock as it was seen to say it; and the statuses are only for the scale, no rows of their own
        assertEquals("Locked", fmt("FISKER_BUS1_BCM_CENLOCKSWTSTS", "0")); assertEquals("Unlocked", fmt("FISKER_BUS1_BCM_CENLOCKSWTSTS", "1"))
        assertFalse(LiveCatalog.inGroup(Group.BODY).any { "status" in it.label })
    }

    @Test fun theDoorsInAFewWords() {
        fun words(vararg v: Pair<String, String>) = org.oceanlive.nova.ui.CarDoors.words(mapOf(*v)::get)
        val doors = OpenParts.Part.entries.filter { it.kind == OpenParts.Kind.DOOR }.map { it.prop }; val lock = org.oceanlive.nova.ui.CarDoors.LOCK
        assertEquals("Closed · Locked", words(*doors.map { it to "0" }.toTypedArray(), lock to "0")); assertEquals("Driver door open · Unlocked", words(OpenParts.Part.DRIVER_DOOR.prop to "1", lock to "1"))
        assertEquals("Locked", words(lock to "0", doors[0] to "0")); assertNull(words())
    }

    @Test fun minutes() {
        assertEquals("1 h 25 min", fmt(LiveCatalog.TIME_TO_LIMIT, "85"))
        assertEquals("40 min", fmt(LiveCatalog.TIME_TO_LIMIT, "40"))
        assertEquals("0 min", fmt(LiveCatalog.TIME_TO_FULL, "0"))
        assertEquals(LiveCatalog.DASH, fmt(LiveCatalog.TIME_TO_LIMIT, "65535"))
        assertEquals(LiveCatalog.DASH, fmt(LiveCatalog.TIME_TO_FULL, "1023"))
    }

    // ---- what depends on more than one reading ----

    private fun v(prop: String, raw: String, at: Long = 0) =
        LiveCatalog.convert(r(prop), raw).let { LiveCarData.Value(raw, it.number, it.text, at) }

    private fun map(vararg pairs: Pair<String, String>) = pairs.associate { (p, raw) -> p to v(p, raw) }

    @Test fun rangeOnlyWhenValid() {
        val ok = LiveCatalog.resolve(map(LiveCatalog.RANGE to "312", LiveCatalog.RANGE_VALID to "1"))
        assertEquals("312 km", ok.getValue(LiveCatalog.RANGE).text)
        val bad = LiveCatalog.resolve(map(LiveCatalog.RANGE to "312", LiveCatalog.RANGE_VALID to "0"))
        assertEquals(LiveCatalog.DASH, bad.getValue(LiveCatalog.RANGE).text)
        assertNull(bad.getValue(LiveCatalog.RANGE).number)
        val unknown = LiveCatalog.resolve(map(LiveCatalog.RANGE to "312"))
        assertNull(unknown.getValue(LiveCatalog.RANGE).number)
    }

    @Test fun outsideAndParticlesOnlyWhenValid() {
        assertEquals("-3°C", LiveCatalog.resolve(map(LiveCatalog.OUTSIDE to "-3", LiveCatalog.OUTSIDE_VALID to "1")).getValue(LiveCatalog.OUTSIDE).text)
        assertNull(LiveCatalog.resolve(map(LiveCatalog.OUTSIDE to "-3", LiveCatalog.OUTSIDE_VALID to "0")).getValue(LiveCatalog.OUTSIDE).number)
        assertNull(LiveCatalog.resolve(map(LiveCatalog.PARTICLES to "12", LiveCatalog.PARTICLES_VALID to "0")).getValue(LiveCatalog.PARTICLES).number)
        assertEquals("12 µg/m³", LiveCatalog.resolve(map(LiveCatalog.PARTICLES to "12", LiveCatalog.PARTICLES_VALID to "1")).getValue(LiveCatalog.PARTICLES).text)
    }

    @Test fun clockAndDate() {
        val m = LiveCatalog.resolve(map(LiveCatalog.CLOCK_HR to "9", LiveCatalog.CLOCK_MIN to "5",
            LiveCatalog.DATE_DAY to "16", LiveCatalog.DATE_MTH to "12", LiveCatalog.DATE_YR to "26"))
        assertEquals("09:05", m.getValue(LiveCatalog.CLOCK_HR).text)
        assertEquals("16 Dec 2026", m.getValue(LiveCatalog.DATE_DAY).text)
        assertEquals(LiveCatalog.DASH, LiveCatalog.resolve(map(LiveCatalog.CLOCK_HR to "9")).getValue(LiveCatalog.CLOCK_HR).text)
        // a year that doesn't look like one is left out
        assertEquals("1 Jan", LiveCatalog.resolve(map(LiveCatalog.DATE_DAY to "1", LiveCatalog.DATE_MTH to "1", LiveCatalog.DATE_YR to "300"))
            .getValue(LiveCatalog.DATE_DAY).text)
        assertEquals(LiveCatalog.DASH, LiveCatalog.resolve(map(LiveCatalog.CLOCK_HR to "24", LiveCatalog.CLOCK_MIN to "0"))
            .getValue(LiveCatalog.CLOCK_HR).text)
    }

    @Test fun tripAverageFromEnergyAndDistance() {
        val m = LiveCatalog.resolve(map(LiveCatalog.TRIP_AVG to "180", LiveCatalog.TRIP_KM to "50", LiveCatalog.TRIP_KWH to "9"))
        assertEquals("18.0 kWh/100 km", m.getValue(LiveCatalog.TRIP_AVG).text)
        val short = LiveCatalog.resolve(map(LiveCatalog.TRIP_AVG to "180", LiveCatalog.TRIP_KM to "0.4", LiveCatalog.TRIP_KWH to "0.1"))
        assertEquals(LiveCatalog.DASH, short.getValue(LiveCatalog.TRIP_AVG).text)
    }

    @Test fun overlayPrefersTheCarsValues() {
        val hub = mapOf(CarKeys.SOC to 70.0, CarKeys.RANGE_KM to 250.0, CarKeys.RANGE_ESTIMATED to 1.0, CarKeys.OUTSIDE_C to 10.0, CarKeys.LOCKED to 1.0)
        assertEquals(hub, LiveCatalog.overlay(hub, emptyMap()))
        val live = LiveCatalog.resolve(map(LiveCatalog.SOC_SHOWN to "31", LiveCatalog.SOC_USABLE to "28", LiveCatalog.RANGE to "120",
            LiveCatalog.RANGE_VALID to "1", LiveCatalog.OUTSIDE to "4", LiveCatalog.OUTSIDE_VALID to "1"))
        val o = LiveCatalog.overlay(hub, live)
        assertEquals(31.0, o.getValue(CarKeys.SOC), 0.0)          // the % the car's own screen shows, like the head unit's
        assertEquals(120.0, o.getValue(CarKeys.RANGE_KM), 0.0)
        assertFalse(CarKeys.RANGE_ESTIMATED in o)
        assertEquals(4.0, o.getValue(CarKeys.OUTSIDE_C), 0.0)
        assertEquals(1.0, o.getValue(CarKeys.LOCKED), 0.0)
        // invalid live values leave the hub's in place
        val invalid = LiveCatalog.resolve(map(LiveCatalog.SOC_SHOWN to "120", LiveCatalog.SOC_USABLE to "120", LiveCatalog.RANGE to "120",
            LiveCatalog.RANGE_VALID to "0"))
        val o2 = LiveCatalog.overlay(hub, invalid)
        assertEquals(70.0, o2.getValue(CarKeys.SOC), 0.0)
        assertEquals(250.0, o2.getValue(CarKeys.RANGE_KM), 0.0)
        // the usable charge when the displayed one isn't there
        assertEquals(55.0, LiveCatalog.overlay(emptyMap(), map(LiveCatalog.SOC_USABLE to "55")).getValue(CarKeys.SOC), 0.0)
    }

    @Test fun screenTexts() {
        val live = LiveCatalog.resolve(map(LiveCatalog.OUTSIDE to "4", LiveCatalog.OUTSIDE_VALID to "1", LiveCatalog.DRIVER_SET to "21.5",
            LiveCatalog.V12_VOLTS to "12.6", LiveCatalog.V12_SOC to "85",
            "FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO" to "0", "FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO" to "0"))
        // the set temperatures are unconfirmed: left out of the headline
        assertEquals("Outside 4°C", LiveText.climateLine(live, false))
        assertEquals("Outside 39°F", LiveText.climateLine(live, true))
        assertNull(LiveText.climateLine(emptyMap(), false))
        // the Car page's temperature: the car's own, and no number while it isn't read
        assertEquals("21.5°", LiveText.driverSet(live, false)); assertEquals("71°", LiveText.driverSet(live, true))
        assertEquals("LO", LiveText.driverSet(map(LiveCatalog.DRIVER_SET to "17.5"), false))
        assertEquals("--°", LiveText.driverSet(emptyMap(), true))
        assertEquals("The car reads 12.6 V · 12 V charge 85%", LiveText.v12Line(live))
        assertNull(LiveText.v12Line(emptyMap()))
        assertFalse(LiveText.hasCharging(live))
        assertTrue(LiveText.hasCharging(map(LiveCatalog.CHARGE_KW to "7.2")))
        assertTrue(LiveText.hasCharging(map(LiveCatalog.CABLE to "2")))
        assertFalse(LiveText.hasCharging(map(LiveCatalog.CABLE to "1")))          // 1 is not plugged in
        // the power is signed: out of the battery (driving, or plugged in but stopped) isn't charging
        assertFalse(LiveText.hasCharging(map(LiveCatalog.CHARGE_KW to "-1.5")))
        assertFalse(LiveText.hasCharging(map(LiveCatalog.CHARGE_KW to "-30")))
        // parked and unplugged: the cable, state and limit all have values, but nothing to show
        assertFalse(LiveText.hasCharging(map(LiveCatalog.CABLE to "0", LiveCatalog.CHARGE_STATE to "0", LiveCatalog.CHARGE_LIMIT to "80",
            LiveCatalog.CHARGE_KW to "0")))
        assertEquals(listOf(LiveCatalog.SOC_USABLE), LiveCatalog.present(Group.BATTERY, map(LiveCatalog.SOC_USABLE to "31")).map { it.first.prop })
    }

    // ---- the poller ----

    private class Fake {
        var clock = 1_000L
        var up = true
        val reads = mutableListOf<String>()
        val launched = mutableListOf<Runnable>()
        var reply: (VhalProps.Prop) -> VhalBridge.Result = { p ->
            when (p.name) {
                LiveCatalog.SOC_USABLE -> VhalBridge.Result.Ok("31")
                LiveCatalog.RANGE_VALID -> VhalBridge.Result.Ok("1")
                LiveCatalog.RANGE -> VhalBridge.Result.Ok("120.4")
                else -> VhalBridge.Result.Ok("1")
            }
        }
        var onSleep: () -> Unit = {}
        val engine = LiveCarData.Engine(
            LiveCatalog.ALL,
            read = { p -> reads += p.name; clock += 50; reply(p) },
            available = { up },
            now = { clock },
            launch = { launched += it },
            sleep = { clock += it; onSleep() },
        )
    }

    @Test fun firstTickReadsEverythingThenOnlyWhatIsDue() {
        val f = Fake()
        f.engine.pollOnce()
        assertEquals(LiveCatalog.ALL.size, f.reads.size)
        assertEquals(LiveCatalog.ALL.map { it.prop }.toSet(), f.reads.toSet())
        val v = f.engine.values.value
        assertEquals("31%", v.getValue(LiveCatalog.SOC_USABLE).text)
        assertEquals("120 km", v.getValue(LiveCatalog.RANGE).text)       // resolved: valid flag 1
        f.reads.clear()
        f.engine.pollOnce()
        // the second tick: the fast ones and a share of the others, well under the bridge's ~20 a second
        assertTrue(f.reads.containsAll(LiveCatalog.ALL.filter { it.every == LiveCatalog.FAST }.map { it.prop }))
        assertTrue("${f.reads.size} reads", f.reads.size < LiveCatalog.ALL.size / 2)
        // over a minute every reading has been read again at least once, at under 20 a second on average
        f.reads.clear()
        repeat(30) { f.engine.pollOnce() }
        assertEquals(LiveCatalog.ALL.map { it.prop }.toSet(), f.reads.toSet())
        assertTrue("${f.reads.size} reads a minute", f.reads.size / 60.0 < 15)
    }

    @Test fun failedReadKeepsTheLastValueUntilStale() {
        val f = Fake()
        f.engine.pollOnce()
        f.reply = { VhalBridge.Result.Err("no response") }
        f.engine.pollOnce()
        assertEquals("31%", f.engine.values.value.getValue(LiveCatalog.SOC_USABLE).text)
        f.clock += 10 * 60_000L
        f.engine.pollOnce()
        assertTrue(f.engine.values.value.isEmpty())
    }

    @Test fun nothingWithoutTheBridge() {
        val f = Fake()
        f.up = false
        f.engine.pollOnce()
        assertTrue(f.reads.isEmpty())
        assertTrue(f.engine.values.value.isEmpty())
        // the bridge goes away: nothing is read, the values stay a while, then are cleared (screens fall back)
        f.up = true; f.engine.pollOnce(); assertTrue(f.engine.values.value.isNotEmpty())
        f.reads.clear(); f.up = false; f.engine.pollOnce()
        assertTrue(f.reads.isEmpty())
        assertTrue(f.engine.values.value.isNotEmpty())
        f.clock += LiveCarData.ABSENT_MS
        f.engine.pollOnce()
        assertTrue(f.reads.isEmpty())
        assertTrue(f.engine.values.value.isEmpty())
    }

    @Test fun oneFailedSocketDoesNotBlankTheValues() {
        val f = Fake()
        f.engine.pollOnce()
        val before = f.engine.values.value
        // a socket error partway through a tick marks the bridge gone (VhalBridge.send -> probe.down) for 30 s
        f.reads.clear()
        var n = 0
        f.reply = { p -> if (++n == 2) { f.up = false; VhalBridge.Result.Err("not available") } else VhalBridge.Result.Ok("1") }
        f.engine.pollOnce()
        assertEquals(2, f.reads.size)                              // the rest of the tick waits
        assertEquals(before.keys, f.engine.values.value.keys)
        assertEquals("31%", f.engine.values.value.getValue(LiveCatalog.SOC_USABLE).text)
        // the 30 s the probe counts it gone: every tick finds no bridge, the values stay
        repeat(15) { f.clock += LiveCarData.TICK_MS; f.engine.pollOnce() }
        assertEquals(before.keys, f.engine.values.value.keys)
        assertEquals("31%", f.engine.values.value.getValue(LiveCatalog.SOC_USABLE).text)
        // back: everything is read once again
        f.up = true; f.reads.clear(); f.reply = { VhalBridge.Result.Ok("42") }
        f.engine.pollOnce()
        assertEquals(LiveCatalog.ALL.map { it.prop }.toSet(), f.reads.toSet())
        assertEquals("42%", f.engine.values.value.getValue(LiveCatalog.SOC_USABLE).text)
    }

    @Test fun anInterruptedLoopCanStartAgain() {
        val f = Fake()
        val h = f.engine.subscribe()
        f.onSleep = { throw InterruptedException() }
        try { f.engine.loop() } catch (_: InterruptedException) {}
        assertFalse(f.engine.isRunning)
        f.launched.clear()
        f.onSleep = {}
        val again = f.engine.subscribe()
        assertEquals(1, f.launched.size)
        h.close(); again.close()
    }

    @Test fun anOldLoopNeverStopsANewerOne() {
        val f = Fake()
        val h = f.engine.subscribe()
        f.onSleep = { throw InterruptedException() }
        runCatching { f.engine.loop(1) }
        assertFalse(f.engine.isRunning)
        f.onSleep = {}
        val again = f.engine.subscribe()                           // the second loop
        f.reads.clear()
        f.engine.loop(1)                                           // the first one, late: nothing to do, and the new one still counts as running
        assertTrue(f.engine.isRunning)
        assertTrue(f.reads.isEmpty())
        h.close(); again.close()
        f.engine.loop(2)
        assertFalse(f.engine.isRunning)
    }

    /** On a DC charger the cable reading can stay at "not plugged in" while the car's connection lamp is on. */
    @Test fun theChargeCableAlsoCountsByTheConnectionLamp() {
        fun cable(code: String, lamp: String?): String? {
            val f = Fake()
            f.reply = { p ->
                when (p.name) {
                    LiveCatalog.CABLE -> VhalBridge.Result.Ok(code)
                    ChargeStartStop.CONNECT_LAMP -> lamp?.let { VhalBridge.Result.Ok(it) } ?: VhalBridge.Result.Err("x")
                    else -> VhalBridge.Result.Ok("1")
                }
            }
            f.engine.pollOnce()
            return f.engine.values.value[LiveCatalog.CABLE]?.text
        }
        assertEquals("Plugged in", cable("1", "1"))
        assertEquals("Plugged in", cable("0", "2"))
        assertEquals("Plugged in", cable("2", "0"))
        assertEquals("Not plugged in", cable("1", "0"))
        assertEquals("Not plugged in", cable("1", null))
        assertEquals("V2L adapter", cable("4", "1"))
    }

    @Test fun startsWithTheFirstSubscriberOnly() {
        val f = Fake()
        assertFalse(f.engine.isRunning)
        val a = f.engine.subscribe()
        val b = f.engine.subscribe()
        assertEquals(1, f.launched.size)
        assertTrue(f.engine.isRunning)
        assertEquals(2, f.engine.subscriberCount)
        a.close(); a.close()                                       // closing twice counts once
        assertEquals(1, f.engine.subscriberCount)
        b.close()
        assertEquals(0, f.engine.subscriberCount)
    }

    @Test fun loopPollsEveryTickAndStopsAfterTheGrace() {
        val f = Fake()
        val h = f.engine.subscribe()
        var sleeps = 0
        val t0 = f.clock
        f.onSleep = { sleeps++; if (sleeps == 5) h.close() }
        f.engine.loop()                                            // returns once nobody watches and the grace is over
        assertFalse(f.engine.isRunning)
        // 5 ticks while watched, then about GRACE_MS / TICK_MS more
        val ticks = sleeps
        assertTrue("$ticks ticks", ticks in 5 + 4..5 + 6)
        assertTrue(f.clock - t0 >= LiveCarData.GRACE_MS)
        // a new subscriber starts it again
        f.launched.clear()
        val again = f.engine.subscribe()
        assertEquals(1, f.launched.size)
        again.close()
    }

    @Test fun eachTickTakesTwoSeconds() {
        val f = Fake()
        val h = f.engine.subscribe()
        val starts = mutableListOf<Long>()
        var n = 0
        f.onSleep = { starts += f.clock; if (++n == 4) h.close() }
        f.engine.loop()
        // the poll's own time counts toward the tick: ticks start TICK_MS apart (the first, reading everything, runs longer)
        for (i in 1 until 4) assertEquals(LiveCarData.TICK_MS, starts[i] - starts[i - 1])
    }

    @Test fun resubscribingBeforeTheGraceKeepsTheSameLoop() {
        val f = Fake()
        val h = f.engine.subscribe()
        var n = 0
        var second: AutoCloseable? = null
        f.onSleep = {
            n++
            if (n == 2) h.close()
            if (n == 3) second = f.engine.subscribe()             // another screen before the grace ran out
            if (n == 12) second!!.close()
        }
        f.engine.loop()
        assertEquals(1, f.launched.size)                          // never a second thread
        assertTrue("$n ticks", n >= 12)
    }

    @Test fun startDropsStaleValues() {
        val f = Fake()
        f.engine.pollOnce()
        assertTrue(f.engine.values.value.isNotEmpty())
        f.clock += 60 * 60_000L
        f.engine.subscribe().close()
        assertTrue(f.engine.values.value.isEmpty())
    }

    @Test fun ageOfAValue() {
        val v = LiveCarData.Value("1", 1.0, "On", 1_000)
        assertEquals(500, v.ageMs(1_500))
    }

    @Test fun aTickThatOnlyRereadsTheSameValuesPublishesNothingNew() {
        val f = Fake()
        f.engine.pollOnce()
        val first = f.engine.values.value
        // the same answers again (only the read times move on): the screens keep the same map, nothing recomposes
        repeat(3) { f.engine.pollOnce() }
        assertTrue(first === f.engine.values.value)
        // a real change is published at once
        f.reply = { p -> if (p.name == LiveCatalog.SOC_USABLE) VhalBridge.Result.Ok("30") else VhalBridge.Result.Ok(if (p.name == LiveCatalog.RANGE) "120.4" else "1") }
        repeat(LiveCatalog.SLOW.toInt() + 1) { f.engine.pollOnce() }
        assertEquals("30%", f.engine.values.value.getValue(LiveCatalog.SOC_USABLE).text)
    }

    @Test fun sameReadingsIgnoresOnlyTheReadTime() {
        val a = mapOf("x" to LiveCarData.Value("1", 1.0, "1 km", at = 10))
        assertTrue(LiveCarData.sameReadings(a, mapOf("x" to LiveCarData.Value("1", 1.0, "1 km", at = 99))))
        assertFalse(LiveCarData.sameReadings(a, mapOf("x" to LiveCarData.Value("2", 2.0, "2 km", at = 10))))
        assertFalse(LiveCarData.sameReadings(a, mapOf("x" to LiveCarData.Value("1", 1.0, "1.0 km", at = 10))))
        assertFalse(LiveCarData.sameReadings(a, mapOf("y" to LiveCarData.Value("1", 1.0, "1 km", at = 10))))
        assertFalse(LiveCarData.sameReadings(a, emptyMap()))
        assertTrue(LiveCarData.sameReadings(emptyMap(), emptyMap()))
    }

    /** The charging codes by name, marked as a guess until they were compared with a car at the cable (in the owner's they are being compared). */
    @Test fun chargingCodesHaveNamesAndAreMarked() {
        assertFalse(ChargeCodes.CONFIRMED)
        fun state(raw: String) = LiveCatalog.format(r(LiveCatalog.CHARGE_STATE), raw)
        fun mode(raw: String) = LiveCatalog.format(r(LiveCatalog.CHARGE_MODE), raw)
        assertEquals(listOf("Not charging", "Plugged in, not charging", "Charging (AC)", "Charging (DC)", "Finished", "Error", "code 6"), (0..6).map { state("$it") })
        assertEquals(listOf("mode 0", "In (DC)", "Out of the charge port", "To another car", "In (AC)", "Trunk outlet", "mode 6"), (0..6).map { mode("$it") })
        assertEquals(LiveCatalog.DASH, mode("7"))
        for (n in listOf(LiveCatalog.CHARGE_STATE, LiveCatalog.CHARGE_MODE)) assertEquals(n, !org.oceanlive.nova.OwnerPreview.untriedCommands, LiveCatalog.marked(r(n)))
        assertTrue(LiveCatalog.ALL.filter { it.unconfirmed }.all { LiveCatalog.marked(it) }); assertFalse(LiveCatalog.marked(r(LiveCatalog.CHARGE_LIMIT)))
    }

    @Test fun theTwoChargeCounters() {
        val asked = mutableListOf<String>()
        fun counts(a: VhalBridge.Result, b: VhalBridge.Result) = ChargeCodes.counts { ps -> asked += ps.map { it.name }; listOf(a, b) }
        fun ok(v: String) = VhalBridge.Result.Ok(v)
        assertEquals(412 to 87, counts(ok("412"), ok("87")))
        assertEquals(listOf(ChargeCodes.SLOW_COUNT, ChargeCodes.FAST_COUNT), asked)
        for (n in asked) assertTrue(n, VhalProps.byName[n]?.let { VhalBridge.readable(it) && it.id in VhalProps.READ_ONLY_IDS } == true)
        assertEquals(null, counts(ok("412"), VhalBridge.Result.Err("not available"))); assertEquals(null, counts(ok("-1"), ok("87")))
    }

    /** For the reader in the background: a reading with its real time, only while a screen keeps the polling going. */
    @Test fun latestHasTheRealTime() {
        val f = Fake()
        f.engine.pollOnce()
        assertNull("nobody watches", f.engine.latest(LiveCatalog.SOC_USABLE))
        val h = f.engine.subscribe()
        f.engine.pollOnce(); val first = f.engine.latest(LiveCatalog.CHARGE_KW)!!.at
        f.clock += 2_000; f.engine.pollOnce()
        assertTrue("read again, though its value is the same", f.engine.latest(LiveCatalog.CHARGE_KW)!!.at > first)
        assertEquals("31", f.engine.latest(LiveCatalog.SOC_USABLE)!!.raw)
        h.close()
    }
}
