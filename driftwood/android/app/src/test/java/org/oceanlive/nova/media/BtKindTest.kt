package org.oceanlive.nova.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BtKindTest {
    private val phone = 0x0200

    @Test fun whatBluetoothTells() {
        assertEquals(BtKind.IPHONE, BtKind.of("Sam", phone, listOf("0000110A-0000-1000-8000-00805F9B34FB", "00000000-DECA-FADE-DECA-DEAFDECACAFE")))
        assertEquals(BtKind.IPHONE, BtKind.of("Sam's iPhone", phone, emptyList()))
        assertEquals(BtKind.ANDROID, BtKind.of("Pixel 9", phone, emptyList()))
        assertEquals(BtKind.ANDROID, BtKind.of("Sam's Galaxy S25", null, emptyList()))
    }

    @Test fun aPlainPhoneInDoubt() {
        for (name in listOf("Sam", "", "Motown", "Pixels")) assertEquals(name, BtKind.PHONE, BtKind.of(name, phone, emptyList()))
        for (major in listOf(null, 0x0000, 0x1F00)) assertEquals(BtKind.PHONE, BtKind.of("Sam", major, emptyList()))
    }

    @Test fun aScreenInTheCarIsNoPhone() {
        assertEquals(BtKind.PULSE, BtKind.of("Pulse-1234", phone, emptyList()))
        assertEquals("by its address, whatever its name", BtKind.PULSE, BtKind.of("Device4837", phone, emptyList(), "ca:b5:74:00:00:01"))
        assertEquals("the one it makes itself", BtKind.PULSE, BtKind.of("Device4837", phone, emptyList(), "22:22:01:02:03:00"))
        for (other in listOf("CA:B5:75:00:00:01", "22:22:01:02:03:04", "22:23:01:02:03:00", ""))
            assertEquals(other, BtKind.PHONE, BtKind.of("Device4837", phone, emptyList(), other))
        assertEquals(BtKind.UNIT, BtKind.of("My car", 0x0400, emptyList()))
        assertEquals("by its class, whatever its name", BtKind.UNIT, BtKind.of("Galaxy Buds", 0x0400, emptyList()))
        assertEquals(BtKind.PHONE, BtKind.of("Impulse", phone, emptyList()))
    }

    @Test fun whatCoastPlayTells() {
        assertEquals(CoastPlayPhones.Known(BtKind.IPHONE, "iPhone 17 Pro · iOS 27.2"), CoastPlayPhones.known("iphone", " iPhone 17 Pro · iOS 27.2\n"))
        assertEquals(CoastPlayPhones.Known(BtKind.ANDROID, ""), CoastPlayPhones.known("android", null))
        assertEquals("a newer word", CoastPlayPhones.Known(null, "Tablet"), CoastPlayPhones.known("tablet", "Tablet"))
        assertNull(CoastPlayPhones.known("tablet", "")); assertNull(CoastPlayPhones.known(null, null))
    }

    @Test fun whoIsAskedFor() {
        assertEquals(listOf("a", "b"), CoastPlayPhones.asked(listOf("a", "", "b", "a")))
        assertEquals(CoastPlayPhones.MOST, CoastPlayPhones.asked((1..50).map { "$it" }).size)
    }
}
