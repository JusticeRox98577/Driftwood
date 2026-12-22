package org.oceanlive.nova.ui

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.oceanlive.nova.media.PrimeVideo

/**
 * Park-only screens that show moving pictures (box mirror, box view, stream test): they close themselves as soon as
 * the gear isn't a known P (unknown counts as not parked), checked every half second, the same rule as the Prime
 * player (PrimeVideo.gate). So they stay Park-only even if the car's own app blocking exempts Driftwood.
 */
class ParkOnly(private val activity: Activity, private val what: String) {
    private val main = Handler(Looper.getMainLooper())
    private var gate = PrimeVideo.startGate(org.oceanlive.nova.Hub.state.value.vehicle)

    private val check = object : Runnable {
        override fun run() {
            val v = org.oceanlive.nova.Hub.state.value.vehicle
            gate = PrimeVideo.gate(gate, v?.gear, v?.speedCentiKmh, android.os.SystemClock.elapsedRealtime())
            if (!gate.showing) { close(); return }
            main.postDelayed(this, 500)
        }
    }

    /** Call from onStart (not onResume: with a window over it the picture is still on screen while paused): closes at once outside Park, then keeps checking. */
    fun start() {
        main.removeCallbacks(check)
        if (!gate.showing) { close(); return }
        main.post(check)
    }

    /** Call from onStop. */
    fun stop() = main.removeCallbacks(check)

    private fun close() {
        main.removeCallbacks(check)
        runCatching { Toast.makeText(activity, "$what works in Park", Toast.LENGTH_SHORT).show() }
        if (!activity.isFinishing) activity.finish()
    }
}
