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
}
