package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.oceanlive.nova.link.Gear as G

class UpdateBridgeTest {
    private val own = "b291a3d8389cf9b05338a49ce4774bf80caf3141aa91cea52ec63038569c2cdd"

    @Test fun fileChecks() {
        assertNull(UpdateBridge.checkFile(10, "ABCD", 10, "abcd"))
        assertNull(UpdateBridge.checkFile(10, "abcd", -1, "abcd"))
        assertEquals("size 9, expected 10", UpdateBridge.checkFile(9, "abcd", 10, "abcd"))
        assertEquals("sha256 doesn't match", UpdateBridge.checkFile(10, "abce", 10, "abcd"))
    }

    @Test fun sizeAndCopyReasons() {
        assertNull(UpdateBridge.sizeRefusal(-1))
        assertNull(UpdateBridge.sizeRefusal(70_393_705))                 // Nova's ICC APK, above the old 64 MB cap
        assertNull(UpdateBridge.sizeRefusal(UpdateBridge.MAX_BYTES))
        assertEquals("larger than 200 MB", UpdateBridge.sizeRefusal(UpdateBridge.MAX_BYTES + 1))
        assertEquals("larger than 200 MB", UpdateBridge.copyFailure(IllegalStateException(UpdateBridge.TOO_LARGE)))
        assertEquals("too slow", UpdateBridge.copyFailure(IllegalStateException("too slow")))
        assertEquals("No space left on device", UpdateBridge.copyFailure(java.io.IOException("No space left on device")))
        assertTrue(UpdateBridge.copyFailure(SecurityException("Permission Denial")).contains("grant Driftwood read access"))
        assertEquals("NullPointerException", UpdateBridge.copyFailure(NullPointerException()))
    }

    @Test fun apkChecks() {
        val nova = "org.oceanlive.nova"
        assertNull(UpdateBridge.checkApk(nova, 101053, listOf(own), nova, 101052, own))
        assertEquals("not an Android app", UpdateBridge.checkApk(null, 0, emptyList(), nova, 1, own))
        assertEquals("the file is com.evil, not Driftwood", UpdateBridge.checkApk("com.evil", 9, listOf(own), nova, 1, own))
        assertTrue(UpdateBridge.checkApk(nova, 101052, listOf(own), nova, 101052, own)!!.startsWith("not newer"))
        assertEquals("signed with another key than this Driftwood", UpdateBridge.checkApk(nova, 9, listOf("00"), nova, 1, own))
        assertEquals("signed with another key than this Driftwood", UpdateBridge.checkApk(nova, 9, listOf(own, "00"), nova, 1, own))
    }

    @Test fun notNow() {
        assertNull(UpdateBridge.notNowOf(G.P, 0, inCall = false))
        // an unknown gear (this ICC may never read P) is allowed when the car isn't moving
        assertNull(UpdateBridge.notNowOf(G.UNKNOWN, 0, inCall = false))
        assertNull(UpdateBridge.notNowOf(null, null, inCall = false))
        // never while driving: a known drive gear, or a speed read
        for (g in listOf(G.D, G.R, G.N)) assertTrue("$g", UpdateBridge.notNowOf(g, 0, inCall = false)!!.startsWith("driving"))
        assertTrue(UpdateBridge.notNowOf(G.UNKNOWN, 250, inCall = false)!!.startsWith("driving"))
        assertTrue(UpdateBridge.notNowOf(G.P, 250, inCall = false)!!.startsWith("driving"))
        assertEquals("during a call", UpdateBridge.notNowOf(G.P, 0, inCall = true))
        assertEquals("during a call", UpdateBridge.notNowOf(null, null, inCall = true))
    }

    @Test fun uriAndPending() {
        assertNull(UpdateBridge.uriRefusal("content", "com.coastplay", "com.coastplay"))
        assertEquals("the uri must be content://", UpdateBridge.uriRefusal("file", null, "com.coastplay"))
        assertEquals("the uri must be served by com.coastplay", UpdateBridge.uriRefusal("content", "com.other", "com.coastplay"))
        assertTrue(UpdateBridge.pendingFresh("com.coastplay", 1000, 2000))
        assertFalse(UpdateBridge.pendingFresh("com.coastplay", 0, UpdateBridge.PENDING_MS + 1))
        assertFalse(UpdateBridge.pendingFresh(null, 1000, 2000))
    }

    @Test fun usbGrantCommand() {
        assertEquals("CLASSPATH=/data/app/nova/base.apk app_process /system/bin org.oceanlive.nova.icc.UsbGrant 10123 /dev/bus/usb/001/002",
            UsbGrant.command("/data/app/nova/base.apk", 10123, "/dev/bus/usb/001/002"))
    }

    @Test fun phoneVendors() {
        assertTrue(UsbGrant.phoneVendor(0x05ac)); assertTrue(UsbGrant.phoneVendor(0x18d1))
        assertFalse(UsbGrant.phoneVendor(0x0781))
        assertTrue(UsbGrant.looksLikePhone(0x04e8, listOf(6, 0xff)))      // a Samsung in MTP mode
        assertFalse(UsbGrant.looksLikePhone(0x0781, listOf(8)))            // a USB stick
        assertFalse(UsbGrant.looksLikePhone(0x046d, listOf(3)))            // a keyboard
    }

    @Test fun onlyIPhonesAndAccessoryModePhonesAreGrantedWithoutAsking() {
        assertTrue(UsbGrant.autoGrant(0x05ac, 0x12a8))                      // an iPhone: wired CarPlay
        assertTrue(UsbGrant.autoGrant(0x18d1, 0x2d00))                      // already in accessory mode (Android Auto)
        assertTrue(UsbGrant.autoGrant(0x18d1, 0x2d01))
        // Android phones in File transfer (MTP) stay theirs: CoastPlay asks (grant_usb) when Android Auto starts
        assertFalse(UsbGrant.autoGrant(0x04e8, 0x6860))                     // a Samsung in MTP mode
        assertFalse(UsbGrant.autoGrant(0x18d1, 0x4ee1))                     // a Pixel in MTP mode
        assertFalse(UsbGrant.autoGrant(0x18d1, 0x4ee7))                     // a Pixel with USB debugging
        assertFalse(UsbGrant.autoGrant(0x0e8d, 0x2028))                     // the car's own MediaTek box
        assertFalse(UsbGrant.autoGrant(0x0781, 0x5581))                     // a USB stick
        // CoastPlay may still ask for an MTP phone itself
        assertTrue(UsbGrant.looksLikePhone(0x18d1, listOf(6, 0xff)))
    }

    @Test fun anUnknownGearIsNotAKnownCarState() {
        assertTrue(UpdateBridge.gearKnown(org.oceanlive.nova.link.Gear.P))
        assertTrue(UpdateBridge.gearKnown(org.oceanlive.nova.link.Gear.D))
        assertFalse(UpdateBridge.gearKnown(org.oceanlive.nova.link.Gear.UNKNOWN))
        assertFalse(UpdateBridge.gearKnown(null))
    }

    @Test fun onlyUsbDeviceNamesReachTheShell() {
        assertTrue(UsbGrant.validName("/dev/bus/usb/001/002"))
        for (bad in listOf("", "x", "/dev/bus/usb/001/002; id", "/dev/bus/usb/001/002\n", "/dev/bus/usb/001/$(id)", "x; pm grant evil p; echo ok x")) {
            assertFalse(bad, UsbGrant.validName(bad))
            assertTrue(bad, runCatching { UsbGrant.command("/a.apk", 1, bad) }.isFailure)
        }
    }
}
