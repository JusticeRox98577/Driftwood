package org.oceanlive.nova.car

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The glass that moves, on the side the drawing shows (the driver's side; the car faces right). */
enum class Glass(val label: String, val key: String) {
    FRONT("Front window", "win_fl"),
    REAR("Rear window", "win_rl"),
    QUARTER("Rear quarter glass", "win_ql"),
    TAILGATE("Tailgate glass", "win_tg"),
}

/**
 * Windows and the rest of the car's body controls. Sending them to the car needs the signed command path
 * (phase 2), so [canSend] is false for now: taps move the windows in the drawing as a preview and the
 * screen says so. When the car reports a window's position (signal named [Glass.key], 0 closed .. 1 open)
 * the drawing follows the car instead.
 */
object CarControls {
    /** True once window commands reach the car. */
    const val canSend = false

    private val _windows = MutableStateFlow(Glass.entries.associateWith { 0f })
    /** What the driver asked for, 0 closed .. 1 open. */
    val windows: StateFlow<Map<Glass, Float>> = _windows.asStateFlow()

    fun toggle(g: Glass) = set(g, if ((_windows.value[g] ?: 0f) > .5f) 0f else 1f)

    fun set(g: Glass, open: Float) { _windows.value = _windows.value + (g to open.coerceIn(0f, 1f)) }

    /** California Mode: every window and the tailgate glass down together (or back up). */
    fun california(on: Boolean) { _windows.value = Glass.entries.associateWith { if (on) 1f else 0f } }

    val californiaOn: Boolean get() = _windows.value.values.all { it > .5f }

    /** Where each window is: the car's own report when it has one, else the request. */
    fun shown(requested: Map<Glass, Float>, signals: Map<String, Double>): Map<Glass, Float> =
        Glass.entries.associateWith { g -> signals[g.key]?.toFloat()?.coerceIn(0f, 1f) ?: requested[g] ?: 0f }
}
