package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which radio signs stand in the header, and what gives way first (ui/HeaderRadios.kt). */
class HeaderRadiosTest {
    private fun of(wifi: Int?, bluetooth: Boolean?, bars: Int? = null, network: String? = null, wifiOff: Boolean = false, bluetoothOff: Boolean = false, carWifi: Int? = null) =
        HeaderSigns.of(StockRadios(wifi, bluetooth, bars, network, wifiOff, bluetoothOff, carWifi))

    @Test fun `the same rules as Stock's status bar`() {
        assertEquals(HeaderSigns(4, "4G", 3, false, true), of(3, false, 4, "4G"))
        // no Wi-Fi: the mobile signal alone, also a weak one, and none
        assertEquals(HeaderSigns(3, "4G", null, false, true), of(0, true, 3, "4G"))
        assertEquals(HeaderSigns(2, "5G", null, false, true), of(null, true, 2, "5G", wifiOff = true))
        assertEquals(HeaderSigns(0, null, null, false, true), of(0, true, 0, "4G"))
        // a Wi-Fi that works hides a mobile signal that isn't there; the car's own Wi-Fi counts
        assertEquals(HeaderSigns(null, null, 3, false, true), of(3, false, 0, "4G"))
        assertEquals(HeaderSigns(null, null, 2, false, true), of(0, false, 0, null, carWifi = 2))
    }

    @Test fun `off is faint, unknown is nothing`() {
        assertEquals(HeaderSigns(null, null, 0, true, true), of(null, null, wifiOff = true, bluetoothOff = true))
        assertEquals(HeaderSigns(null, null, 0, false, false), of(0, null))
        assertEquals(0, of(null, null).fields)
        assertNull(HeaderSigns.fit(of(null, null), 1000, 48, 0))
    }

    @Test fun `the word goes first, then the mobile signal, then Bluetooth and Wi-Fi`() {
        val all = of(3, true, 4, "4G")
        fun at(room: Int) = HeaderSigns.fit(all, room, field = 48, word = 20)
        assertEquals(all, at(164))
        assertEquals(all.copy(word = null), at(163)); assertEquals(all.copy(word = null), at(144))
        assertEquals(all.copy(word = null, bars = null), at(143)); assertEquals(all.copy(word = null, bars = null), at(96))
        assertEquals(all.copy(word = null, bars = null, bluetooth = false), at(95))
        assertNull(at(47)); assertNull(at(-30))
        for (room in -10..200) at(room)?.let { assertTrue("$room", it.fields * 48 + (if (it.word != null) 20 else 0) <= room) }
    }

    @Test fun `said as on Stock`() {
        assertEquals("Wi-Fi is off", StockStatus.wifiWords(StockRadios(null, null, wifiOff = true)))
        assertEquals("Wi-Fi, 3 of 4", StockStatus.wifiWords(StockRadios(3, null)))
        assertEquals(StockStatus.CAR_WIFI, StockStatus.wifiWords(StockRadios(0, null, carWifi = 2)))
        assertEquals(listOf("Bluetooth, a phone is connected", "Bluetooth on", "Bluetooth is off"), listOf(true, false, null).map { StockStatus.bluetoothWords(it) })
    }

    @Test fun `a sheet asked for the phones opens with them`() {
        val c = QsController(); c.openPhones()
        assertTrue(c.open); assertTrue(c.phones)
    }
}
