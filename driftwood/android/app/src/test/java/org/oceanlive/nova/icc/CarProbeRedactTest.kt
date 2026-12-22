package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The probe's report on its way out: nothing that identifies the car (all values here are made up). */
class CarProbeRedactTest {
    @Test fun vinsSerialsAndHardwareAddressesAreCut() {
        val vin = "ZZZ" + "1A2B3C4D5E" + "6789"
        val out = CarProbe.redact("vin=$vin\nro.serialno=ABCD12345678\n[ro.boot.serialno]: [ZX9Y8W7V6U]\nwlan0 02:00:5e:10:ab:cd up\nmodel: Ocean ICC")
        assertFalse(vin in out)
        assertFalse("ABCD12345678" in out)
        assertFalse("ZX9Y8W7V6U" in out)
        assertFalse("02:00:5e:10:ab" in out)
        assertTrue("…6789" in out && "…5678" in out && "…W7V6U".takeLast(4) in out && "…cd" in out)
        assertTrue("model: Ocean ICC" in out)
        assertEquals("nothing private", CarProbe.redact("nothing private"))
    }
}
