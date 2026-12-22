package org.oceanlive.nova.cast

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/**
 * On the AI box: plays the ICC's taps and swipes on the box's screen (Android's gesture API for accessibility
 * services). The owner switches it on once (Settings, Accessibility, "Nova Link touch"). It reads nothing.
 */
class CastTouchService : AccessibilityService() {
    private var path: Path? = null
    private var downAt = 0L

    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** One touch from the ICC, as 0..1 of the box's [picture] (its size as encoded). A whole stroke is played when the finger lifts. */
    fun touch(t: CastProtocol.Touch, picture: Pair<Int, Int>) {
        val m = CastService.realMetrics(this)               // read every time: the box may have been turned
        val (x, y) = CastProtocol.toScreen(t, picture.first, picture.second, m.widthPixels, m.heightPixels) ?: run { path = null; return }
        when (t.kind) {
            CastProtocol.DOWN -> { path = Path().apply { moveTo(x, y) }; downAt = SystemClock.uptimeMillis() }
            CastProtocol.MOVE -> path?.lineTo(x, y)
            CastProtocol.UP -> {
                val p = path ?: return
                p.lineTo(x, y)
                val ms = (SystemClock.uptimeMillis() - downAt).coerceIn(40, 3000)
                runCatching { dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build(), null, null) }
                path = null
            }
        }
    }

    companion object {
        @Volatile var instance: CastTouchService? = null
        val on get() = instance != null
    }
}
