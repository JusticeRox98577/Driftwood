package org.oceanlive.nova.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleScanTest {
    @Test fun everyScanCommandIsARead() {
        for (req in Obd.moduleScanAddresses()) {
            assertTrue(ReadOnly.allowed("ATSH" + Integer.toHexString(req).uppercase()))
            assertTrue(ReadOnly.allowed("ATCRA" + Integer.toHexString(req + 8).uppercase()))
        }
        for (did in listOf("F190", "F197", "F187", "F195", "F189")) assertTrue(ReadOnly.allowed("22$did"))
    }

    @Test fun addressesStayIn11Bit() {
        val a = Obd.moduleScanAddresses()
        assertEquals(0x700, a.first()); assertEquals(0x7F7, a.last())
        assertTrue(a.all { it + 8 <= 0x7FF })
    }

    @Test fun asciiOfKeepsText() {
        assertEquals("ECC", Obd.asciiOf(listOf(0x45, 0x43, 0x43, 0x00)))
        assertNull(Obd.asciiOf(listOf(0x00, 0xFF)))
    }
}
