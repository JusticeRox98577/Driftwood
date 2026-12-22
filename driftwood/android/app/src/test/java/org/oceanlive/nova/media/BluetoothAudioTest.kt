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

    @Test fun looksForThePhoneAgainLessAndLessOften() {
        val waits = generateSequence(0) { it + 1 }.map { BluetoothAudio.retryDelayMs(it) }.takeWhile { it != null }.map { it!! }.toList()
        assertTrue(waits.isNotEmpty() && waits == waits.sorted())
        assertTrue(waits.sum() >= 60_000)          // a phone usually takes 10-30 s to connect
        assertTrue(waits.size < 20)                // and it ends
    }
}
