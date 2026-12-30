package org.oceanlive.iccsim.core

import org.junit.Assert.*
import org.junit.Test

class LabTest {
    @Test fun replayIsAtomicAndDoesNotChangeUnderlyingValues() {
        val car = TestCar()
        val id = car.id("FISKER_BUS1_VCU_GEARSIG")
        assertEquals("OK", car.cmd("SIM FRAME $id:4"))
        assertTrue(car.cmd("SIM FRAME $id:2 $id:NaN").startsWith("ERR"))
        assertEquals("OK 4", car.cmd("GETI $id"))
        car.cmd("SIM FRAME")
        assertEquals("OK 1", car.cmd("GETI $id"))
    }
    @Test fun outagesDoNotBlockRecovery() {
        val car = TestCar()
        car.cmd("SIM OUTAGE 10")
        assertTrue(car.cmd("GETI 557843116").startsWith("ERR"))
        assertEquals("OK ocean-lab-1", car.cmd("SIM LAB"))
        car.cmd("SIM OUTAGE 0")
        assertTrue(car.cmd("GETI 557843116").startsWith("OK"))
    }
    @Test fun regenSolarAndCharge() {
        val car = TestCar()
        car.cmd("SIM VALUE 557847313 100")
        car.cmd("SIM GEAR D")
        car.cmd("SIM SPEED 42")
        car.cmd("SIM PACK 18")
        car.run(36000)
        assertTrue(car.sim.soc > 60)
        assertEquals("1", car.value("FISKER_BUS1_BMS_PVIU_ENERGYOVERALL"))
        car.cmd("SIM GEAR P")
        car.cmd("SIM RATE 95")
        car.cmd("SIM CHARGE 1")
        car.run(1000)
        assertEquals("3", car.value("FISKER_BUS2_VCU_CHRGSTS"))
        assertTrue(car.value("FISKER_BUS1_VCU_CHRGMODVEHTOTCHRGEGY").toDouble()>0)
    }
    @Test fun bothQuarterWindowProfiles() {
        val car = TestCar()
        car.cmd("SIM QUARTER 1")
        val key = "FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO"
        assertEquals("0.0",car.value(key))
        car.cmd("SIM WINDOW ql 100")
        car.run(5000)
        assertEquals("92.5",car.value(key))
        car.cmd("SIM QUARTER 0")
        assertEquals("0.0",car.value(key))
    }
}
