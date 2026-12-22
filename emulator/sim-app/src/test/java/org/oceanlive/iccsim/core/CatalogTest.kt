package org.oceanlive.iccsim.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CatalogTest {
    private val cat = TestCar.bundled

    @Test fun bundledCatalogHasTheWholeList() {
        assertEquals(1932, cat.props.size)
        assertEquals(cat.props.size, cat.byId.size)          // no duplicate ids
        assertEquals(cat.props.size, cat.byName.size)        // no duplicate names
    }

    @Test fun idsMatchTheirHexAndTypeBits() {
        for (p in cat.props) {
            PType.ofId(p.id)?.let { assertEquals("${p.name} type", it, p.type) }
        }
        val power = cat.byName.getValue("FISKER_POWER_MODE")
        assertEquals(557844999, power.id)
        assertEquals("0x21400a07", power.hex)
        assertEquals(PType.INT32, power.type)
        assertTrue(power.global)
    }

    @Test fun knownPropertiesHaveTheRightShape() {
        val marker = cat.byName.getValue("FISKER_BUS1_ICC_ECCSYSSWTCMD")
        assertEquals(557843898, marker.id)
        assertEquals(Access.WRITE, marker.access)
        val win = cat.byName.getValue("FISKER_BUS1_ICC_LEFRNTWINCTRL")
        assertEquals(Access.WRITE, win.access)               // confirmed write-only on the car
        val fl = cat.byName.getValue("FISKER_BUS2_BCM_AP_FL_LEFRNTWINPOSNINFO")
        assertEquals(0x21600360, fl.id)
        assertEquals(PType.FLOAT, fl.type)
        assertEquals(Access.READ, fl.access)
        val fan = cat.byName.getValue("FISKER_BUS1_ICC_AIRVOLSET")
        assertEquals(Access.READ_WRITE, fan.access)          // a setting: reads back what was written
        assertEquals(listOf("FISKER_BUS1_ECC_WINDSPDSTS"), fan.feedback)
    }

    @Test fun everyRoleNamesAPropertyOfTheCatalog() {
        assertTrue(cat.roles.size > 50)
        for ((role, name) in cat.roles) assertNotNull("role $role -> $name", cat.byName[name])
        assertNull(cat.role("no.such.role"))
        // every window has a position and a status, and the rear right one too (its status name has no last S)
        for (w in CarSim.Window.entries) {
            assertNotNull("$w position", cat.role("window.${w.key}.pos"))
            assertNotNull("$w status", cat.role("window.${w.key}.sts"))
        }
        assertEquals("FISKER_BUS1_BCM_RIREWINST", cat.roles["window.rr.sts"])
    }

    @Test fun everyFeedbackNamesAPropertyOfTheCatalog() {
        for (p in cat.props) for (f in p.feedback) assertNotNull("${p.name} -> $f", cat.byName[f])
        assertTrue(cat.props.count { it.feedback.isNotEmpty() } >= 50)
    }

    @Test fun readableDefaultsMatchTheirType() {
        for (p in cat.props) p.default?.let { assertEquals(p.name, p.type, it.type) }
        assertEquals(Value.I(60), cat.byName.getValue("FISKER_BUS1_BMS_BAT_SOC_USABLE").default)
        assertEquals(Value.F(127.5f), cat.byName.getValue("FISKER_BUS2_BCM_AP_TL_LEREWINPOSNINFO").default)
    }

    @Test fun simParametersAreRead() {
        assertEquals(1000L, cat.sim.markerWindowMs)
        assertFalse(cat.sim.bodyRequestsAct)
        assertEquals(0.0 to 96.5, cat.sim.windowScales["door"])
        assertEquals(127.5 to 0.0, cat.sim.windowScales["quarter"])
    }

    @Test fun smallCatalogWithHexIdsAndTypeFromTheId() {
        val c = Catalog.parse("""{"properties":[{"name":"A","hex":"0x21600360"},{"name":"B","id":557844999,"access":"read_write","default":3}],
            "roles":{"x":"A"},"sim":{"markerWindowMs":250,"gearCodes":{"P":7}}}""")
        assertEquals(PType.FLOAT, c.byName.getValue("A").type)
        assertEquals(Value.I(3), c.byName.getValue("B").default)
        assertEquals(c.byName["A"], c.role("x"))
        assertEquals(250L, c.sim.markerWindowMs)
        assertEquals(mapOf("P" to 7), c.sim.gearCodes)
        assertEquals(4.0, c.sim.windowTravelSeconds, 0.0)    // not given: the default
    }

    @Test fun brokenCatalogsSayWhy() {
        fun bad(json: String, word: String) {
            try { Catalog.parse(json); fail("parsed: $json") } catch (e: IllegalArgumentException) {
                assertTrue("${e.message} should mention $word", e.message!!.contains(word))
            }
        }
        bad("not json", "not JSON")
        bad("{}", "properties")
        bad("""{"properties":[{"id":1}]}""", "no name")
        bad("""{"properties":[{"name":"A","id":557844999},{"name":"B","id":557844999}]}""", "twice")
        bad("""{"properties":[{"name":"A","id":5}]}""", "no type")
    }
}
