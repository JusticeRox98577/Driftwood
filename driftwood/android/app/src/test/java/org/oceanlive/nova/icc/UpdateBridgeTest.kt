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

    /** The phone gets this car's hash, from the owner's build only; the owner key never. */
    @Test fun theDeviceIdIsTheOwnersBuildsOnlyAndTheKeyIsNeverGiven() {
        // the same pair as in the server's tests (hardware/test/releases.test.ts, DEVICE_VECTOR)
        val hash = "7ab343a560d05250416214163ca7b7ee17369153dc343ea6d25e7a1b9a125ef6"
        assertEquals(hash, org.oceanlive.nova.update.deviceHash("0123456789abcdef"))
        assertEquals(hash, UpdateBridge.deviceIdFor("app-icc", hash))
        for (t in listOf("app-icc-public", "app", "")) assertNull(t, UpdateBridge.deviceIdFor(t, hash))
        for (bad in listOf("", "xyz", hash.drop(1), hash.uppercase())) assertNull(bad, UpdateBridge.deviceIdFor("app-icc", bad))
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc/UpdateBridge.kt").readText()
        assertFalse(src.contains("NOVA_OWNER_KEY") || src.contains("OWNER_KEY_HEADER") || src.contains("ownerKeyHeaders"))
        assertFalse(src.substringAfter("private fun info(").substringBefore("private fun install(").contains("Log."))
        val call = src.substringAfter("override fun call(").substringBefore("private fun info(")
        assertTrue(call.indexOf("callerPackage(ctx.packageManager, Binder.getCallingUid())") in 0 until call.indexOf("\"info\" -> info(ctx)"))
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

    @Test fun phonesByTheirInterfacesNotByAnyVendorOne() {
        val vendor = UsbGrant.Face(0xff)
        assertTrue(UsbGrant.looksLikePhone(0x05ac, 0x12a8, listOf(vendor)))                             // an iPhone
        assertTrue(UsbGrant.looksLikePhone(0x04e8, 0x6860, listOf(UsbGrant.Face(6, 1, 1), vendor)))     // a Samsung in MTP mode
        assertTrue(UsbGrant.looksLikePhone(0x2a70, 0x9011, listOf(UsbGrant.Face(0xff, 0x42, 1))))       // a phone with only ADB
        assertTrue(UsbGrant.looksLikePhone(0x1004, 0x631c, listOf(UsbGrant.Face(0xff, 0xff, 0, "MTP")))) // an older phone's MTP
        assertFalse(UsbGrant.looksLikePhone(0x0781, 0x5581, listOf(UsbGrant.Face(8, 6, 0x50))))         // a USB stick
        assertFalse(UsbGrant.looksLikePhone(0x046d, 0xc31c, listOf(UsbGrant.Face(3))))                  // a keyboard
        assertFalse(UsbGrant.looksLikePhone(0x1a86, 0x7523, listOf(vendor)))                            // a serial / CAN adapter
        assertFalse(UsbGrant.looksLikePhone(0x18d1, 0x9999, listOf(vendor)))                            // Google's vendor id alone
        assertFalse(UsbGrant.looksLikePhone(0x0e8d, 0x2028, listOf(UsbGrant.Face(0xff, 0x42, 1))))      // the car's own MediaTek box
    }

    /** A stream that sends [first] and then nothing more, until it is closed. */
    private class Stalls(first: ByteArray) : java.io.InputStream() {
        private val head = java.io.ByteArrayInputStream(first)
        private val closed = java.util.concurrent.CountDownLatch(1)
        override fun read(): Int = head.read().let { if (it >= 0) it else { closed.await(); throw java.io.IOException("closed") } }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            head.read(b, off, len).let { if (it > 0) it else { closed.await(); throw java.io.IOException("closed") } }
        override fun close() { closed.countDown() }
    }

    @Test fun copiesWithItsHashAndEndsACallerThatSendsNothingMore() {
        val f = java.io.File.createTempFile("relay", ".apk")
        try {
            assertEquals(3L to "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                UpdateBridge.copyStream("abc".byteInputStream(), f))
            assertEquals("abc", f.readText())
            val at = System.nanoTime()
            val e = runCatching { UpdateBridge.copyStream(Stalls("abc".toByteArray()), f, deadlineMs = 200) }.exceptionOrNull()
            assertEquals("too slow", UpdateBridge.copyFailure(e!!))
            assertTrue((System.nanoTime() - at) / 1_000_000 < 10_000)
        } finally { f.delete() }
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
        assertTrue(UsbGrant.looksLikePhone(0x18d1, 0x4ee1, listOf(UsbGrant.Face(6, 1, 1))))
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

    /** A broadcast doesn't say who sent it: Fisker's screen is asked for only through call(), whose caller Android names. */
    @Test fun fiskersScreenIsAskedOnlyThroughTheCheckedCall() {
        assertEquals("ok" to "", UpdateBridge.showFiskerAnswer(true))
        assertEquals("failed", UpdateBridge.showFiskerAnswer(false).first)
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc")
        val call = java.io.File(src, "UpdateBridge.kt").readText().substringAfter("override fun call(").substringBefore("private fun info(")
        val check = call.indexOf("callerPackage(ctx.packageManager, Binder.getCallingUid())")
        assertTrue("the caller is checked before the method is looked at", check in 0 until call.indexOf("\"show_fisker\""))
        for (f in src.walk().filter { it.extension == "kt" }) assertFalse(f.name, f.readText().contains("action.SHOW_FISKER"))
    }

    /** "Back to Nova" from inside CoastPlay: the checked call, and the broadcast the CoastPlay versions already out still send. */
    @Test fun backToNovaByTheCheckedCallAndStillByTheBroadcast() {
        assertEquals("ok" to "", UpdateBridge.showNovaAnswer(true))
        assertEquals("failed", UpdateBridge.showNovaAnswer(false).first)
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc")
        val call = java.io.File(src, "UpdateBridge.kt").readText().substringAfter("override fun call(").substringBefore("private fun info(")
        val check = call.indexOf("callerPackage(ctx.packageManager, Binder.getCallingUid())")
        assertTrue(check in 0 until call.indexOf("\"show_nova\""))
        assertEquals("org.oceanlive.nova.action.SHOW_NOVA", CoastPlaySwap.SHOW_NOVA)
        assertTrue(java.io.File(src, "BackButtonService.kt").readText().contains("android.content.IntentFilter(CoastPlaySwap.SHOW_NOVA)"))
    }

    /** CoastPlay's window goes also when CoastPlay put it up without being asked: HIDE goes to it whenever it asks for Fisker's screen. */
    @Test fun coastPlayAlwaysGetsHideWhenItAsksForFiskersScreen() {
        val src = java.io.File("src/main/java/org/oceanlive/nova/icc")
        assertTrue(java.io.File(src, "UpdateBridge.kt").readText().contains("BackButtonService.showFisker(askedBy = caller)"))
        val open = java.io.File(src, "BackButtonService.kt").readText()
            .substringAfter("private fun openFisker(askedBy: String? = null) {").substringBefore("\n    }\n")
        val hide = open.indexOf("if (askedBy != null) sendHide(askedBy)")
        assertTrue("HIDE, before Fisker's app opens", hide in 0 until open.indexOf("startMain(i)"))
        val reverse = open.indexOf("if (reversing() && (askedBy != null || coastPackage() != null)) {")
        assertTrue("HIDE at once, Fisker's app once out of Reverse", reverse in hide until open.indexOf("startMain(i)"))
        // after "nothing changed" (no Fisker launcher), where CoastPlay keeps its window and opens Fisker's app its own way
        assertTrue(hide > open.indexOf("return\n"))
    }
}
