package org.oceanlive.nova.icc

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Left- or right-hand drive. Everything with a side follows it: the dock (Home nearest the driver), the floating
 * Back and Home buttons (driver's edge), Nova's climate strip and climate screen (driver's controls on the
 * driver's side) and where Nova taps Fisker's strip for the two seat buttons.
 */
object DriveSide {
    private val state = MutableStateFlow<Boolean?>(null)

    /** The latest value for code without a Context (the strip taps); [init] fills it in. */
    val rhd: Boolean get() = state.value == true

    fun init(c: Context) { if (state.value == null) state.value = c.getSharedPreferences("nova", Context.MODE_PRIVATE).getBoolean("rhd", false) }

    fun flow(c: Context): StateFlow<Boolean?> { init(c); return state }

    /** Called when the side changes, by the floating buttons (to move to the other edge). */
    @Volatile var onChange: ((Boolean) -> Unit)? = null

    fun set(c: Context, rhd: Boolean) {
        init(c)
        if (state.value == rhd) return
        c.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putBoolean("rhd", rhd).apply()
        state.value = rhd
        onChange?.invoke(rhd)
        if (ClimateOverlay.enabled(c)) { ClimateOverlay.stop(); ClimateOverlay.start(c) }   // redraw the strip mirrored
    }

    /**
     * Pure: where to tap Fisker's strip. Its two seat buttons sit at the edges: Link on the driver's side, Passenger
     * on the passenger's. In a right-hand-drive car they swap ends; the buttons in the middle stay put.
     */
    fun tapX(b: ClimateStrip.Button, rhd: Boolean): Int = when {
        !rhd -> b.x
        b == ClimateStrip.Button.LINK -> ClimateStrip.Button.PASSENGER_UNLINK.x
        b == ClimateStrip.Button.PASSENGER_UNLINK -> ClimateStrip.Button.LINK.x
        else -> b.x
    }

    /** Pure: a floating button's x on the other side of a screen [width] wide. */
    fun mirrorX(x: Int, size: Int, width: Int) = (width - size - x).coerceIn(0, (width - size).coerceAtLeast(0))
}
