package org.oceanlive.nova.icc

import android.content.Context
import android.hardware.usb.UsbDevice
import android.os.Bundle
import android.os.IBinder

/**
 * USB access without Android's "Allow access?" dialog. The ICC has no SystemUI, so UsbManager.requestPermission
 * never shows that dialog and never answers. The car's shell user holds MANAGE_USB, so Nova runs this class as
 * shell through the car's own ADB (LocalAdb) and grants a USB device to its own uid, the way a "Use by default"
 * tap would. Only on the ICC; a device on its own USB port, for Nova's uid only.
 *
 *   CLASSPATH=<Nova's APK> app_process /system/bin org.oceanlive.nova.icc.UsbGrant <uid> [device name]
 *
 * Hidden API (Android 8.1): IUsbManager.getDeviceList(Bundle) and grantDevicePermission(UsbDevice, int).
 */
object UsbGrant {
    @JvmStatic
    fun main(args: Array<String>) {
        val uid = args.getOrNull(0)?.toIntOrNull() ?: run { println("usage: UsbGrant <uid> [device]"); return }
        val only = args.getOrNull(1)
        try {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "usb") as IBinder
            val usb = Class.forName("android.hardware.usb.IUsbManager\$Stub").getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)
            val list = Bundle()
            usb.javaClass.getMethod("getDeviceList", Bundle::class.java).invoke(usb, list)
            val grant = usb.javaClass.getMethod("grantDevicePermission", UsbDevice::class.java, Int::class.javaPrimitiveType)
            var n = 0
            for (k in list.keySet()) {
                @Suppress("DEPRECATION") val d = list.getParcelable<UsbDevice>(k) ?: continue
                if (only != null && d.deviceName != only) continue
                grant.invoke(usb, d, uid); n++
                println("granted ${d.deviceName}")
            }
            println(if (n > 0) "ok $n" else "no device")
        } catch (e: Throwable) {
            println("failed: ${(e.cause ?: e).javaClass.simpleName}: ${(e.cause ?: e).message}")
        }
    }

    /** Pure: whether [name] is a USB device's name as Android gives it. Anything else never reaches the shell. */
    fun validName(name: String): Boolean = Regex("/dev/bus/usb/\\d{3}/\\d{3}").matches(name)

    /**
     * Pure: the shell command that grants [device] (or every device) to [uid], run from Nova's APK at [apk]. Refuses a
     * [device] that isn't a USB device's name.
     */
    fun command(apk: String, uid: Int, device: String?): String {
        require(device == null || validName(device)) { "not a USB device" }
        return "CLASSPATH=$apk app_process /system/bin ${UsbGrant::class.java.name} $uid" + (device?.let { " $it" } ?: "")
    }

    /** Grants [device] to Nova through the car's ADB. Blocking (seconds); false when the car's ADB isn't there. */
    fun grantToNova(context: Context, device: String): Boolean =
        !org.oceanlive.nova.Demo.hardwarePresent(context) &&                    // the Nova Box: Android's own dialog works
            grant(context, device, context.applicationInfo.uid, waitMs = 3_000).startsWith("ok")

    /**
     * Grants [device] to [uid] through the car's ADB; "ok", or why not. The car's adbd restarts for a few seconds
     * around USB changes (a phone plugged in), so this waits up to [waitMs] for it.
     */
    fun grant(context: Context, device: String, uid: Int, waitMs: Long): String {
        if (!validName(device)) return "not a USB device"
        val out = runCatching {
            LocalAdb.exec(command(context.applicationInfo.sourceDir, uid, device), 20_000, waitMs = waitMs)
        }.getOrElse { "adb: ${it.message}" }
        android.util.Log.i("UsbGrant", "grant $device to $uid: ${out.trim().take(200)}")
        return when {
            out.contains("ok ") -> "ok"
            out.contains("no device") -> "the device isn't attached"
            else -> out.trim().lines().lastOrNull()?.take(160) ?: "no answer"
        }
    }

    /** One interface of a USB device: its class, subclass and protocol, and its name if it has one. */
    data class Face(val cls: Int, val sub: Int = 0, val proto: Int = 0, val name: String? = null)

    /**
     * Pure: whether a device looks like a phone: Apple, Google's accessory mode, or one with a phone's own interface, as
     * an Android phone has before it switches to accessory mode: still image (6: MTP and PTP), an older phone's MTP
     * (vendor-specific, named "MTP") or ADB (0xff/0x42/1). Any other vendor-specific interface is not a phone (the
     * car's own MediaTek box, a CAN or serial adapter, a flashing dongle), nor are USB sticks (8), hubs (9), keyboards
     * (3) or sound cards (1).
     */
    fun looksLikePhone(vendorId: Int, productId: Int, faces: List<Face>): Boolean = when {
        vendorId == CAR_BOX_VID && productId == CAR_BOX_PID -> false
        autoGrant(vendorId, productId) -> true
        else -> faces.any { it.cls == 6 || (it.cls == 0xff && ((it.sub == 0x42 && it.proto == 1) || it.name?.contains("MTP") == true)) }
    }

    /** The car's own MediaTek box on its USB bus (auto2731-ivt). */
    private const val CAR_BOX_VID = 0x0e8d
    private const val CAR_BOX_PID = 0x2028

    /**
     * Pure: whether Driftwood grants a plugged-in device to CoastPlay by itself, without CoastPlay asking: an Apple
     * device (wired CarPlay) or a phone already in Google's accessory mode (Android Auto started). Not an Android phone
     * in its normal file-transfer (MTP) mode: CoastPlay with access would switch it into accessory mode for Android Auto,
     * and the phone's File transfer would stop working (greyed out on the phone, gone from the car's Files). Such a
     * phone is granted only when CoastPlay asks (UpdateBridge "grant_usb"), when the owner starts Android Auto there.
     */
    fun autoGrant(vendorId: Int, productId: Int): Boolean =
        vendorId == CoastPlayInstall.APPLE_VID || (vendorId == CoastPlayInstall.GOOGLE_VID && productId in CoastPlayInstall.AOA_PIDS)

    fun looksLikePhone(d: UsbDevice): Boolean = looksLikePhone(d.vendorId, d.productId, (0 until d.interfaceCount).map { n ->
        d.getInterface(n).let { Face(it.interfaceClass, it.interfaceSubclass, it.interfaceProtocol, runCatching { it.name }.getOrNull()) }
    })
}
