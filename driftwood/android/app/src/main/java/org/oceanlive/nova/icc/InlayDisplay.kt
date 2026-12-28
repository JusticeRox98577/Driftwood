package org.oceanlive.nova.icc

import android.content.Context
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.view.Display
import org.oceanlive.nova.Platform

/**
 * The one display of Android's whose picture lies under the car's own driver display picture, and how large a window of
 * Driftwood's may be there. Strict: this display or none, never "the first other one". The other one is the climate strip,
 * with the windshield defrost on it.
 */
object InlayDisplay {
    /** Its number. */
    const val ID = 2
    /** The climate strip's number. It has to be there: else the numbers may mean something else today. */
    const val STRIP = 1
    /** The sizes Android gives it. */
    private val SIZES = setOf(1280 to 400, 1920 to 360)

    /**
     * The most a window may be there, whatever size Android gives the display. The driver display has 360 lines, and a
     * window reaches its first 1280 columns. Android itself still puts out a picture as large as it takes the display to be,
     * so there may be black lines past the end of the picture that shows the speed and the warnings: whatever is up there is
     * up in Park only, and not for long.
     */
    const val WIDTH = 1280
    const val HEIGHT = 360

    /** What [pick] needs to know about a display. */
    data class Info(val id: Int, val isPublic: Boolean, val width: Int, val height: Int)

    /** The [display], or [why] there is none, for the driver to read. */
    data class Choice(val display: Info?, val why: String?)

    /** Pure: the display, or why not. [strip]: the display Driftwood's climate strip is on now (null: it isn't up). */
    fun pick(platform: Platform, displays: List<Info>, strip: Int?): Choice {
        val d = displays.firstOrNull { it.id == ID }
        val why = when {
            platform != Platform.ICC -> "This works only on the car's own screen"
            d == null -> "Android has no display 2 in this car"
            displays.none { it.id == STRIP } -> "The climate display isn't there yet. Try again in a minute"
            !d.isPublic -> "Display 2 isn't open to apps"
            (d.width to d.height) !in SIZES -> "Display 2 has an unknown size: ${d.width} x ${d.height}"
            strip == ID -> "The climate strip is on display 2"
            else -> null
        }
        return Choice(d.takeIf { why == null }, why)
    }

    /**
     * Pure: where Driftwood's climate strip goes: display 1, else the first other secondary one of 1280 x 400, and never the
     * driver display. That one is as large in Android's eyes and can be there first at a cold start: null then, until the
     * strip's own display comes.
     */
    fun strip(displays: List<Info>): Int? = (displays.firstOrNull { it.id == STRIP }
        ?: displays.firstOrNull { it.id != Display.DEFAULT_DISPLAY && it.id != ID && it.width == 1280 && it.height == 400 })?.id

    /** Pure: how large a window may be on a display this large. */
    fun window(width: Int, height: Int): Pair<Int, Int> = width.coerceAtMost(WIDTH) to height.coerceAtMost(HEIGHT)

    /** The displays as they are now. */
    fun pick(context: Context): Choice {
        val dm = context.getSystemService(DisplayManager::class.java) ?: return Choice(null, "Android doesn't say which displays there are")
        return pick(Platform.get(context), dm.displays.map(::info), ClimateOverlay.displayNow)
    }

    private fun info(d: Display): Info {
        @Suppress("DEPRECATION") val size = Point().also { d.getRealSize(it) }
        return Info(d.displayId, d.flags and Display.FLAG_PRIVATE == 0, size.x, size.y)
    }
}
