package org.oceanlive.nova.road

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import java.io.File

class RoadPropsTest {
    @Test fun everyHandleResolvesToTheReadOnlyList() {
        assertEquals(8, RoadProps.SLOTS.size)
        assertEquals(124, RoadProps.ALL.size)
        assertEquals(124, RoadProps.ALL.map { it.id }.toSet().size)
        assertEquals(VhalProps.ADAS_VIEW.toSet(), RoadProps.ALL.toSet())
        for (p in RoadProps.ALL) {
            assertTrue(p.name, VhalBridge.adasViewReadable(p)); assertFalse(p.name, VhalBridge.readable(p))
            assertFalse(p.name, VhalBridge.WriteRules.writable(p))
        }
        assertEquals(1, RoadProps.slotOf.getValue(RoadProps.slot(1).heading.name))
        assertEquals(8, RoadProps.slotOf.getValue("FISKER_BUS2_ADAS_VVP_ICC_OBJ8BRKLGHT"))
        assertEquals(null, RoadProps.slotOf[RoadProps.Scene.OBJNR.name])
        // the ids from the catalog, spot-checked (they are irregular: never computed)
        assertEquals(559944089, RoadProps.slot(1).longDist.id)
        assertEquals(559943885, RoadProps.slot(3).longDist.id)
        assertEquals(557846854, RoadProps.slot(8).brakeLight.id)
        assertEquals(557846998, RoadProps.Scene.OBJNR.id)
        assertEquals(557843344, RoadProps.Scene.LANE_CURVATURE.id)
        assertEquals("I", RoadProps.Scene.LANE_MARKING_DISTANCE.t)
        assertEquals("I", RoadProps.Scene.CONSTRUCTION_DIST.t)
        assertEquals("F", RoadProps.Scene.REAL_LANE_WIDTH.t)
        // the cruise's target ids and state (read-only display signals, read slowly)
        assertEquals(557843453, RoadProps.Scene.ACC_PRIMARY_TARGET.id)
        assertEquals(557843454, RoadProps.Scene.ACC_SECOND_TARGET.id)
        assertEquals(557843426, RoadProps.Scene.ACC_STATE.id)
        for (p in listOf(RoadProps.Scene.ACC_PRIMARY_TARGET, RoadProps.Scene.ACC_SECOND_TARGET, RoadProps.Scene.ACC_STATE)) {
            assertEquals(p.name, "I", p.t)
            assertTrue(p.name, p.global)
            assertTrue(p.name, VhalBridge.adasViewReadable(p))
            assertFalse(p.name, VhalBridge.readable(p))
            assertFalse(p.name, VhalBridge.WriteRules.writable(p))
            assertFalse(p.name, p in VhalBridge.WriteRules.WRITABLE)
        }
    }

    /** The same names, ids and types as the public catalog the emulator uses (skipped when it isn't checked out). */
    @Test fun matchesThePublicCatalog() {
        val f = File("../../../emulator/sim-app/src/main/assets/catalog.json")
        assumeTrue(f.exists())
        val arr = org.json.JSONObject(f.readText()).getJSONArray("properties")
        val byName = HashMap<String, org.json.JSONObject>()
        for (i in 0 until arr.length()) arr.getJSONObject(i).let { byName[it.getString("name")] = it }
        for (p in RoadProps.ALL) {
            val c = byName[p.name] ?: throw AssertionError("${p.name} not in the catalog")
            assertEquals(p.name, c.getInt("id"), p.id)
            assertEquals(p.name, c.getString("hex"), p.hex)
            assertEquals(p.name, if (p.t == "F") "FLOAT" else "INT32", c.getString("type"))
            assertEquals(p.name, "GLOBAL", c.getString("area"))
            assertEquals(p.name, "read", c.getString("access"))
        }
    }
}
