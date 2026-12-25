package org.oceanlive.nova.icc

/**
 * Where the car draws its camera picture, in the screen's own pixels: always 920 x 512 at the same place, upright, above
 * every app. It can't be moved or sized, so the Cameras page is built round it (ui/LiveCameraPage.kt).
 */
object CameraPlace {
    const val WIDTH = 920
    const val HEIGHT = 512
    const val TOP = 576
    /** Clear of the driver's edge, on either side. */
    const val LEFT = 144
    const val LEFT_RHD = 17

    data class Spot(val left: Int, val top: Int) {
        val right: Int get() = left + WIDTH
        val bottom: Int get() = top + HEIGHT
    }

    /** Pure: the picture on the screen; [rhd]: a right-hand-drive car. */
    fun onScreen(rhd: Boolean): Spot = Spot(if (rhd) LEFT_RHD else LEFT, TOP)

    /** Pure: the same place, seen from something whose own corner is at [x], [y] on the screen (a window needn't begin at the screen's). */
    fun from(x: Int, y: Int, rhd: Boolean): Spot = onScreen(rhd).let { Spot(it.left - x, it.top - y) }

    /** Pure: whether a screen of this size is upright. Turned, nobody has seen where the picture is. */
    fun upright(width: Int, height: Int): Boolean = width < height
}
