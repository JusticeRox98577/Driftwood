package org.oceanlive.nova.icc

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.widget.TextView

/**
 * Screen test: a big coloured label on every secondary display for [SECONDS] s ("DISPLAY 1" in blue,
 * "DISPLAY 2" in green, ...), so the driver can say which physical screen each Android display is.
 * Plain text, no video. Closes itself. On display 2 it is no larger than any window of Driftwood's may be there
 * (icc/InlayDisplay.kt). That is the driver display and the one on display 1 covers the climate strip, so it runs only in
 * Park, standing still, and the labels go at once when that ends. One run at a time, and never with the driver display test.
 */
object ScreenTest {
    const val SECONDS = 20
    private val colors = intArrayOf(Color.rgb(0, 90, 200), Color.rgb(0, 150, 60), Color.rgb(170, 90, 0), Color.rgb(140, 0, 160))
    private const val LOOK_MS = 200L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val shown = mutableListOf<Presentation>()
    private var until = 0L

    /** The labels are up. Main thread. */
    val running: Boolean get() = shown.isNotEmpty()

    /** Pure: why it can't run now, to read; null: it can. [card]: the driver display test's card is up. */
    internal fun refused(running: Boolean, card: Boolean, car: InlayTestRules.Car): String? = when {
        running -> "The labels are up already"
        card -> "The driver display test is still running. Press Stop there first"
        else -> InlayTestRules.whyNot(car)
    }

    /** Pure: whether the labels go now, [leftMs] before their time is over. */
    internal fun over(car: InlayTestRules.Car, leftMs: Long): Boolean = leftMs <= 0 || InlayTestRules.whyNot(car) != null

    /** (a car that never had the bridge goes by the head unit's own gear and speed) */
    private fun car() = InlayTest.car(without = !BridgeGear.seen)

    /** Returns what it did, one line per display, or why it did nothing. Main thread. */
    fun run(context: Context): String {
        refused(running, InlayTest.busy, car())?.let { return it }
        val dm = context.getSystemService(DisplayManager::class.java) ?: return "No display manager"
        val out = StringBuilder()
        dm.displays.filter { it.displayId != Display.DEFAULT_DISPLAY }.forEachIndexed { i, d ->
            try {
                val p = Label(context, d, "DISPLAY ${d.displayId}", colors[i % colors.size])
                p.show()
                shown += p
                out.append("Display ${d.displayId} (${d.name}): label shown\n")
            } catch (e: Exception) {
                out.append("Display ${d.displayId} (${d.name}): refused, ${e.javaClass.simpleName}: ${e.message}\n")
            }
        }
        if (!running) return out.toString().trim().ifEmpty { "No secondary displays" }
        until = SystemClock.elapsedRealtime() + SECONDS * 1000L
        InlayGuard.up(SECONDS * 1000L)
        main.post(look)
        return out.append("Labels close by themselves in $SECONDS s, and at once when the car leaves Park.").toString()
    }

    private val look = object : Runnable {
        override fun run() {
            InlayGuard.beat()
            if (!over(car(), until - SystemClock.elapsedRealtime())) { main.postDelayed(this, LOOK_MS); return }
            shown.forEach { runCatching { it.dismiss() } }
            shown.clear()
            InlayGuard.down()
        }
    }

    /** Pure: how large the label is on display [id] of this size; null: all of it. */
    internal fun size(id: Int, width: Int, height: Int): Pair<Int, Int>? = if (id == InlayDisplay.ID) InlayDisplay.window(width, height) else null

    private class Label(context: Context, display: Display, val text: String, val color: Int) : Presentation(context, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(TextView(context).apply {
                this.text = this@Label.text
                setTextColor(Color.WHITE)
                setBackgroundColor(color)
                textSize = 64f
                gravity = Gravity.CENTER
            })
            @Suppress("DEPRECATION") val all = Point().also { display.getRealSize(it) }
            size(display.displayId, all.x, all.y)?.let { (w, h) ->
                window?.setGravity(Gravity.TOP or Gravity.START)
                window?.setLayout(w, h)
            }
        }
    }
}
