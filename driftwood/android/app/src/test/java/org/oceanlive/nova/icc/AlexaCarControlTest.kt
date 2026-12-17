package org.oceanlive.nova.icc

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AlexaCarControlTest {
    @Test fun buildsAlexasCarControlMessage() {
        val m = JSONObject(AlexaCarControl.message("SetControllerValue", AlexaCarControl.power("default.california_mode", true)))
        val d = m.getJSONObject("header").getJSONObject("messageDescription")
        assertEquals("CarControl", d.getString("topic"))
        assertEquals("SetControllerValue", d.getString("action"))
        val p = m.getJSONObject("payload")
        assertEquals("POWER", p.getString("controllerType"))
        assertEquals("default.california_mode", p.getString("endpointId"))
        assertEquals(true, p.getBoolean("turnOn"))
        val r = AlexaCarControl.adjust("default.passenger_seat", "passenger", -1.0)
        assertEquals("RANGE", r.getString("controllerType")); assertEquals(-1.0, r.getDouble("delta"), 0.0)
    }
}
