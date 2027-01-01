package org.oceanlive.nova.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.icc.Wifi
import org.oceanlive.nova.media.BtDevices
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
        assertEquals(listOf("Connected", "Connected", "Connected", "Paired"),
            listOf(phone("A", true, true), phone("A", true), phone("A", calls = true), phone("A")).map { BtWords.state(it) })
        assertEquals("iPhone 17 Pro · iOS 27.2", BtWords.line("iPhone 17 Pro · iOS 27.2", "Paired"))
        assertEquals("Paired", BtWords.line("", "Paired")); assertEquals("Paired", BtWords.line(null, "Paired"))
    }

    @Test fun coastPlaysWordGoesFirst() {
        val d = phone("A").copy(kind = BtKind.ANDROID)
        assertEquals(BtKind.IPHONE, BtWords.kind(d, Known(BtKind.IPHONE, "")))
        assertEquals(BtKind.ANDROID, BtWords.kind(d, Known(null, "Tablet"))); assertEquals(BtKind.ANDROID, BtWords.kind(d, null))
    }

    @Test fun theConnectionInWords() {
        assertEquals("Not connected", StockInternet().words)
        assertEquals("Connected over Wi-Fi", StockInternet(null, Over.WIFI, true).words)
        assertEquals("Connected over the mobile network", StockInternet(null, Over.MOBILE, true).words)
        assertEquals("No internet", StockInternet(null, Over.WIFI, false).words)
        assertEquals("Online through the car", StockInternet(null, Over.OTHER, true).words)
    }

    @Test fun whatIsWorthKnowingAboutTheWifi() {
        assertEquals("5GHz · Strong · 433Mbps", StockInternet.details(Wifi.Link("Harbor", 5180, 433), 4))
        assertEquals("2.4GHz · Weak", StockInternet.details(Wifi.Link(null, 2412, null), 1))
        assertEquals("", StockInternet.details(Wifi.Link("Harbor", null, null), null))
        assertEquals(listOf(null, null, "Weak", "Good", "Strong", "Strong"), listOf(null, 0, 1, 2, 3, 4).map { StockInternet.strength(it) })
        assertEquals(listOf("2.4GHz", "2.4GHz", "5GHz", "5GHz", "6GHz", "6GHz", null, null), listOf(2412, 2484, 5180, 5885, 5955, 7115, 900, null).map { Wifi.band(it) })
    }

    /** Lit: connected for it; faint: it could be; absent: the phone has none. */
    @Test fun whatAPhoneIsSetUpFor() {
        fun signs(d: Device) = BtWords.uses(d).map { it.words }
        assertEquals(listOf("Calls, connected", "Music, not connected"), signs(phone("A", calls = true)))
        assertEquals(listOf("Music, connected"), signs(phone("A", audio = true).copy(canCall = false)))
        assertEquals(emptyList<String>(), signs(phone("A").copy(canCall = false, canPlay = false)))
        assertTrue("its services aren't known", BtDevices.offers(emptyList(), BtDevices.CALLS))
        val phone = listOf("0000111F-0000-1000-8000-00805F9B34FB")
        assertTrue(BtDevices.offers(phone, BtDevices.CALLS)); assertFalse(BtDevices.offers(phone, BtDevices.MUSIC))
    }

    @Test fun askedFirstWhenSomethingWouldBeCut() {
        assertNull(StockAsk.bluetoothOff(emptyList(), session = false)); assertNull(StockAsk.wifiOff(false)); assertNull(StockAsk.wifiOn(false))
        assertEquals(StockAsk("This disconnects A, B.", false), StockAsk.bluetoothOff(listOf("A", "B"), session = true))
        assertEquals("CoastPlay is in use and may stop.", StockAsk.bluetoothOff(emptyList(), session = true)!!.words)
        assertEquals(StockAsk("This stops the car's hotspot.", true), StockAsk.wifiOn(true))
        for (on in listOf(true, false)) { assertNull(StockAsk.hotspot(on, session = false)); assertEquals(StockAsk("CoastPlay is in use and may stop.", on, hotspot = true), StockAsk.hotspot(on, session = true)) }
        val bar = StockBar().apply { open = StockDrop.BLUETOOTH; ask = StockAsk.wifiOn(true) }
        bar.toggle(StockDrop.CONNECTION); assertNull("a question goes with its card", bar.ask)
    }

    /** The switch waits for the real state, and goes back when the car refuses. */
    @Test fun theSwitchTellsTheTruth() {
        val asked = StockFlip(true).asked(false)
        assertEquals(StockFlip(true, want = false), asked.read(true))
        assertEquals(StockFlip(false), asked.read(false))
        val back = asked.read(true, last = true); assertEquals(StockFlip(true, refused = true), back)
        assertTrue(back.read(true).refused); assertFalse("switched elsewhere since", back.read(false).refused)
        assertFalse(back.asked(false).refused)
    }
}
