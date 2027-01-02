package org.oceanlive.nova.road.radar

/**
 * Where the floating mini radar goes (pure, unit-tested: MiniRadarPlaceTest). It never covers the floating buttons
 * (icc/FloatingGroup: a column on the left or right edge) nor the bottom band Driftwood keeps clear (the dock / climate
 * strip margin in portrait, AppMargin), nor the status bar: it sits near the top of the edge OPPOSITE the buttons. The
 * climate bar has a display of its own (display 1); the mini radar only ever opens on the main display.
 */
object MiniRadarPlace {
    /** The window: top-left and size, in pixels. */
    data class Spot(val x: Int, val y: Int, val w: Int, val h: Int) {
        fun overlaps(ox: Int, oy: Int, ow: Int, oh: Int): Boolean = x < ox + ow && ox < x + w && y < oy + oh && oy < y + h
    }

    /** Its size in dp: wider than tall (the road view's shape), smaller in portrait (less width to spare). */
    const val LANDSCAPE_W_DP = 340
    const val LANDSCAPE_H_DP = 230
    const val PORTRAIT_W_DP = 300
    const val PORTRAIT_H_DP = 210
    /**
     * Pure: whether it stays away. [front]: the app that is in front, as far as it is known. [coast]: CoastPlay is seen, on a page of Driftwood's or over the whole screen. It lay over the
     * phone's own map and keys (the owner, 2027-01-01).
     */
    fun away(resumed: Boolean, overlay: Boolean, reverse: Boolean, coast: Boolean, front: String? = null): Boolean =
        resumed || overlay || reverse || coast || front in NOT_APPS
    /** Pure: whether it takes a tap: it is seen, and what is in front was [answered] a moment ago. */
    fun takesTaps(hidden: Boolean, answered: Long?, now: Long) = !hidden && answered != null && now - answered <= ANSWER_MS
    private const val ANSWER_MS = 1_200L
    /** Pure: whether [said] is an answer. Nothing said by the buttons service is none; without that [service] nobody can be asked, and it takes taps as it always did. */
    fun answers(said: String?, service: Boolean) = said != null || !service
    fun ofAndroid(pkg: String) = pkg in NOT_APPS && pkg != org.oceanlive.nova.BuildConfig.APPLICATION_ID
    /** Android's own screens, and Driftwood's while it isn't there for a moment: it stood over the install of an update (the owner, 2027-01-01). */
    private val NOT_APPS = setOf(org.oceanlive.nova.BuildConfig.APPLICATION_ID, "android", "com.android.systemui", "com.android.settings", "com.android.packageinstaller", "com.google.android.packageinstaller", "com.android.permissioncontroller")

    /** Gap from the edges and the reserved bands (dp), and from the top band (dp: the quick settings pull-down). */
    const val MARGIN_DP = 12
    const val TOP_GAP_DP = 36

    /**
     * The spot on a [w] x [h] screen ([density] px per dp) with [topPx] reserved at the top (status bar) and
     * [bottomPx] at the bottom (dock / climate strip margin), the floating buttons on [buttonsOnLeft] edge in a column
     * [buttonsColumnPx] wide.
     */
    fun spot(w: Int, h: Int, density: Float, topPx: Int, bottomPx: Int, buttonsOnLeft: Boolean, buttonsColumnPx: Int): Spot {
        val landscape = w > h
        val margin = Math.round(MARGIN_DP * density)
        var ww = Math.round((if (landscape) LANDSCAPE_W_DP else PORTRAIT_W_DP) * density)
        var hh = Math.round((if (landscape) LANDSCAPE_H_DP else PORTRAIT_H_DP) * density)
        // never wider than the room beside the buttons' column, nor taller than the clear band
        val room = w - buttonsColumnPx - 3 * margin
        if (ww > room) { val k = room.toFloat() / ww; ww = room.coerceAtLeast(0); hh = Math.round(hh * k) }
        val band = h - topPx - bottomPx - 2 * margin
        if (hh > band) { val k = band.toFloat() / hh; hh = band.coerceAtLeast(0); ww = Math.round(ww * k) }
        val x = if (buttonsOnLeft) w - ww - margin else margin
        val yWant = topPx + Math.round(TOP_GAP_DP * density) + margin
        val y = yWant.coerceIn(topPx + margin, (h - bottomPx - margin - hh).coerceAtLeast(topPx + margin))
        return Spot(x, y, ww, hh)
    }
}
