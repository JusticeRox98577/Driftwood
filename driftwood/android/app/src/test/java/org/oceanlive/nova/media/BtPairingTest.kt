package org.oceanlive.nova.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BtPairingTest {
    @Test fun pairingDone() {
        assertTrue(BtDevices.pairingDone(1_000, 61_000))
        assertFalse(BtDevices.pairingDone(0, 61_000))                  // not sent to Fisker's screen
        assertFalse(BtDevices.pairingDone(1_000, 1_000 + 11 * 60_000L)) // too long ago
    }

    @Test fun onlyPhonesAndPlayersTakeOverTheAudio() {
        assertTrue(BtDevices.playsAudio(0x0200, emptyList()))                                            // a phone
        assertTrue(BtDevices.playsAudio(0x0100, listOf("0000110A-0000-1000-8000-00805F9B34FB")))         // a laptop that plays
        assertFalse(BtDevices.playsAudio(0x1F00, listOf("00001101-0000-1000-8000-00805f9b34fb")))        // an OBD adapter
        assertFalse(BtDevices.playsAudio(0x0500, emptyList()))                                           // a keyboard, a gamepad
        assertFalse(BtDevices.playsAudio(null, emptyList()))
    }
}
