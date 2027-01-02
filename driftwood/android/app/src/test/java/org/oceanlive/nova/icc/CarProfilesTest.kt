package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.CarProfileModel.Climate
import org.oceanlive.nova.icc.CarProfileModel.Profile
import org.oceanlive.nova.icc.CarProfileModel.Seat
import org.oceanlive.nova.icc.CarProfileModel.SeatMatch
import org.oceanlive.nova.icc.CarProfilePlanner.Outcome
import org.oceanlive.nova.icc.ClimateControl.Control
import org.oceanlive.nova.link.Gear
import java.io.File

class CarProfilesTest {
    @Test fun isolatedWheelSignalsPreserveLegacySnapshots() {
        val old = """[{"id":"A","name":"Alex","positions":{"REACH":35,"TILT":66}},
            {"id":"B","name":"Sam","positions":{"TILT":82}}]"""
        val profiles = CarProfileModel.decode(old)
        assertEquals("STEERWHLZDIRPOSN", PositionAxis.REACH.signal)
        assertEquals("STEERWHLYDIRPOSN", PositionAxis.TILT.signal)
        assertEquals(mapOf(PositionAxis.TILT to 35, PositionAxis.REACH to 66), DriverPositions.saved(profiles[0]))
        assertEquals(mapOf(PositionAxis.REACH to 82), DriverPositions.saved(profiles[1]))
        val moved = DriverPositions.update(profiles[0], setOf(PositionGroup.WHEEL),
            mapOf(PositionAxis.TILT to 24, PositionAxis.REACH to 62))!!
        val json = CarProfileModel.toJson(moved).getJSONObject("positions")
        assertEquals(24, json.getInt("REACH"))
        assertEquals(62, json.getInt("TILT"))
        assertEquals(moved, CarProfileModel.decode(CarProfileModel.encode(listOf(moved))).single())
    }

    @Test fun allPositionGroupsRoundTripWithoutChangingClimateOrKey() {
        val original = Profile("A", "Alex", 3, true, Climate(fanLevel = 3))
        val readings = DriverPositions.axes.zip(listOf(38, 100, 87, 68, 65, 66, 65, 47, 80)).toMap()
        assertEquals(9, readings.size)
        assertEquals(9, readings.keys.map { it.property }.distinct().size)
        assertTrue(readings.keys.all { it.property in VhalProps.byName })
        val changed = DriverPositions.update(original, PositionGroup.values().toSet(), readings)!!
        val stored = CarProfileModel.decode(CarProfileModel.encode(listOf(changed))).single()
        assertEquals(readings, DriverPositions.saved(stored))
        assertEquals(original, stored.copy(seat = Seat(), mirrorAndWheel = emptyMap()))
        assertEquals(stored, org.oceanlive.nova.ui.ProfileDraft.from(stored).toProfile())
        assertEquals(stored.seat, CarProfileModel.mine(listOf(stored), "A", emptySet(), "Alex", "B",
            CarProfiles.Captured(Climate(), Seat(9, 8, 7), 3)).seat)
    }

    @Test fun partialPositionSamplesCannotReplaceSavedGroup() {
        val p = Profile("A", "Alex", seat = Seat(2, 5, 8))
        val left = mapOf(PositionAxis.LEFT_X to 68, PositionAxis.LEFT_Y to 65)
        assertNull(DriverPositions.update(p, setOf(PositionGroup.LEFT), left - PositionAxis.LEFT_X))
        assertNull(DriverPositions.update(p, emptySet(), left))
        assertNull(DriverPositions.update(p, setOf(PositionGroup.LEFT, PositionGroup.RIGHT), left))
        for (bad in listOf(-1, 101, 255)) {
            assertNull(DriverPositions.update(p, setOf(PositionGroup.LEFT), left + (PositionAxis.LEFT_X to bad)))
            assertTrue(DriverPositions.saved(p.copy(mirrorAndWheel = mapOf(PositionAxis.RIGHT_Y to bad)))
                .keys.none { it == PositionAxis.RIGHT_Y })
        }
        val updated = DriverPositions.update(p, setOf(PositionGroup.LEFT), left)!!
        assertEquals(p.copy(mirrorAndWheel = left), updated)
        assertEquals(mapOf(PositionAxis.TRACK to 2, PositionAxis.HEIGHT to 5, PositionAxis.BACK to 8), DriverPositions.saved(p))
        assertEquals(SeatMatch.UNKNOWN, CarProfileModel.seatMatch(68, null))
    }

    /** A fake car: each toggle's raw status, flipped between [a] and [b] by a press unless [stuck]. */
    private class FakeCar(
        val status: MutableMap<Control, Int?> = mutableMapOf(),
        val stuck: Set<Control> = emptySet(),
        val failWrite: Set<Control> = emptySet(),
        val failReadAfter: Set<Control> = emptySet(),
    ) : CarProfilePlanner.Io {
        val log = ArrayList<String>()
        val pressed = HashMap<Control, Int>()
        override fun readStatus(c: Control): Int? {
            log += "read ${c.name}"
            if (c in failReadAfter && (pressed[c] ?: 0) > 0) return null
            return status[c]
        }
        override fun write(c: Control, value: Int): String? {
            log += "write ${c.name}=$value"
            if (c in failWrite) return "bridge not available"
            pressed[c] = (pressed[c] ?: 0) + 1
            if (c.toggle && c !in stuck) status[c] = status[c]?.let { if (it == 1) 0 else 1 }
            return null
        }
        override fun sleep(ms: Long) { log += "sleep $ms" }
    }

    private fun outcome(r: List<CarProfilePlanner.ItemResult>, c: Control) = r.single { it.control == c }.outcome

    // ---- the planner ----

    @Test fun nullTargetsAreLeftAlone() {
        val car = FakeCar(mutableMapOf(Control.AC to 0, Control.AUTO to 0, Control.RECIRC to 0))
        val r = CarProfilePlanner.run(Climate(), car)
        assertTrue(r.isEmpty())
        assertTrue(car.log.isEmpty())
        // only AC targeted: nothing about AUTO or recirculation is read or sent
        val r2 = CarProfilePlanner.run(Climate(acStatus = 0), car)
        assertEquals(listOf(Control.AC), r2.map { it.control })
        assertEquals(listOf("read AC"), car.log)
    }

    @Test fun equalStatusIsNotPressed() {
        val car = FakeCar(mutableMapOf(Control.AC to 1, Control.AUTO to 0, Control.RECIRC to 1))
        val r = CarProfilePlanner.run(Climate(acStatus = 1, autoStatus = 0, recircStatus = 1), car)
        assertTrue(r.all { it.outcome == Outcome.ALREADY })
        assertTrue(car.log.none { it.startsWith("write") })
    }

    @Test fun differentThenChangedIsDone() {
        val car = FakeCar(mutableMapOf(Control.AC to 0))
        val r = CarProfilePlanner.run(Climate(acStatus = 1), car)
        assertEquals(Outcome.DONE, outcome(r, Control.AC))
        assertEquals(listOf("read AC", "write AC=1", "sleep ${CarProfilePlanner.SETTLE_MS}", "read AC"), car.log)
    }

    @Test fun differentThenUnchangedIsReportedAndNeverPressedAgain() {
        val car = FakeCar(mutableMapOf(Control.RECIRC to 0), stuck = setOf(Control.RECIRC))
        val r = CarProfilePlanner.run(Climate(recircStatus = 1), car)
        val item = r.single()
        assertEquals(Outcome.DIDNT_CHANGE, item.outcome)
        assertEquals(1, car.pressed[Control.RECIRC])
        assertTrue(item.text, item.text.contains("didn't change"))
        // an unknown third value after the press counts as not changed too (raw values are compared, not on/off)
        val odd = object : CarProfilePlanner.Io {
            var n = 0; var writes = 0
            override fun readStatus(c: Control) = if (n++ == 0) 0 else 2
            override fun write(c: Control, value: Int): String? { writes++; return null }
            override fun sleep(ms: Long) {}
        }
        assertEquals(Outcome.DIDNT_CHANGE, CarProfilePlanner.run(Climate(acStatus = 1), odd).single().outcome)
        assertEquals(1, odd.writes)
        // no reading after the press: also "didn't change", still one press
        val gone = FakeCar(mutableMapOf(Control.AC to 0), failReadAfter = setOf(Control.AC))
        assertEquals(Outcome.DIDNT_CHANGE, CarProfilePlanner.run(Climate(acStatus = 1), gone).single().outcome)
        assertEquals(1, gone.pressed[Control.AC])
    }

    @Test fun failedReadSkipsTheToggle() {
        val car = FakeCar(mutableMapOf(Control.AUTO to null, Control.AC to 0))
        val r = CarProfilePlanner.run(Climate(autoStatus = 1, acStatus = 0), car)
        assertEquals(Outcome.SKIPPED_NO_READING, outcome(r, Control.AUTO))
        assertEquals(Outcome.ALREADY, outcome(r, Control.AC))
        assertTrue(car.log.none { it.startsWith("write") })
        assertEquals("AUTO: skipped (no reading)", r.first().text)
    }

    @Test fun failedWriteIsReportedWithoutReReading() {
        val car = FakeCar(mutableMapOf(Control.AC to 0), failWrite = setOf(Control.AC, Control.FAN))
        val r = CarProfilePlanner.run(Climate(acStatus = 1, fanLevel = 3), car)
        assertEquals(Outcome.FAILED, outcome(r, Control.AC))
        assertEquals(Outcome.FAILED, outcome(r, Control.FAN))
        assertEquals(listOf("read AC", "write AC=1", "write FAN=3"), car.log)
    }

    @Test fun levelsAreSetDirectly() {
        val car = FakeCar()
        val r = CarProfilePlanner.run(Climate(fanLevel = 4, driverSeatHeat = 0, passengerSeatHeat = 3), car)
        assertTrue(r.all { it.outcome == Outcome.DONE })
        assertEquals(listOf("write FAN=4", "write DRIVER_SEAT_HEAT=0", "write PASSENGER_SEAT_HEAT=3"), car.log)
    }

    @Test fun orderIsAutoThenAcRecircThenLevels() {
        val all = Climate(acStatus = 1, autoStatus = 1, recircStatus = 0, fanLevel = 2, driverSeatHeat = 1, passengerSeatHeat = 2)
        assertEquals(listOf(Control.AUTO, Control.AC, Control.RECIRC, Control.FAN, Control.DRIVER_SEAT_HEAT, Control.PASSENGER_SEAT_HEAT),
            CarProfilePlanner.steps(all).map { it.control })
        val car = FakeCar(mutableMapOf(Control.AUTO to 0, Control.AC to 0, Control.RECIRC to 1))
        CarProfilePlanner.run(all, car)
        val writes = car.log.filter { it.startsWith("write") }
        assertEquals(listOf("write AUTO=1", "write AC=1", "write RECIRC=1", "write FAN=2", "write DRIVER_SEAT_HEAT=1",
            "write PASSENGER_SEAT_HEAT=2"), writes)
        // the AUTO press is settled and checked before A/C is even read
        val autoReads = car.log.withIndex().filter { it.value == "read AUTO" }.map { it.index }
        assertTrue(car.log.indexOf("read AC") > autoReads[1])
        // ...and AUTO is read once more (never pressed) after the fan level
        assertEquals(3, autoReads.size)
        assertTrue(autoReads[2] > car.log.indexOf("write FAN=2"))
        assertEquals(1, car.log.count { it == "write AUTO=1" })
    }

    /** A fake car whose manual fan level turns AUTO off (AUTOSTS 1 -> 0). */
    private class FanEndsAuto(auto: Int) : CarProfilePlanner.Io {
        var auto = auto
        val log = ArrayList<String>()
        override fun readStatus(c: Control): Int? { log += "read ${c.name}"; return if (c == Control.AUTO) auto else null }
        override fun write(c: Control, value: Int): String? {
            log += "write ${c.name}=$value"
            when (c) { Control.AUTO -> auto = if (auto == 1) 0 else 1; Control.FAN -> auto = 0; else -> {} }
            return null
        }
        override fun sleep(ms: Long) {}
    }

    @Test fun fanLevelThatEndsAutoIsReportedNotDone() {
        // AUTO pressed to 1, then the fan level turns it off again
        val car = FanEndsAuto(0)
        val r = CarProfilePlanner.run(Climate(autoStatus = 1, fanLevel = 3), car)
        assertEquals(Outcome.CHANGED_BY_FAN, outcome(r, Control.AUTO))
        assertEquals(Outcome.DONE, outcome(r, Control.FAN))
        assertEquals("AUTO: changed by fan level (reads 0, wanted 1)", r.first().text)
        assertEquals(1, car.log.count { it == "write AUTO=1" })
        assertEquals("read AUTO", car.log.last())
        // AUTO already on: the same check applies
        val already = FanEndsAuto(1)
        assertEquals(Outcome.CHANGED_BY_FAN, outcome(CarProfilePlanner.run(Climate(autoStatus = 1, fanLevel = 3), already), Control.AUTO))
        assertTrue(already.log.none { it.startsWith("write AUTO") })
        // target AUTO off: a fan level keeping it off stays "already set"
        val off = FanEndsAuto(0)
        assertEquals(Outcome.ALREADY, outcome(CarProfilePlanner.run(Climate(autoStatus = 0, fanLevel = 3), off), Control.AUTO))
        // no fan level: no extra read
        val noFan = FanEndsAuto(1)
        CarProfilePlanner.run(Climate(autoStatus = 1), noFan)
        assertEquals(listOf("read AUTO"), noFan.log)
    }

    @Test fun outOfRangeLevelsAreNeverPlanned() {
        assertTrue(CarProfilePlanner.steps(Climate(fanLevel = 0, driverSeatHeat = 4, passengerSeatHeat = -1)).isEmpty())
        assertTrue(CarProfilePlanner.steps(Climate(fanLevel = 8)).isEmpty())
    }

    // ---- never a forbidden id ----

    private val FORBIDDEN = setOf(557847191, 557847192, 557847193, 557846533, 557847055, 557843746)

    @Test fun commandsOnlyUseClimateControlProperties() {
        val allowed = (Control.entries.map { it.prop } + ClimateControl.MARKER).map { VhalProps.byName.getValue(it).id }.toSet()
        val samples = listOf(
            Climate(acStatus = 1, autoStatus = 0, recircStatus = 1, fanLevel = 7, driverSeatHeat = 3, passengerSeatHeat = 0),
            Climate(acStatus = 0, autoStatus = 1, recircStatus = 0, fanLevel = 1, driverSeatHeat = 0, passengerSeatHeat = 3),
            Climate(acStatus = 99, autoStatus = -5),
        )
        for (c in samples) {
            val cmds = CarProfilePlanner.commands(c)
            assertTrue(cmds.isNotEmpty())
            for (cmd in cmds) {
                val parts = cmd.split(" ")
                assertEquals(cmd, "SETI", parts[0])
                val id = parts[1].toInt()
                assertTrue(cmd, id in allowed)
                assertFalse(cmd, id in FORBIDDEN)
            }
        }
        // what apply passes to the bridge is always a Control the ClimateControl recipe allows
        val sent = ArrayList<Pair<Control, Int>>()
        val io = object : CarProfilePlanner.Io {
            override fun readStatus(c: Control) = 0
            override fun write(c: Control, value: Int): String? { sent += c to value; return null }
            override fun sleep(ms: Long) {}
        }
        CarProfilePlanner.run(samples[0], io)
        for ((c, v) in sent) assertNull("$c=$v", ClimateControl.check(c, v, demo = false))
    }

    @Test fun featureSourceHasNoOtherWritePath() {
        val src = listOf("src/main/java/org/oceanlive/nova/icc/CarProfiles.kt", "app/src/main/java/org/oceanlive/nova/icc/CarProfiles.kt")
            .map(::File).first { it.exists() }.readText()
        for (bad in listOf("SETI", "SETF", "writeProp(", "VhalBridge.write(", "transport", "exchange(")) assertFalse(bad, src.contains(bad))
        assertTrue(src.contains("VhalBridge.writeClimate("))
        // every reading the feature makes is a VhalProps entry
        for (name in CarProfiles.READS) assertNotNull(name, VhalProps.byName[name])
        assertTrue(CarProfiles.READS.containsAll(CarProfiles.UNCONFIRMED)); assertEquals(CarProfiles.READS.distinct(), CarProfiles.READS)
    }

    // ---- temperatures, air and vents ----

    /** A car with its temperatures, its air and its vents; linked, the passenger's temperature follows the driver's. */
    private class WarmCar(var driver: Double? = 20.0, var passenger: Double? = 20.0, val linked: Boolean = false, air: Int? = 1, defrost: Int? = 0, var auto: Int? = 0) : CarProfilePlanner.Io {
        val status = mutableMapOf(Control.AIRFLOW to air, Control.FRONT_DEFROST to defrost)
        override fun frontDefrost(): Boolean? = status[Control.FRONT_DEFROST]?.let { it == 1 }
        val vents = StockClimate.Vent.entries.associateWith<StockClimate.Vent, CarProfileModel.Vent?> { CarProfileModel.Vent(6, 6) }.toMutableMap()
        val log = ArrayList<String>()
        override fun readStatus(c: Control): Int? = if (c == Control.AUTO) auto else status[c]
        override fun write(c: Control, value: Int): String? { log += "${c.name}=$value"; status[c] = value; if (c == Control.AIRFLOW || c == Control.FAN) auto = auto?.let { 0 }; if (c == Control.AUTO) auto = 1 - (auto ?: 0); return null }
        override fun sleep(ms: Long) {}
        override fun readTemp(t: ClimateControl.Temp) = if (t == ClimateControl.Temp.DRIVER) driver else passenger
        override fun writeTemp(t: ClimateControl.Temp, celsius: Double): String? {
            assertNull(ClimateControl.checkTemp(t, celsius, false))
            log += "${t.name}=$celsius"
            if (t == ClimateControl.Temp.DRIVER) { driver = celsius; if (linked) passenger = celsius } else passenger = celsius
            return null
        }
        override fun readVent(v: StockClimate.Vent) = vents[v]
        override fun writeVent(v: StockClimate.Vent, at: CarProfileModel.Vent): String? { log += "${v.name}=${at.upDown}/${at.leftRight}"; vents[v] = at; return null }
    }
    private val shut = CarProfileModel.Vent(null, ClimateControl.VENT_CLOSED)

    @Test fun temperatureAirAndVentsGoOutOnceInTheirOrder() {
        val t = Climate(acStatus = null, fanLevel = 3, driverSeatHeat = 1, driverC = 21.5, passengerC = 23.0, airflow = 2,
            vents = mapOf(StockClimate.Vent.LEFT to CarProfileModel.Vent(4, 9), StockClimate.Vent.MID_LEFT to shut, StockClimate.Vent.RIGHT to CarProfileModel.Vent(6, 6)))
        val car = WarmCar()
        val r = CarProfilePlanner.run(t, car)
        assertEquals(listOf("DRIVER=21.5", "PASSENGER=23.0", "FAN=3", "AIRFLOW=2", "DRIVER_SEAT_HEAT=1", "LEFT=4/9", "MID_LEFT=null/12"), car.log)
        assertTrue(r.map { it.text }.toString(), r.all { it.outcome == Outcome.DONE || it.outcome == Outcome.ALREADY }); assertEquals("Right vent: already set", r.last().text)
        // all of it as it was saved: nothing goes out again but the fan and the seat, whose reading isn't checked
        car.log.clear(); CarProfilePlanner.run(t, car); assertEquals(listOf("FAN=3", "DRIVER_SEAT_HEAT=1"), car.log)
        // what a profile hasn't is left alone
        car.log.clear(); CarProfilePlanner.run(Climate(driverC = 25.0), car); assertEquals(listOf("DRIVER=25.0"), car.log)
    }

    /** Linked, the passenger's side goes along with the driver's: it is set again, whatever it read before. */
    @Test fun linkedTemperatures() {
        val car = WarmCar(driver = 20.0, passenger = 23.0, linked = true)
        CarProfilePlanner.run(Climate(driverC = 21.0, passengerC = 23.0), car)
        assertEquals(listOf("DRIVER=21.0", "PASSENGER=23.0"), car.log); assertEquals(23.0, car.passenger)
    }

    @Test fun theAirStaysWithTheDefrost() {
        val car = WarmCar(defrost = 1)
        assertEquals(Outcome.LEFT_TO_DEFROST, outcome(CarProfilePlanner.run(Climate(airflow = 3), car), Control.AIRFLOW)); assertTrue(car.log.isEmpty())
        // nor recirculation, A/C, AUTO or the fan, which would fog the glass again; the temperature and the seat go out. Not read counts as maybe on
        val all = Climate(acStatus = 0, autoStatus = 1, recircStatus = 1, fanLevel = 2, airflow = 3, driverC = 22.0, driverSeatHeat = 1)
        for ((defrost, left) in listOf(1 to Outcome.LEFT_TO_DEFROST, null to Outcome.LEFT_UNREAD)) {
            val c = WarmCar(defrost = defrost); val r = CarProfilePlanner.run(all, c)
            assertEquals(listOf("DRIVER=22.0", "DRIVER_SEAT_HEAT=1"), c.log)
            for (k in listOf(Control.AC, Control.AUTO, Control.RECIRC, Control.FAN, Control.AIRFLOW)) assertEquals(left, outcome(r, k))
        }
        // and an air direction that ends AUTO says so
        assertEquals(Outcome.CHANGED_BY_AIR, outcome(CarProfilePlanner.run(Climate(autoStatus = 1, airflow = 3), WarmCar(auto = 1)), Control.AUTO))
    }

    /** What the car reads becomes what is saved: only values that can be sent back, and no air or fan that AUTO or the defrost chose. */
    @Test fun whatIsCaptured() {
        val raw = mapOf("ECC_DRVRTSETSTS" to "21.5", "ECC_PASSTSETSTS" to "32.5", "ECC_DRVRAIROUTLMOD" to "2", "ECC_WINDSPDSTS" to "4", "ECC_MAXFRNTDEFRST" to "0",
            "ECC_LEOUTLUPDWNMOTACTVSTS" to "4", "ECC_LEOUTLLERIMOTACTVSTS" to "9", "ECC_MIDLEOUTLUPDWNMOTACTVSTS" to "5", "ECC_MIDLEOUTLLERIMOTACTVSTS" to "12", "ECC_RIOUTLUPDWNMOTACTVSTS" to "0", "ECC_RIOUTLLERIMOTACTVSTS" to "6")
        fun of(auto: Int?, more: Map<String, String> = emptyMap()) = CarProfiles.captured(Climate(autoStatus = auto), { (raw + more)[it.removePrefix("FISKER_BUS1_")] }, Seat(), 1)
        val c = of(0)
        assertEquals(21.5, c.climate.driverC!!, 0.0); assertEquals("HI goes back as the warmest that is sent", 32.0, c.climate.passengerC!!, 0.0)
        assertEquals(2, c.climate.airflow); assertEquals(4, c.fan)
        assertEquals(mapOf(StockClimate.Vent.LEFT to CarProfileModel.Vent(4, 9), StockClimate.Vent.MID_LEFT to shut), c.climate.vents)
        for (other in listOf(of(1), of(null), of(0, mapOf("ECC_MAXFRNTDEFRST" to "1")))) { assertNull(other.climate.airflow); assertNull(other.fan); assertEquals(21.5, other.climate.driverC!!, 0.0) }
        assertTrue(CarProfiles.captured(Climate(), { null }, Seat(), null).climate.isEmpty)
    }

    @Test fun ownClimateOfADriver() {
        val got = CarProfiles.Captured(Climate(autoStatus = 0, driverC = 21.0, airflow = 1), Seat(1, 2, 3), 1, fan = 4)
        val jane = Profile("j", "Jane", fobSlot = 2, autoApply = true, climate = Climate(driverSeatHeat = 2, driverC = 25.0, acStatus = 1), autoSeatsOn = true)
        val rod = Profile("r", "Rod")
        // their own entry, whatever it is called: name, key and seat heat stay
        val mine = CarProfileModel.mine(listOf(jane, rod), "j", emptySet(), "Janet", "new", got)
        assertEquals(jane.copy(climate = got.climate.copy(fanLevel = 4, driverSeatHeat = 2), seat = Seat(1, 2, 3)), mine)
        // one of the same name that nobody has, else a new one
        assertEquals("r", CarProfileModel.mine(listOf(jane, rod), null, emptySet(), "rod ", "new", got).id)
        assertEquals("new", CarProfileModel.mine(listOf(jane, rod), null, setOf("r"), "Rod", "new", got).id)
        assertEquals("deleted meanwhile", "new", CarProfileModel.mine(emptyList(), "j", emptySet(), "Jane", "new", got).id)
        assertEquals("70° and 72°, A/C, fan 4, air to the face, vents", org.oceanlive.nova.ui.climateWords(Climate(acStatus = 1, fanLevel = 4, driverC = 21.0, passengerC = 22.0, airflow = 1, vents = mapOf(StockClimate.Vent.LEFT to shut)), true))
        assertEquals("21°, AUTO", org.oceanlive.nova.ui.climateWords(Climate(acStatus = 1, autoStatus = 1, driverC = 21.0, passengerC = 21.0), false)); assertEquals("nothing yet", org.oceanlive.nova.ui.climateWords(Climate(), false))
    }

    // ---- storage ----

    /** A profile saved before the temperatures, the air and the vents were there loads as it was, and they are left alone. */
    @Test fun olderProfilesStillLoad() {
        val p = CarProfileModel.decode("""[{"id":"x","name":"Anna","fob":1,"auto":true,"climate":{"ac":1,"autoSts":0,"recirc":1,"fan":3,"dSeat":2},"seat":{"track":9}}]""").single()
        assertEquals(Profile("x", "Anna", 1, true, Climate(1, 0, 1, 3, 2), Seat(9)), p)
        assertEquals(listOf(Control.AUTO, Control.AC, Control.RECIRC, Control.FAN, Control.DRIVER_SEAT_HEAT), CarProfilePlanner.steps(p.climate).map { it.control })
        val full = Climate(driverC = 21.5, passengerC = 32.0, airflow = 5, vents = mapOf(StockClimate.Vent.LEFT to CarProfileModel.Vent(1, 11), StockClimate.Vent.RIGHT to shut))
        assertEquals(full, CarProfileModel.decode(CarProfileModel.encode(listOf(Profile("y", "Bo", climate = full)))).single().climate)
        // what can't be sent is left out: too hot, not an air direction, half a vent
        val odd = CarProfileModel.decode("""[{"id":"x","name":"A","climate":{"dT":60,"pT":21.3,"air":7,"vents":{"LEFT":"0,6","RIGHT":"6,13","MID_LEFT":"x","MID_RIGHT":"0,12"}}}]""").single().climate
        assertEquals(Climate(passengerC = 21.5, vents = mapOf(StockClimate.Vent.MID_RIGHT to shut)), odd)
    }

    /** A climate from before the drivers had their own: found by its key or its name, never another driver's, and never twice. */
    @Test fun oneClimatePerDriver() {
        val old = listOf(Profile("a", "Jane", 1, true, Climate(driverC = 21.0)), Profile("b", "Rod", 2, false, Climate(driverC = 19.0)))
        // Jane picks the key that is in the car: her old climate is hers now, with its key and its climate
        CarProfileModel.giveKey(old, null, emptySet(), "Jane", 1, "new")!!.let { (own, others) -> assertEquals(old[0], own); assertTrue(others.isEmpty()) }
        // by the key alone, whatever it was called
        assertEquals("a", CarProfileModel.giveKey(old, null, emptySet(), "Mom", 1, "new")!!.first.id)
        // another key: it leaves the one that had it, also when that was nobody's
        CarProfileModel.giveKey(old, "a", emptySet(), "Jane", 2, "new")!!.let { (own, others) -> assertEquals("a" to 2, own.id to own.fobSlot); assertEquals(listOf(old[1].copy(fobSlot = null)), others) }
        // Rod's belongs to Rod: a second Rod gets a new one, and the key
        CarProfileModel.giveKey(old, null, setOf("b"), "Rod", 2, "new")!!.let { (own, others) -> assertEquals("new", own.id); assertEquals(listOf("b"), others.map { it.id }) }
        assertNull("nothing to take away", CarProfileModel.giveKey(emptyList(), null, emptySet(), "Jane", null, "new")); assertNull(CarProfileModel.giveKey(old, "a", emptySet(), "Jane", null, "new")!!.first.fobSlot)
        assertEquals("a", CarProfileModel.of(old, null, emptySet(), " jane ")?.id); assertNull(CarProfileModel.of(old, null, setOf("a"), "Jane")); assertNull(CarProfileModel.of(old, "gone", emptySet(), "Ann"))
        // six are kept already: said, not swallowed (ui/DriverKnown.kt)
        assertNull(CarProfileModel.upsert((1..CarProfileModel.MAX).map { profile("$it") }, CarProfileModel.giveKey((1..6).map { profile("$it") }, null, emptySet(), "Jane", 1, "new")!!.first))
    }

    private fun profile(id: String, fob: Int? = null, auto: Boolean = false) = Profile(id, "P $id", fob, auto,
        Climate(acStatus = 1, autoStatus = 0, recircStatus = 1, fanLevel = 3, driverSeatHeat = 2), Seat(9, 100, 78))

    @Test fun storageRoundTrip() {
        val list = listOf(profile("a", fob = 1, auto = true), Profile("b", "Sam", climate = Climate(passengerSeatHeat = 0)))
        val back = CarProfileModel.decode(CarProfileModel.encode(list))
        assertEquals(list, back)
        assertNull(back[1].fobSlot)
        assertNull(back[1].climate.acStatus)
        assertEquals(0, back[1].climate.passengerSeatHeat)
        assertTrue(CarProfileModel.decode(null).isEmpty())
        assertTrue(CarProfileModel.decode("not json").isEmpty())
        assertTrue(CarProfileModel.decode("[{\"name\":\"no id\"}]").isEmpty())
    }

    @Test fun decodeDropsBadValues() {
        val p = CarProfileModel.decode("""[{"id":"x","name":"  A   b ","auto":true,"climate":{"fan":9,"dSeat":2,"pSeat":7,"ac":1.5}}]""").single()
        assertEquals("A b", p.name)
        assertFalse("auto needs a fob", p.autoApply)
        assertNull(p.climate.fanLevel)
        assertEquals(2, p.climate.driverSeatHeat)
        assertNull(p.climate.passengerSeatHeat)
        assertNull(p.climate.acStatus)
    }

    @Test fun atMostSixProfiles() {
        var list = emptyList<Profile>()
        for (i in 1..CarProfileModel.MAX) list = CarProfileModel.upsert(list, profile("$i"))!!
        assertEquals(6, CarProfileModel.MAX)
        assertFalse(CarProfileModel.canAdd(list))
        assertNull(CarProfileModel.upsert(list, profile("7")))
        // editing one still works when full
        val edited = CarProfileModel.upsert(list, profile("3").copy(name = "Renamed"))!!
        assertEquals(6, edited.size)
        assertEquals("Renamed", edited[2].name)
        // stored lists are cut to six too
        val seven = (1..7).map { profile("$it") }
        assertEquals(6, CarProfileModel.decode(CarProfileModel.encode(seven)).size)
        assertEquals(6, CarProfileModel.decode(org.json.JSONArray(seven.map { CarProfileModel.toJson(it) }).toString()).size)
        assertEquals(5, CarProfileModel.delete(list, "1").size)
    }

    @Test fun seatComparison() {
        assertEquals(SeatMatch.MATCHES, CarProfileModel.seatMatch(9, 9))
        assertEquals(SeatMatch.MATCHES, CarProfileModel.seatMatch(100, 102))
        assertEquals(SeatMatch.MATCHES, CarProfileModel.seatMatch(78, 76))
        assertEquals(SeatMatch.DIFFERS, CarProfileModel.seatMatch(78, 75))
        assertEquals(SeatMatch.UNKNOWN, CarProfileModel.seatMatch(null, 5))
        assertEquals(SeatMatch.UNKNOWN, CarProfileModel.seatMatch(5, null))
    }

    @Test fun rawValues() {
        assertEquals(1, CarProfileModel.parseRaw(" 1 "))
        assertEquals(0, CarProfileModel.parseRaw("0.0"))
        assertNull(CarProfileModel.parseRaw("1.5"))
        assertNull(CarProfileModel.parseRaw(null))
        assertNull(CarProfileModel.parseRaw("ERR x"))
    }

    // ---- auto-apply on fob ----

    private fun feed(start: FobTrigger.State, readings: List<Int?>, parked: Boolean = true, demo: Boolean = false,
                    slots: Set<Int> = setOf(1, 2)): Pair<FobTrigger.State, List<Int>> {
        var s = start
        val fired = ArrayList<Int>()
        for (r in readings) {
            val st = FobTrigger.step(s, r, parked, demo, slots)
            s = st.state
            st.apply?.let { fired += it }
        }
        return s to fired
    }

    @Test fun fobChangeAppliesOnceAfterTwoStablePolls() {
        val (s1, f1) = feed(FobTrigger.State(baseline = 1), listOf(2))
        assertTrue("one poll isn't stable", f1.isEmpty())
        val (_, f2) = feed(s1, listOf(2, 2, 2, 2))
        assertEquals(listOf(2), f2)
        // a flicker (2, 1, 2) never counts
        val (_, f3) = feed(FobTrigger.State(baseline = 1), listOf(2, 1, 2, null, 2))
        assertTrue(f3.isEmpty())
    }

    @Test fun onlyOnChange() {
        val (s, f) = feed(FobTrigger.State(baseline = 1), List(10) { 1 })
        assertTrue(f.isEmpty())
        assertEquals(1, s.baseline)
        // the first value ever seen is only learned
        val (s2, f2) = feed(FobTrigger.State(), listOf(2, 2, 2))
        assertTrue(f2.isEmpty())
        assertEquals(2, s2.baseline)
        // back and forth: each change once
        val (_, f3) = feed(FobTrigger.State(baseline = 1), listOf(2, 2, 2, 1, 1, 1, 2, 2))
        assertEquals(listOf(2, 1, 2), f3)
        // a slot without an auto profile: learned, nothing applied
        val (s4, f4) = feed(FobTrigger.State(baseline = 1), listOf(3, 3), slots = setOf(1, 2))
        assertTrue(f4.isEmpty())
        assertEquals(3, s4.baseline)
    }

    @Test fun parkOnly() {
        for (g in listOf(Gear.D, Gear.R, Gear.N, Gear.UNKNOWN, null)) assertFalse("$g", FobTrigger.parked(g, demo = false))
        assertTrue(FobTrigger.parked(Gear.P, demo = false))
        val (s, f) = feed(FobTrigger.State(baseline = 1), listOf(2, 2, 2), parked = false)
        assertTrue(f.isEmpty())
        assertEquals(2, s.pending)
        // Park shortly after: applied then, once
        val (s2, f2) = feed(s, listOf(2, 2, 2), parked = true)
        assertEquals(listOf(2), f2)
        assertNull(s2.pending)
        // not parked for too long: dropped, and Park later doesn't apply it
        val (s3, _) = feed(FobTrigger.State(baseline = 1), List(FobTrigger.PENDING_POLLS + 5) { 2 }, parked = false)
        assertNull(s3.pending)
        assertTrue(feed(s3, listOf(2, 2, 2), parked = true).second.isEmpty())
    }

    @Test fun demoIsRefused() {
        assertFalse(FobTrigger.parked(Gear.P, demo = true))
        val (s, f) = feed(FobTrigger.State(baseline = 1), listOf(2, 2, 2), parked = true, demo = true)
        assertTrue(f.isEmpty())
        assertNull(s.pending)
        assertTrue(feed(s, listOf(2, 2), parked = true, demo = false).second.isEmpty())
    }

    @Test fun autoApplyIsOffByDefaultAndNeedsAFob() {
        assertFalse(Profile("x", "A").autoApply)
        assertFalse(CarProfileModel.sanitize(Profile("x", "A", fobSlot = null, autoApply = true)).autoApply)
        val list = listOf(profile("a", fob = 1, auto = false), profile("b", fob = 2, auto = true))
        assertEquals(setOf(2), CarProfileModel.autoSlots(list))
        assertNull(CarProfileModel.forFob(list, 1))
        assertEquals("b", CarProfileModel.forFob(list, 2)?.id)
    }

}
