package org.oceanlive.nova.nav.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.VhalBridge
import org.oceanlive.nova.icc.VhalProps
import org.oceanlive.nova.nav.guide.CarLimit.Limit

/** The speed limit the car reads itself (nav/guide/CarLimit.kt): shown only when all of it is known and fresh. */
class CarLimitTest {
    @Test fun readOnlyAndMarkedAsAGuess() {
        assertEquals(listOf(557843490, 557843487, 557843434), CarLimit.NAMES.map { VhalProps.byName.getValue(it).id })
        for (n in CarLimit.NAMES) { val p = VhalProps.byName.getValue(n); assertTrue(VhalBridge.readable(p)); assertFalse(VhalBridge.WriteRules.writable(p)) }
        assertFalse(CarLimit.CONFIRMED)
        assertTrue("guess = read != null && OwnerPreview.tellsGuess(CarLimit.CONFIRMED)" in java.io.File("src/main/java/org/oceanlive/nova/nav/ui/NavigateScreen.kt").readText())
    }

    @Test fun statesUnitsAndNumbers() {
        for (s in 0..8) assertEquals("state $s", if (s in 2..4) Limit(65, true) else null, CarLimit.of("65", "1", "$s"))
        assertEquals(Limit(100, false), CarLimit.of("100", "0", "2")); assertEquals(Limit(100, false), CarLimit.of("100.0", "0.0", "3"))
        for (u in listOf("2", "-1", null, "x")) assertNull("unit $u", CarLimit.of("65", u, "2"))
        for (v in listOf("0", "4", "161", "254", "255", "-20", "62.5", null, "")) assertNull("limit $v", CarLimit.of(v, "1", "2"))
        assertNull(CarLimit.of("65", "1", null))
    }

    @Test fun inTheDriversUnit() {
        assertEquals("65", CarLimit.text(Limit(65, true), imperial = true)); assertEquals("50", CarLimit.text(Limit(50, false), imperial = false))
        assertEquals("105", CarLimit.text(Limit(65, true), imperial = false)); assertEquals("60", CarLimit.text(Limit(100, false), imperial = true)); assertEquals("30", CarLimit.text(Limit(50, false), imperial = true))
    }

    @Test fun whichOneIsShown() {
        assertEquals("the car's first", "65", CarLimit.shown(Limit(65, true), "55", true)); assertEquals("else the route's", "55", CarLimit.shown(null, "55", true)); assertNull(CarLimit.shown(null, null, true))
    }

    @Test fun anOldOneGoes() {
        fun says(l: String, s: String = "2") = mapOf(CarLimit.LIMIT to l, CarLimit.UNIT to "1", CarLimit.STATE to s)
        try {
            CarLimit.got(says("65"), 10_000); assertEquals(Limit(65, true), CarLimit.now.value)
            CarLimit.got(emptyMap(), 12_000); assertEquals("one answer missed", Limit(65, true), CarLimit.now.value)
            CarLimit.trim(15_000); assertEquals(Limit(65, true), CarLimit.now.value)
            CarLimit.trim(15_001); assertNull("older than 5 s", CarLimit.now.value)
            CarLimit.got(says("65"), 20_000); CarLimit.got(says("65", "1"), 22_000); assertNull("the car knows none now", CarLimit.now.value)
        } finally { CarLimit.trim(Long.MAX_VALUE) }
    }
}
