package org.oceanlive.nova.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothAudioTest {
    @Test fun findsTheBluetoothSource() {
        assertTrue(BluetoothAudio.looksBluetooth("source_bluetooth", "Phone"))
        assertTrue(BluetoothAudio.looksBluetooth("3", "Bluetooth Audio"))
        assertTrue(BluetoothAudio.looksBluetooth("BT", null))
        assertTrue(BluetoothAudio.looksBluetooth("a2dp_sink", ""))
        assertFalse(BluetoothAudio.looksBluetooth("usb_1", "USB"))
        assertFalse(BluetoothAudio.looksBluetooth("debt_songs", "Subtitles"))
    }
}
