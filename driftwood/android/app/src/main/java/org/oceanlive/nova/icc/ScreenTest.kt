package org.oceanlive.nova.icc

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.widget.TextView

/**
 * Screen test: a big coloured label on every secondary display for [SECONDS] s ("DISPLAY 1" in blue,
 * "DISPLAY 2" in green, ...), so the driver can say which physical screen each Android display is.
 * Plain text, no video. Closes itself.
 */
object ScreenTest {
    const val SECONDS = 20
    private val colors = intArrayOf(Color.rgb(0, 90, 200), Color.rgb(0, 150, 60), Color.rgb(170, 90, 0), Color.rgb(140, 0, 160))

    /** Returns what it did, one line per display. */
    fun run(context: Context): String {
        val dm = context.getSystemService(DisplayManager::class.java) ?: return "No display manager"
        val out = StringBuilder()
        val shown = mutableListOf<Presentation>()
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
        if (shown.isEmpty() && out.isEmpty()) out.append("No secondary displays")
        Handler(Looper.getMainLooper()).postDelayed({ shown.forEach { runCatching { it.dismiss() } } }, SECONDS * 1000L)
        return out.toString().trim()
    }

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
        }
    }
}
