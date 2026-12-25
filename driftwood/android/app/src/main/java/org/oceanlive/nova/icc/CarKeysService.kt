package org.oceanlive.nova.icc

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * "Driftwood car keys": an accessibility service that only filters key events (canRequestFilterKeyEvents). It is not
 * what makes the car's keys work over other apps: that is the car's log (icc/CarKeyLog.kt). An accessibility key filter
 * (Android 8.1) only sees keys from a real input device, a keypad plugged into the USB port say; the car's own keys
 * (287/288 ...) are injected by the car's CarInputService ("HK event received") and go straight to the focused window,
 * past this filter.
 *
 * It takes only the keys the owner's map gives an action (CarButtonsRunner.onKey, CarKeys.decide) and passes every other
 * key on untouched. It reads no screen content. Off until the owner turns it on (Settings, Car buttons, or Android's
 * Accessibility settings).
 */
class CarKeysService : AccessibilityService() {
    override fun onServiceConnected() {
        running = true
        // key filtering asked for here too, not only in res/xml/car_keys_service.xml (flagRequestFilterKeyEvents)
        runCatching {
            serviceInfo = serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS }
        }.onFailure { CarButtonsRunner.keyLog("car keys service: key filtering not set: $it") }
        CarButtonsRunner.keyLog("car keys service connected (flags ${runCatching { serviceInfo.flags }.getOrNull()})")
    }
    override fun onDestroy() { running = false; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (!down && event.action != KeyEvent.ACTION_UP) return false
        return runCatching { CarButtonsRunner.onKey(this, event.keyCode, down, event.repeatCount, "car keys service", event.eventTime) }
            .onFailure { CarButtonsRunner.keyLog("car keys service: key ${event.keyCode} failed: $it") }.getOrDefault(false)
    }

    companion object {
        @Volatile private var running = false
        fun isRunning() = running

        /** Pure: whether Android's enabled list ([list]) holds this service of [pkg]. */
        fun inList(list: String?, pkg: String): Boolean = list.orEmpty().split(':').any {
            val s = it.trim()
            s.equals("$pkg/${CarKeysService::class.java.name}", true) || s.equals("$pkg/.icc.CarKeysService", true)
        }

        /** Pure: [list] with this service added (once), keeping every other service. */
        fun withService(list: String?, pkg: String): String {
            if (inList(list, pkg)) return list.orEmpty()
            val me = "$pkg/${CarKeysService::class.java.name}"
            return listOf(list.orEmpty(), me).filter { it.isNotBlank() }.joinToString(":")
        }

        fun switchedOn(c: Context): Boolean =
            inList(Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), c.packageName)

        /** Turns it on through the car's ADB (as Setup does for the floating buttons). Null when it worked, else why not. */
        fun turnOn(c: Context): String? {
            if (!Setup.adbWorks()) return "The car's ADB didn't answer. Use \"Open Android's settings\" instead."
            val now = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            runCatching {
                LocalAdb.exec(Setup.putServicesCommand(withService(now, c.packageName)), 15_000)
                LocalAdb.exec("settings put secure accessibility_enabled 1", 15_000)
            }.onFailure { return it.message ?: "Couldn't switch it on." }
            Thread.sleep(800)
            return if (switchedOn(c)) null else "Android didn't take it. Use \"Open Android's settings\" instead."
        }

        fun openSettings(c: Context) = runCatching {
            c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }
}
