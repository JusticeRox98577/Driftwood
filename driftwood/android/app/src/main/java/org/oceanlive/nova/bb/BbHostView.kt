package org.oceanlive.nova.bb

// ---------------------------------------------------------------------------
// Nova port (not in BatteryBuddy): the frame Nova's Battery tab shows the BatteryBuddy dashboard in.
//
// BatteryBuddy's dashboard was an Activity; here it is a BbDashboard that builds the same view tree into this frame.
// The frame survives what was an Activity recreate() in BatteryBuddy (a layout or preset change rebuilds the whole
// dashboard from scratch): the old BbDashboard is stopped and thrown away and a new one is built in its place.
// Works with any Context: Nova's activity, or the driving overlay's (icc/DriveOverlay.kt), which has no activity.
// ---------------------------------------------------------------------------

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.widget.FrameLayout

@SuppressLint("ViewConstructor")
class BbHostView(context: Context) : FrameLayout(context) {
    var dash: BbDashboard? = null
        private set
    private var started = false

    init { build(false) }

    /** [rebuild]: an Activity recreate() in BatteryBuddy, which came back with saved state (no first-start steps). */
    private fun build(rebuild: Boolean) {
        val d = BbDashboard(context, this)
        dash = d
        addView(d.root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        d.create(if (rebuild) android.os.Bundle() else null)
        BbHost.current = d
    }

    /** The tab is on screen. */
    fun start() { if (started) return; started = true; dash?.start() }

    /** The tab left the screen (or Nova went to the background). */
    fun stop() { if (!started) return; started = false; dash?.stop() }

    /** Gone for good. */
    fun destroy() {
        stop()
        dash?.destroy()
        if (BbHost.current === dash) BbHost.current = null
        dash = null
        removeAllViews()
    }

    /** BatteryBuddy's Activity.recreate(): a fresh dashboard in the same place. */
    fun recreate() {
        val wasStarted = started
        destroy()
        build(true)
        if (wasStarted) start()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        if (newConfig != null) dash?.onConfigurationChanged(newConfig)
    }
}

/** The dashboard on screen now, for results that come back to Nova's activity (a picture or file chosen in a picker). */
object BbHost {
    @Volatile var current: BbDashboard? = null

    /** Nova's MainActivity passes its activity results here; true if the dashboard asked for this one. */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        val d = current ?: return false
        if (requestCode !in BbDashboard.REQUEST_CODES) return false
        d.onActivityResult(requestCode, resultCode, data)
        return true
    }
}

/** The dashboard's size as a factor on the screen's density (Nova port), set from the Battery tab. */
object BbScale {
    private const val PREF = "bbDensityScale"
    const val MIN = 0.6f
    const val MAX = 1.3f
    const val STEP = 0.05f
    fun get(c: Context): Float = c.getSharedPreferences("nova", Context.MODE_PRIVATE).getFloat(PREF, 1f).coerceIn(MIN, MAX)
    fun set(c: Context, v: Float) = c.getSharedPreferences("nova", Context.MODE_PRIVATE).edit().putFloat(PREF, step(v)).apply()
    /** Pure: [v] rounded to the step and kept in range. */
    fun step(v: Float): Float = (Math.round(v / STEP) * STEP).coerceIn(MIN, MAX)
}
