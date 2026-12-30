package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.media.BtDevices.Device
import org.oceanlive.nova.media.BtKind
import org.oceanlive.nova.media.CoastPlayPhones.Known
import org.oceanlive.nova.ui.StockInternet.Over

class StockDropdownTest {
    private fun phone(name: String, audio: Boolean = false, calls: Boolean = false) = Device(name, name, audio, true, calls = calls)

    @Test fun oneAtATime() {
        val bar = StockBar()
        bar.toggle(StockDrop.BLUETOOTH); assertEquals(StockDrop.BLUETOOTH, bar.open)
        bar.toggle(StockDrop.CONNECTION); assertEquals(StockDrop.CONNECTION, bar.open)
        bar.toggle(StockDrop.CONNECTION); assertNull(bar.open)
    }

    @Test fun thePhonesInWords() {
        assertEquals("No paired phones yet.", BtWords.summary(emptyList()))
        assertEquals("No phone connected", BtWords.summary(listOf(phone("A"))))
        assertEquals("Connected to A, C", BtWords.summary(listOf(phone("A", audio = true), phone("B"), phone("C", calls = true))))
        assertEquals(listOf("Music and calls", "Music only", "Calls only", "Paired"),
            listOf(phone("A", true, true), phone("A", true), phone("A", calls = true), phone("A")).map { BtWords.state(it) })
        assertEquals("iPhone 17 Pro · iOS 27.2 · Paired", BtWords.line("iPhone 17 Pro · iOS 27.2", "Paired"))
        assertEquals("Paired", BtWords.line("", "Paired")); assertEquals("Paired", BtWords.line(null, "Paired"))
    }

    @Test fun coastPlaysWordGoesFirst() {
        val d = phone("A").copy(kind = BtKind.ANDROID)
        assertEquals(BtKind.IPHONE, BtWords.kind(d, Known(BtKind.IPHONE, "")))
        assertEquals(BtKind.ANDROID, BtWords.kind(d, Known(null, "Tablet"))); assertEquals(BtKind.ANDROID, BtWords.kind(d, null))
    }

    @Test fun theConnectionInWords() {
        assertEquals("Not connected", StockInternet().words)
        assertEquals("Connected over Wi-Fi", StockInternet("Harbor", Over.WIFI, true).words)
        assertEquals("Connected over the mobile network", StockInternet(null, Over.MOBILE, true).words)
        assertEquals("Connected, but no internet", StockInternet("Harbor", Over.WIFI, false).words)
        assertEquals("Off", StockInternet.wifi(null, null)); assertEquals("On, not connected", StockInternet.wifi(0, "Harbor"))
        assertEquals("Harbor", StockInternet.wifi(3, "Harbor")); assertEquals("the name is hidden from us", "Connected", StockInternet.wifi(3, null))
    }
}
