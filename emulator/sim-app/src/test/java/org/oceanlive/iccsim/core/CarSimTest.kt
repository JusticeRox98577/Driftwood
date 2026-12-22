package org.oceanlive.iccsim.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarSimTest {
    private val car = TestCar()
    private val marker get() = car.id("FISKER_BUS1_ICC_ECCSYSSWTCMD")

    private fun press(prop: String, v: Int) {
        assertEquals("OK", car.cmd("SETI $marker 1"))
        assertEquals("OK", car.cmd("SETI ${car.id(prop)} $v"))
    }

    // ---- climate ----

    @Test fun climateTogglesFlipOnEachPressWithTheMarker() {
        assertEquals("0", car.value("FISKER_BUS1_ECC_ACSTS"))
        press("FISKER_BUS1_ICC_ACSWTREQ", 1)
        assertEquals("1", car.value("FISKER_BUS1_ECC_ACSTS"))
        press("FISKER_BUS1_ICC_ACSWTREQ", 1)
        assertEquals("0", car.value("FISKER_BUS1_ECC_ACSTS"))
        press("FISKER_BUS1_ICC_MAXFRNTDEFRSTSET", 1)
        assertEquals("1", car.value("FISKER_BUS1_ECC_MAXFRNTDEFRST"))
        press("FISKER_BUS1_ICC_REDEFRSTOPENREQ", 1)
        assertEquals("1", car.value("FISKER_BUS1_BCM_REDEFRSTHEATGCMD"))
        press("FISKER_BUS1_ICC_SWH_REQ", 1)
        assertEquals("1", car.value("FISKER_BUS1_BCM_HEATEDSTEERWHLST"))
        press("FISKER_BUS1_ICC_ECCINTEXTCIRCREQ", 1)
        assertEquals("1", car.value("FISKER_BUS1_ECC_CIRCSTS"))
    }

    @Test fun aPressWithoutTheMarkerDoesNothing() {
        assertEquals("OK", car.cmd("SETI ${car.id("FISKER_BUS1_ICC_ACSWTREQ")} 1"))
        assertEquals("0", car.value("FISKER_BUS1_ECC_ACSTS"))
    }

    @Test fun theMarkerIsOnlyGoodForOnePressSoon() {
        car.cmd("SETI $marker 1")
        car.now += 1500                                       // too late
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_ACSWTREQ")} 1")
        assertEquals("0", car.value("FISKER_BUS1_ECC_ACSTS"))
        press("FISKER_BUS1_ICC_ACSWTREQ", 1)
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_ECCAUTOREQ")} 1")   // same marker, second press: ignored
        assertEquals("1", car.value("FISKER_BUS1_ECC_ACSTS"))
        assertEquals("1", car.value("FISKER_BUS1_ECC_AUTOSTS"))      // unchanged from its default
    }

    @Test fun theMarkerTurnsClimateOn() {
        car.store.setNumber("FISKER_BUS1_ECC_ICCSYSSWTCMDFB", 0.0)
        car.cmd("SETI $marker 1")
        assertEquals("1", car.value("FISKER_BUS1_ECC_ICCSYSSWTCMDFB"))
    }

    @Test fun fanAndSeatHeatTakeLevels() {
        press("FISKER_BUS1_ICC_AIRVOLSET", 5)
        assertEquals("5", car.value("FISKER_BUS1_ECC_WINDSPDSTS"))
        assertEquals("5", car.value("FISKER_BUS1_ICC_AIRVOLSET"))   // sticks
        assertEquals("0", car.value("FISKER_BUS1_ECC_AUTOSTS"))     // manual fan leaves AUTO
        press("FISKER_BUS1_ICC_DRVRSEATHEATGREQ", 3)
        assertEquals("1", car.value("FISKER_BUS1_DSMC_DRVRSEATHEATGSTS"))   // level 3 -> code 1 (guessed scale)
        press("FISKER_BUS1_ICC_DRVRSEATHEATGREQ", 0)
        assertEquals("4", car.value("FISKER_BUS1_DSMC_DRVRSEATHEATGSTS"))
        press("FISKER_BUS1_ICC_PASSSEATHEATGREQ", 2)
        assertEquals("2", car.value("FISKER_BUS1_PSM_PASSSEATHEATGSTS"))
    }

    @Test fun temperaturesAndMuteNeedNoMarker() {
        assertEquals("OK", car.cmd("SETF ${car.id("FISKER_BUS1_ICC_DRVRTSET")} 23.5"))
        assertEquals("23.5", car.value("FISKER_BUS1_ECC_DRVRTSETSTS"))
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_MUTECTRL")} 1")
        assertEquals("1", car.value("FISKER_BUS1_AMP_MUTECTRLSTS"))
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_MUTECTRL")} 0")
        assertEquals("0", car.value("FISKER_BUS1_AMP_MUTECTRLSTS"))
    }

    @Test fun otherSettingsUpdateTheirFeedback() {
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_MAIVOLSET")} 17")
        assertEquals("17", car.value("FISKER_BUS1_AMP_MAIVOLSETSTS"))
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_SETCHRGENDSOC")} 90")
        assertEquals("90", car.value("FISKER_BUS2_VCU_VEHCRTCHRGENDSOC"))
        assertEquals("90", car.value("FISKER_BUS1_TBOX_SETCHRGENDSOC"))
    }

    @Test fun airflowSetsBothSidesWithoutTheMarker() {
        assertEquals("1", car.value("FISKER_BUS1_ECC_DRVRAIROUTLMOD"))
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_DRVRBLOWMODREQ")} 3")
        assertEquals("3", car.value("FISKER_BUS1_ECC_DRVRAIROUTLMOD"))
        assertEquals("3", car.value("FISKER_BUS1_ECC_PASSAIROUTLMOD"))
    }

    @Test fun ambientLightingIsReportedByTheOverheadConsole() {
        val bri = car.id("FISKER_BUS1_ICC_SETATMLAMPBRI")
        assertEquals("OK", car.cmd("SETI $bri 4"))
        assertEquals("OK", car.cmd("SETI ${car.id("FISKER_BUS1_ICC_ATMLAMPOPENCMD")} 1"))
        assertEquals("1", car.value("FISKER_BUS1_OHC_FCTCRTSTS"))
        assertEquals("4", car.value("FISKER_BUS1_OHC_CRTBRI"))
        assertTrue(car.cmd("GETI $bri").startsWith("ERR "))         // write-only on the car
    }

    // ---- windows ----

    @Test fun windowsMoveOverTimeOnTheirScales() {
        car.sim.setWindow(CarSim.Window.FL, 100.0)
        car.run(2000)                                         // half of the 4 s travel
        assertEquals(48.25, car.value("FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO").toDouble(), 0.5)
        assertEquals("1", car.value("FISKER_BUS1_BCM_LEFRNTWINSTS"))
        car.run(3000)
        assertEquals("96.5", car.value("FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO"))
        car.sim.setWindow(CarSim.Window.FL, 0.0)
        car.run(5000)
        assertEquals("0.0", car.value("FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO"))
        assertEquals("0", car.value("FISKER_BUS1_BCM_LEFRNTWINSTS"))   // 0 = closed
    }

    @Test fun quarterWindowsUseTheReversedScale() {
        assertEquals("127.5", car.value("FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO"))   // closed
        car.cmd("SIM WINDOW ql 100")
        car.run(5000)
        assertEquals("0.0", car.value("FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO"))     // fully down
    }

    @Test fun everyWindowReportsOpenAndClosed() {
        for (w in CarSim.Window.entries) {
            val sts = TestCar.bundled.roles.getValue("window.${w.key}.sts")
            assertEquals("$w", "0", car.value(sts))
            car.sim.setWindow(w, 100.0)
            assertEquals(100.0, car.sim.windowTargetPct(w), 0.0)
            car.run(5000)
            assertEquals("$w", "1", car.value(sts))
        }
    }

    @Test fun windowRequestsAreIgnoredLikeTheRealCarUnlessBodyRequestsAct() {
        val req = car.id("FISKER_BUS1_ICC_LEFRNTWINCTRL")
        assertEquals("OK", car.cmd("SETI $req 1"))
        car.run(5000)
        assertEquals("0.0", car.value("FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO"))
        car.cmd("SIM BODY 1")
        car.cmd("SETI $req 1")                                // down (the simulator's guessed code)
        car.run(5000)
        assertEquals("96.5", car.value("FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO"))
    }

    // ---- locks ----

    @Test fun lockState() {
        assertEquals("1", car.value("FISKER_BUS1_BCM_CENLOCKSWTSTS"))
        car.cmd("SIM LOCK 0")
        assertEquals("0", car.value("FISKER_BUS1_BCM_CENLOCKSWTSTS"))
        assertEquals("0", car.value("FISKER_BUS1_BCM_FRNTDRDOORLOCKSTS"))
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_CENTRLOCKCTRL")} 1")     // ignored: body requests off
        assertEquals("0", car.value("FISKER_BUS1_BCM_CENLOCKSWTSTS"))
        car.cmd("SIM BODY 1")
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_CENTRLOCKCTRL")} 1")
        assertEquals("1", car.value("FISKER_BUS1_BCM_CENLOCKSWTSTS"))
    }

    @Test fun californiaModeStaysOffLikeTheRealCar() {
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_REQCALIFMODHMIBTN")} 1")
        assertEquals("0", car.value("FISKER_BUS1_TBOX_CALIFORNIA_MODE"))
    }

    // ---- drive and battery ----

    @Test fun speedOnlyInDriveOrReverse() {
        car.sim.setSpeed(60.0)
        car.run(10_000)
        assertEquals(0.0, car.sim.speedKmh, 0.0)
        car.sim.setGear(CarSim.Gear.D)
        car.run(10_000)
        assertEquals(60.0, car.sim.speedKmh, 0.0)
        assertEquals("60.0", car.value("FISKER_BUS1_ESP_VEHSPD"))
        assertEquals(TestCar.bundled.sim.gearCodes["D"].toString(), car.value("FISKER_BUS1_VCU_GEARSIG"))
        car.sim.setGear(CarSim.Gear.P)
        assertEquals(0.0, car.sim.speedKmh, 0.0)
    }

    @Test fun batteryDrainsWhileDrivingAndChargesInPark() {
        car.sim.setGear(CarSim.Gear.D); car.sim.setSpeed(100.0)
        car.run(60_000)
        assertTrue(car.sim.soc < 60.0)
        assertTrue(car.value("FISKER_BUS1_BMS_BAT_MEASURE_POWER").toDouble() < 0)
        val afterDrive = car.sim.soc
        car.sim.setGear(CarSim.Gear.P)
        car.sim.setCharging(true)
        assertTrue(car.sim.plugged)
        car.run(60_000)
        assertTrue(car.sim.soc > afterDrive)
        assertEquals("2", car.value("FISKER_BUS2_VCU_CHRGGUNSTRT"))     // the car's codes: 2 cable in, 1 not
        car.sim.setPlugged(false)
        assertEquals("1", car.value("FISKER_BUS2_VCU_CHRGGUNSTRT"))
    }

    @Test fun gearCodesAreTheCars() {
        for ((g, code) in listOf(CarSim.Gear.P to "1", CarSim.Gear.N to "2", CarSim.Gear.R to "3", CarSim.Gear.D to "4")) {
            car.sim.setGear(g)
            assertEquals(g.name, code, car.value("FISKER_BUS1_VCU_GEARSIG"))
        }
        assertEquals(TestCar.bundled.sim.gearCodes, SimParams().gearCodes)
    }

    @Test fun chargingStopsAtTheLimit() {
        car.cmd("SETI ${car.id("FISKER_BUS1_ICC_SETCHRGENDSOC")} 61")
        car.sim.setCharging(true)
        car.run(30 * 60_000L)
        assertEquals(61.0, car.sim.soc, 0.001)
        assertTrue(!car.sim.charging)
    }

    @Test fun outsideTemperatureDrifts() {
        car.sim.setOutsideTarget(20.0)
        car.run(60_000)
        assertEquals(12.5, car.sim.outsideC, 0.01)
    }

    // ---- the Road view demo ----

    @Test fun roadDemoPublishesObjectsInD() {
        assertEquals("OK", car.cmd("SIM GEAR D"))
        assertEquals("OK", car.cmd("SIM SPEED 80"))
        assertEquals("OK", car.cmd("SIM ROAD 1"))
        car.run(1000)
        assertTrue(car.value("FISKER_BUS2_ADAS_OBJNR").toDouble() >= 2)
        val long1 = car.value("FISKER_BUS2_ADAS_OBJ1_LONGDIST").toDouble()
        assertTrue("$long1", long1 in 5.0..120.0)
        assertEquals("0", car.value("FISKER_BUS2_ADAS_OBJ1_LONGDISTSIGN"))
        assertEquals("1", car.value("FISKER_BUS2_ADAS_OBJ1_CLASSIFICATION"))
        assertEquals("2", car.value("FISKER_BUS2_ADAS_OBJ2_CLASSIFICATION"))            // the truck
        assertEquals("1", car.value("FISKER_BUS2_ADAS_OBJ3_LATDISTSIGN"))               // the right lane: negative
        assertEquals("3.6", car.value("FISKER_BUS2_ADAS_REALLANEWIDTH").let { "%.1f".format(java.util.Locale.ROOT, it.toDouble()) })
        assertEquals("2", car.value("FISKER_BUS2_ADAS_TIGAPSET_ACC"))
        // the bend is a signed 16-bit value, so a small left or right bend is near 0 or near 65536
        val c = car.value("FISKER_BUS2_ADAS_LANECRVT").toInt()
        assertTrue("$c", c in 0..200 || c in 65336..65535)
        // it moves over time, and the car ahead brakes at some point
        var braked = false
        var moved = false
        repeat(60) {
            car.run(500)
            if (car.value("FISKER_BUS2_ADAS_VVP_ICC_OBJ1BRKLGHT") == "1") braked = true
            if (Math.abs(car.value("FISKER_BUS2_ADAS_OBJ1_LONGDIST").toDouble() - long1) > 2) moved = true
        }
        assertTrue(braked); assertTrue(moved)
        // unused slots stay at 0
        assertEquals(0.0, car.value("FISKER_BUS2_ADAS_OBJ8_LONGDIST").toDouble(), 0.0)
        assertTrue(car.cmd("SIM STATE").contains("road=1"))
    }

    @Test fun roadDemoOffLeavesDefaults() {
        car.cmd("SIM GEAR D"); car.cmd("SIM SPEED 80")
        car.run(1000)
        for (n in 1..8) {
            assertEquals(0.0, car.value("FISKER_BUS2_ADAS_OBJ${n}_LONGDIST").toDouble(), 0.0)
            assertEquals(0.0, car.value("FISKER_BUS2_ADAS_OBJ${n}_LATDIST").toDouble(), 0.0)
        }
        assertEquals("0", car.value("FISKER_BUS2_ADAS_OBJNR"))
        // on, then off again: everything back to 0 (which Driftwood's Road view treats as "no object")
        car.cmd("SIM ROAD 1"); car.run(1000)
        assertEquals("OK", car.cmd("SIM ROAD 0"))
        assertEquals("0", car.value("FISKER_BUS2_ADAS_OBJNR"))
        assertEquals(0.0, car.value("FISKER_BUS2_ADAS_OBJ1_LONGDIST").toDouble(), 0.0)
        assertEquals("0", car.value("FISKER_BUS2_ADAS_VVP_ICC_OBJ1BRKLGHT"))
    }

    @Test fun roadDemoWaitsForD() {
        car.cmd("SIM ROAD 1")
        car.run(1000)
        assertEquals("0", car.value("FISKER_BUS2_ADAS_OBJNR"))          // in P: nothing yet
        car.cmd("SIM GEAR D")
        car.run(400)
        assertEquals("4", car.value("FISKER_BUS2_ADAS_OBJNR"))
    }
}
