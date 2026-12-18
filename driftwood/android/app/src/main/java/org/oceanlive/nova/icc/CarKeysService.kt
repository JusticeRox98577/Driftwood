package org.oceanlive.nova.icc

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * "Driftwood car keys": an accessibility service that only filters key events (canRequestFilterKeyEvents), so the
 * car's keys (icc/CarKeys.kt: the volume roller, the left scroll wheel, the wheel presses) work while another app
 * (Spotify, a map) is in front. It takes only the keys the owner's map gives an action (CarButtonsRunner.onKey,
 * CarKeys.decide) and passes every other key on untouched. It reads no screen content. Off until the owner turns it
 * on (Settings, Car buttons, or Android's Accessibility settings).
 */
class CarKeysService : AccessibilityService() {
    override fun onServiceConnected() { running = true }
    override fun onDestroy() { running = false; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (!down && event.action != KeyEvent.ACTION_UP) return false
        return runCatching { CarButtonsRunner.onKey(this, event.keyCode, down, event.repeatCount) }.getOrDefault(false)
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
