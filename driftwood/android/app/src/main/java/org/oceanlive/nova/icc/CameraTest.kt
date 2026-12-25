package org.oceanlive.nova.icc

import android.content.Context

/**
 * Developer tools, "Camera test", for when the Cameras page says that the car isn't sending a camera: asks for the left
 * view in Park, says what the car answers, and closes it again. Nothing needs it to have run.
 */
object CameraTest {
    /** How long the car gets to answer, and how often it is asked. */
    const val WAIT_MS = 4_000L
    const val STEP_MS = 300L

    /** Blocking, up to half a minute; [token]: the tap. */
    fun run(context: Context, token: GatedWrites.Token): String {
        val v = CameraBridge.version()
        return steps(v, { CameraBridge.probe(v?.first) }, { SideCamera.openLive(context, SideCamera.Side.LEFT, token) }) { Thread.sleep(it) }
            .also { runCatching { DriveLog.add("camera test: " + it.replace("\n", "; ")) } }
    }

    internal fun steps(version: Pair<Int, String>?, probe: () -> String?, open: () -> String?, sleep: (Long) -> Unit): String {
        val (r, before) = GatedWrites.readCamera()
        GatedWrites.parkReason(r)?.let { return "The camera test is for Park: $it." }
        if (SideCamera.open) return "Close the camera first."
        val lines = arrayListOf("Bridge: ${version?.let { "version ${it.first} ${it.second}".trim() } ?: "no version"}", "Before: ${sends(before)}")
        val err = open()
        lines += "Left: ${err ?: "asked for"}"
        try {
            if (err != null) return lines.joinToString("\n")
            var sent: Int? = before; var ms = 0L
            while (sent != SideCamera.Side.LEFT.value && ms < WAIT_MS) {
                sleep(STEP_MS); ms += STEP_MS
                val (now, v) = GatedWrites.readCamera()
                GatedWrites.parkReason(now)?.let { return (lines + "Stopped: $it").joinToString("\n") }
                sent = v
            }
            lines += "After ${ms / 1000}.${ms % 1000 / 100} s: ${sends(sent)}"
            probe()?.let { lines += "Picture: $it" }
        } finally { SideCamera.close(SideCamera.By.PAGE, "the camera test is over") }
        sleep(1_000)
        lines += "Closed: ${sends(GatedWrites.readCamera().second)}"
        return lines.joinToString("\n")
    }

    private fun sends(view: Int?): String = when (view) { null -> "can't be read"; 0 -> "the car sends no camera"; 2 -> "the car sends the left camera"; 3 -> "the car sends the right camera"; else -> "the car sends view $view" }
}
