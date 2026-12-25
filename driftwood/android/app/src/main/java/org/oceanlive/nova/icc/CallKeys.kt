package org.oceanlive.nova.icc

import org.oceanlive.nova.phone.CallState
import org.oceanlive.nova.phone.Calls

/**
 * The steering wheel in a phone call: a press of the left scroll wheel mutes the microphone, and the phone button answers or
 * hangs up (phone/CallRules.phoneKey), as with Fisker's own app. With that app on the car it does both itself, and
 * twice would answer and hang up in one press: Driftwood then does neither. Asked by CarKeys.Path before the driver's own map.
 */
internal object CallKeys {
    enum class Does { PASS, MUTE, PHONE, NOTHING }

    /**
     * Pure: what a press of [code] does. [wheel]: "Phone button on the wheel" is on, and that button is then never "previous
     * track", also without a call; [gone]: Fisker's app surely doesn't run; [talking]: a call runs.
     */
    fun does(code: Int, wheel: Boolean, gone: Boolean, talking: Boolean): Does = when (code) {
        CarKeys.LEFT_WHEEL_PRESS -> if (talking && gone) Does.MUTE else Does.PASS
        CarKeys.LEFT_PAD_OUTER -> if (!wheel) Does.PASS else if (gone) Does.PHONE else Does.NOTHING
        else -> Does.PASS
    }

    /** Whole presses only: what the first down was decides about its repeats and its up. */
    class Presses(private val fresh: (Int) -> Does, private val act: (Does) -> Unit) {
        private val held = HashSet<Int>()
        @Synchronized fun on(code: Int, down: Boolean, repeat: Int): Boolean {
            if (down && repeat == 0) {
                held.remove(code)
                val d = fresh(code)
                if (d == Does.PASS) return false
                held += code; act(d)
                return true
            }
            return if (down) code in held else held.remove(code)
        }
    }

    private val presses = Presses({ code ->
        val c = app
        if (c == null || (code != CarKeys.LEFT_WHEEL_PRESS && code != CarKeys.LEFT_PAD_OUTER) || !Calls.enabled(c)) Does.PASS
        else does(code, Calls.wheel(c), Calls.gone(ClimateOverlay.launcher.value), Calls.ui.value.calls.any { it.state == CallState.ACTIVE })
    }) { d -> when (d) { Does.MUTE -> Calls.mute(Calls.ui.value.muted != true); Does.PHONE -> Calls.phoneKey(); else -> Unit } }

    @Volatile private var app: android.content.Context? = null

    /** One event of a key; true: taken. */
    fun on(c: android.content.Context, code: Int, down: Boolean, repeat: Int): Boolean { app = c; return presses.on(code, down, repeat) }
}
