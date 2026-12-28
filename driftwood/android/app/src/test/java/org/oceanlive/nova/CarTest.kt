package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.car.Signal
import org.oceanlive.nova.car.Signals
import org.oceanlive.nova.link.CanFrame
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle

class CarTest {
    private fun frame(id: Long, vararg b: Int) = CanFrame(0, 0, id, 0, ByteArray(b.size) { b[it].toByte() })

    @Test fun intelSignals() {
        // 16-bit little-endian at bit 8, 0.1 scale, -40 offset
        val s = Signal("temp", 0, 0x100, 8, 16, scale = 0.1, offset = -40.0, staleMs = 1_000)
        assertEquals(10.0, s.decode(frame(0x100, 0, 0xF4, 0x01, 0))!!, 1e-9) // 500 * 0.1 - 40
        assertNull(s.decode(frame(0x100, 0, 1)))
        // 4 bits at bit 4
        assertEquals(0xA.toDouble(), Signal("n", 0, 1, 4, 4, staleMs = 1_000).decode(frame(1, 0xA5))!!, 0.0)
        // signed 8 bit
        assertEquals(-2.0, Signal("s", 0, 1, 0, 8, signed = true, staleMs = 1_000).decode(frame(1, 0xFE))!!, 0.0)
    }

    @Test fun motorolaSignals() {
        // 16-bit big-endian, MSB at bit 7 of byte 0 (DBC start bit 7)
        assertEquals(0x1234.toDouble(), Signal("m", 0, 1, 7, 16, littleEndian = false, staleMs = 1_000).decode(frame(1, 0x12, 0x34))!!, 0.0)
        // 12 bits starting at bit 3 of byte 0: 0xB (low nibble of b0) then all of b1
        assertEquals(0xBCD.toDouble(), Signal("m", 0, 1, 3, 12, littleEndian = false, staleMs = 1_000).decode(frame(1, 0xAB, 0xCD))!!, 0.0)
    }

    @Test fun signalTable() {
        val t = Signals(listOf(Signal("a", 1, 0x10, 0, 8, staleMs = 1_000), Signal("b", 1, 0x10, 8, 8, staleMs = 1_000), Signal("c", 2, 0x20, 0, 8, staleMs = 1_000)))
        assertEquals(mapOf(1 to listOf(0x10L to 0x1FFFFFFFL), 2 to listOf(0x20L to 0x1FFFFFFFL)), t.filters)
        assertTrue(t.feed(listOf(CanFrame(1, 0, 0x10, 0, byteArrayOf(5, 6)))))
        assertFalse(t.feed(listOf(CanFrame(1, 0, 0x10, 0, byteArrayOf(5, 6)))))
        assertFalse(t.feed(listOf(CanFrame(2, 0, 0x10, 0, byteArrayOf(9))))) // wrong bus
        assertEquals(5.0, t["a"]!!, 0.0)
        assertEquals(6.0, t["b"]!!, 0.0)
        assertNull(t["c"])
    }

    @Test fun appsWaitForPark() {
        val parked = Vehicle(Gear.P, 0, true)
        val driving = Vehicle(Gear.D, 5000, true)
        assertTrue(Driving.mayOpen("com.google.android.youtube", parked))
        assertFalse(Driving.mayOpen("com.google.android.youtube", driving))
        assertFalse(Driving.mayOpen("com.google.android.youtube", null)) // no link: assume moving
        assertFalse(Driving.mayOpen("com.google.android.youtube", Vehicle(Gear.UNKNOWN, 0, true)))
        assertTrue(Driving.mayOpen("com.google.android.apps.maps", driving))
        assertTrue(Driving.mayOpen("com.coastplay", driving))
        assertTrue(Driving.mayOpen("com.coastplay.hudtest", driving))
    }
}
