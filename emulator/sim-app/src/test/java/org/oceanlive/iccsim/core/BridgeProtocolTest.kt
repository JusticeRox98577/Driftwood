package org.oceanlive.iccsim.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeProtocolTest {
    private val car = TestCar()

    @Test fun probeAnswersOk() {
        // Driftwood's probe: "GETI <id of FISKER_POWER_MODE>"
        assertTrue(car.cmd("GETI 557844999").startsWith("OK "))
    }

    @Test fun globalReadsWithoutArea() {
        assertEquals("OK 60", car.cmd("GETI ${car.id("FISKER_BUS1_BMS_BAT_SOC_USABLE")}"))
        assertEquals("OK 0.0", car.cmd("GETF ${car.id("FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO")}"))
        assertEquals("OK 127.5", car.cmd("GETF ${car.id("FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO")}"))
    }

    @Test fun anAreaAfterAGlobalPropertyIsAnError() {
        assertTrue(car.cmd("GETI 557844999 0").startsWith("ERR "))
    }

    @Test fun zonedPropertiesTakeAnArea() {
        val zoned = TestCar.bundled.props.first { !it.global }
        val verb = if (zoned.type == PType.FLOAT) "GETF" else "GETI"
        assertTrue(car.cmd("$verb ${zoned.id} 1").startsWith("OK"))
        assertTrue(car.cmd("$verb ${zoned.id}").startsWith("OK"))
    }

    @Test fun settingsKeepTheValueWritten() {
        val fan = car.id("FISKER_BUS1_ICC_AIRVOLSET")
        assertEquals("OK", car.cmd("SETI $fan 5"))
        assertEquals("OK 5", car.cmd("GETI $fan"))
    }

    @Test fun fourWordSetWritesTheThirdWord() {
        // the pitfall seen on the car: "SETI <id> 0 <v>" writes 0
        val fan = car.id("FISKER_BUS1_ICC_AIRVOLSET")
        car.cmd("SETI $fan 4")
        assertEquals("OK", car.cmd("SETI $fan 0 6"))
        assertEquals("OK 0", car.cmd("GETI $fan"))
    }

    @Test fun writeOnlyCommandsRefuseReads() {
        val r = car.cmd("GETI ${car.id("FISKER_BUS1_ICC_LEFRNTWINCTRL")}")
        assertTrue(r, r.startsWith("ERR ") && r.contains("InvocationTargetException"))
        assertEquals("OK", car.cmd("SETI ${car.id("FISKER_BUS1_ICC_LEFRNTWINCTRL")} 1"))
    }

    @Test fun statusPropertiesRefuseWrites() {
        assertTrue(car.cmd("SETI ${car.id("FISKER_BUS1_ECC_ACSTS")} 1").startsWith("ERR "))
    }

    @Test fun typeMismatchesAndBadInputAreErrors() {
        assertTrue(car.cmd("GETF 557844999").startsWith("ERR "))
        assertTrue(car.cmd("GETI nope").startsWith("ERR java.lang.NumberFormatException"))
        assertTrue(car.cmd("GETI 12345").startsWith("ERR "))       // not a property
        assertTrue(car.cmd("GETI").startsWith("ERR java.lang.ArrayIndexOutOfBoundsException"))
        assertTrue(car.cmd("SETI ${car.id("FISKER_BUS1_ICC_AIRVOLSET")} x").startsWith("ERR "))
        assertTrue(car.cmd("").startsWith("ERR "))
    }

    @Test fun unknownCommandsSayUnknownCommand() {
        // Driftwood counts "unknown command" as "this bridge doesn't support it"
        assertEquals("ERR unknown command FOO", car.cmd("FOO 1"))
    }

    @Test fun typedFormsNeedTheTypeLetter() {
        assertTrue(car.cmd("GETG 557844999").startsWith("ERR java.lang.ArrayIndexOutOfBoundsException"))
        assertTrue(car.cmd("GETG I 557844999").startsWith("OK "))
        val fan = car.id("FISKER_BUS1_ICC_AIRVOLSET")
        assertEquals("OK", car.cmd("SETG I $fan 3"))
        assertEquals("OK 3", car.cmd("GETG I $fan"))
        assertTrue(car.cmd("GETG X $fan").startsWith("ERR "))
    }

    @Test fun bytesReadAsHex() {
        val by = TestCar.bundled.props.first { it.type == PType.BYTES && it.access.readable }
        assertEquals("OK", car.cmd("GETBY ${by.id}"))  // empty by default: just "OK", no trailing space
        if (by.access.writable) {
            assertEquals("OK", car.cmd("SETB ${by.id} 0a0b"))
            assertEquals("OK 0a0b", car.cmd("GETB ${by.id}"))
        }
    }

    @Test fun listWritesEveryPropertyToTheLog() {
        assertEquals("OK listed 1932 to logcat", car.cmd("LIST"))
        assertEquals(1932, car.logLines.count { it.first == "VHALBRIDGE" })
        assertTrue(car.logLines.any { it.second.startsWith("557844999 0x21400a07 FISKER_POWER_MODE") })
    }

    @Test fun watchLogsChangesInTheEventFormat() {
        val fan = car.id("FISKER_BUS1_ICC_AIRVOLSET")
        assertEquals("OK", car.cmd("WATCH $fan"))
        car.cmd("SETI $fan 6")
        assertTrue(car.logLines.contains("VHALBRIDGE" to "event $fan 0x2140059d area=0 = 6"))
        car.logLines.clear()
        assertEquals("OK", car.cmd("UNWATCH $fan"))
        car.cmd("SETI $fan 3")
        assertTrue(car.logLines.isEmpty())
    }

    @Test fun watchAllSeesSimulatedChanges() {
        car.cmd("WATCH ALL")
        car.cmd("SIM GEAR D"); car.cmd("SIM SPEED 50")
        car.run(2000)
        val speed = car.id("FISKER_BUS1_ESP_VEHSPD")
        assertTrue(car.logLines.any { it.second.startsWith("event $speed ") })
        car.cmd("UNWATCH ALL"); car.logLines.clear()
        car.run(1000)
        assertTrue(car.logLines.isEmpty())
    }

    @Test fun simCommands() {
        assertEquals("OK", car.cmd("SIM SOC 42"))
        assertEquals("OK 42", car.cmd("GETI ${car.id("FISKER_BUS1_BMS_BAT_SOC_USABLE")}"))
        assertEquals("OK", car.cmd("SIM OUTSIDE -5"))
        assertEquals("OK -5.0", car.cmd("GETF ${car.id("FISKER_BUS1_ECC_OUTDT")}"))
        assertTrue(car.cmd("SIM STATE").startsWith("OK gear=P"))
        assertTrue(car.cmd("SIM GEAR X").startsWith("ERR "))
        assertTrue(car.cmd("SIM WINDOW zz 10").startsWith("ERR "))
    }

    @Test fun simNumbersMustBeFinite() {
        for (bad in listOf("NaN", "Infinity", "-Infinity")) {
            assertTrue(car.cmd("SIM SPEED $bad").startsWith("ERR not a number"))
            assertTrue(car.cmd("SIM WINDOW fl $bad").startsWith("ERR not a number"))
            assertTrue(car.cmd("SIM SOC $bad").startsWith("ERR not a number"))
        }
        assertTrue(car.cmd("SIM STATE").contains("soc=60.0"))
        assertTrue(!car.cmd("SIM STATE").contains("NaN"))
    }

    @Test fun simResetPutsTheCarBackToItsStart() {
        val lockSts = car.id("FISKER_BUS1_BCM_CENLOCKSWTSTS")
        val fan = car.id("FISKER_BUS1_ICC_AIRVOLSET")
        car.cmd("SIM LOCK 0"); car.cmd("SIM GEAR D"); car.cmd("SIM SPEED 80"); car.cmd("SIM SOC 30")
        car.cmd("SIM WINDOW fl 100"); car.cmd("SIM BODY 1"); car.cmd("SETI $fan 6")
        car.run(5000)
        assertEquals("OK", car.cmd("SIM RESET"))
        assertEquals("OK 1", car.cmd("GETI $lockSts"))
        assertEquals("OK 60", car.cmd("GETI ${car.id("FISKER_BUS1_BMS_BAT_SOC_USABLE")}"))
        val state = car.cmd("SIM STATE")
        assertTrue(state, state.startsWith("OK gear=P speed=0 soc=60.0 plugged=0 charging=0 outside=12.0 locked=1 body=0"))
        assertTrue(state, state.endsWith("fl:0,fr:0,rl:0,rr:0,ql:0,qr:0,tailgate:0"))
        car.run(2000)       // nothing creeps back after the reset
        assertEquals(0.0, car.value("FISKER_BUS1_ESP_VEHSPD").toDouble(), 0.0)
        assertEquals("OK 1", car.cmd("GETI $lockSts"))
    }

    /** A tick that comes in the middle of a reset must not put the old state back. */
    @Test fun aTickDuringAResetDoesNotUndoIt() {
        car.cmd("SIM SOC 30"); car.cmd("SIM LOCK 0"); car.cmd("SIM WINDOW fl 100"); car.run(5000)
        var ticker: Thread? = null
        car.store.onChange = { _, _, _ ->
            if (ticker == null) ticker = Thread { car.sim.tick(200) }.also { it.start(); it.join(300) }
        }
        assertEquals("OK", car.cmd("SIM RESET"))
        ticker!!.join(5000)
        val state = car.cmd("SIM STATE")
        assertTrue(state, state.contains("soc=60.0") && state.contains("locked=1") && state.contains("fl:0"))
    }

    @Test fun stateUsesADotInEveryLocale() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            car.cmd("SIM SOC 42.5")
            assertTrue(car.cmd("SIM STATE"), car.cmd("SIM STATE").contains("soc=42.5"))
        } finally { java.util.Locale.setDefault(before) }
    }

    @Test fun watchSeesAReset() {
        val fan = car.id("FISKER_BUS1_ICC_AIRVOLSET")
        car.cmd("SETI $fan 6")
        car.cmd("WATCH $fan")
        car.cmd("SIM RESET")
        val default = car.value("FISKER_BUS1_ICC_AIRVOLSET")
        assertTrue(car.logLines.contains("VHALBRIDGE" to "event $fan 0x2140059d area=0 = $default"))
    }
}
