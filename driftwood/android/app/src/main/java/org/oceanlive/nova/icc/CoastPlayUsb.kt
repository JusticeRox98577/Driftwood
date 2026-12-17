package org.oceanlive.nova.icc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import java.util.concurrent.Executors

/**
 * Wired CarPlay and Android Auto in CoastPlay need USB access to the phone, and the ICC can't show Android's
 * "Allow access?" dialog (no SystemUI). So when an iPhone, or a phone already in Android Auto's accessory mode, is
 * plugged in (UsbGrant.autoGrant), Driftwood grants it to the installed CoastPlay through the car's ADB, without CoastPlay
 * having to ask. An Android phone in its normal file-transfer mode is not granted here: CoastPlay would switch it into
 * accessory mode and File transfer would stop working; CoastPlay asks for it (UpdateBridge "grant_usb") when the owner
 * starts Android Auto. Only a CoastPlay signed with its maintainer's certificate, only on the ICC.
 */
object CoastPlayUsb {
    private val work = Executors.newSingleThreadExecutor()
    private var receiver: BroadcastReceiver? = null

    fun start(context: Context) {
        if (receiver != null || org.oceanlive.nova.Demo.hardwarePresent(context)) return
        val app = context.applicationContext
        receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                @Suppress("DEPRECATION") val d = i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE) ?: return
                grantLater(app, d)
            }
        }
        app.registerReceiver(receiver, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED))
        // an iPhone (or a phone in accessory mode) already plugged in when Driftwood starts
        app.getSystemService(UsbManager::class.java)?.deviceList?.values?.forEach { grantLater(app, it) }
        // CoastPlay installed or updated some other way than through Nova (a test build by hand): it still needs
        // "display over other apps" for its drive window, or the car's lock covers it while driving
        packages = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val pkg = i.data?.schemeSpecificPart ?: return
                if (pkg in CoastPlaySwap.PACKAGES) permissionsLater(app, pkg)
            }
        }
        app.registerReceiver(packages, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REPLACED); addDataScheme("package")
        })
        CoastPlaySwap.installed(app.packageManager)?.let { permissionsLater(app, it) }
    }

    private var packages: BroadcastReceiver? = null

    /** Runtime permissions and the overlay for a maintainer-signed CoastPlay (CoastPlayInstall.grant). */
    private fun permissionsLater(context: Context, pkg: String) = work.execute {
        val uid = runCatching { context.packageManager.getApplicationInfo(pkg, 0).uid }.getOrNull() ?: return@execute
        if (!CarDataProvider.allowedUid(context.packageManager, uid)) return@execute
        CoastPlayInstall.grant(context, pkg)
        Log.i(TAG, "$pkg: permissions and overlay granted")
    }

    fun stop(context: Context) {
        receiver?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
        packages?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
        receiver = null; packages = null
    }

    private fun grantLater(context: Context, d: UsbDevice) {
        if (!UsbGrant.autoGrant(d.vendorId, d.productId)) return
        work.execute {
            val pm = context.packageManager
            val pkg = CoastPlaySwap.installed(pm) ?: return@execute
            val uid = runCatching { pm.getApplicationInfo(pkg, 0).uid }.getOrNull() ?: return@execute
            if (!CarDataProvider.allowedUid(pm, uid)) { Log.i(TAG, "$pkg isn't signed by its maintainer: no USB grant"); return@execute }
            // the car's adbd restarts for a few seconds after a plug-in: grant() waits for it
            Log.i(TAG, "${d.deviceName} (%04x:%04x) to $pkg: ".format(d.vendorId, d.productId) +
                UsbGrant.grant(context, d.deviceName, uid, waitMs = 15_000))
        }
    }

    private const val TAG = "CoastPlayUsb"
}
