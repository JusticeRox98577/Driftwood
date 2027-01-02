package org.oceanlive.nova.icc

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Camping mode's status chip (icc/CampingMode.kt): a small window at the top of the main screen, over every app (and
 * over the floating Driftwood: icc/CampingWindows.kt), while camping mode runs: how long it has been on, battery used
 * since the start and the battery now, and an Off button. Its window holds FLAG_KEEP_SCREEN_ON (not without the
 * vehicle-data bridge), so the head unit's screen stays on while the car itself is awake (it can't keep the car awake).
 * A warning shows under the numbers. When camping mode ended by itself, or Driftwood was restarted, it says so
 * ([CampingMode.State.notice]) until the owner taps OK or drives. Plain views (no Compose host in a window), drawn only
 * while there is something to show.
 */
object CampingChip {
    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var view: LinearLayout? = null
    private var text: TextView? = null
    /** What [view] was made for: the notice about the end, or the running camping mode. */
    private var forNotice = false
    private const val REFRESH_MS = 10_000L
    private const val NOTICE_MS = 1_000L

    private val tick = object : Runnable {
        override fun run() {
            val st = CampingMode.state.value
            if (st.active == forNotice || (forNotice && st.notice == null)) { app?.let { sync(it) } ?: detach(); return }
            if (forNotice && CampingMode.park() == CampingModeLogic.Park.LEFT) { app?.let { CampingMode.dismissNotice(it) }; return }
            text?.apply {
                val more = st.warning ?: if (st.noV12) CampingModeLogic.HINT_NO_V12 else null
                val line = if (forNotice) st.notice else CampingModeLogic.chipText(SystemClock.elapsedRealtime() - st.startedAt,
                    CampingModeLogic.used(st.startSoc, st.soc), st.soc) + (more?.let { "\n$it" } ?: "")
                text = line?.split('\n')?.joinToString("\n") { org.oceanlive.nova.ui.Lang.t(it) }
                setTextColor((if (forNotice || more != null) 0xFFFFC46B else 0xFFE8EEF4).toInt())
            }
            main.postDelayed(this, if (forNotice) NOTICE_MS else REFRESH_MS)
        }
    }

    /** Shows what there is to show now: the running camping mode, the notice about its end, or nothing. */
    fun show(context: Context) { main.post { sync(context.applicationContext ?: context) } }

    /** The state changed (a warning): draw it now. */
    fun refresh() { main.post { if (view != null) { main.removeCallbacks(tick); tick.run() } } }

    private fun sync(c: Context) {
        app = c
        val st = CampingMode.state.value
        val notice = !st.active && st.notice != null
        if (view != null && (st.active || notice) && forNotice == notice) { main.removeCallbacks(tick); tick.run(); return }
        detach()
        if (st.active || notice) add(c, notice)
    }

    private fun add(c: Context, notice: Boolean) {
        if (!CampingWindows.allowed(c)) { DriveLog.add("Camping mode: no overlay permission, the status chip isn't shown"); return }
        val d = c.resources.displayMetrics.density
        fun px(dp: Int) = Math.round(dp * d)
        val label = TextView(c).apply {
            textSize = 16f; setTextColor(0xFFE8EEF4.toInt()); maxWidth = px(620)
            setPadding(px(16), px(10), px(12), px(10))
        }
        val button = TextView(c).apply {
            this.text = org.oceanlive.nova.ui.Lang.t(if (notice) "OK" else "Off")
            textSize = 16f; setTextColor(0xFF05080D.toInt()); typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(px(18), px(10), px(18), px(10))
            background = GradientDrawable().apply { cornerRadius = px(18).toFloat(); setColor(0xFF7FD3C4.toInt()) }
            contentDescription = org.oceanlive.nova.ui.Lang.t(if (notice) "Close this message about camping mode" else "Turn camping mode off")
            setOnClickListener {
                if (notice) CampingMode.dismissNotice(c) else Thread { CampingMode.stop(CampingModeLogic.ENDED_BY_OWNER) }.start()
            }
        }
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), px(4), px(6), px(4))
            background = GradientDrawable().apply { cornerRadius = px(24).toFloat(); setColor(0xE60E151E.toInt()) }
            elevation = 6f * d
            addView(label); addView(button)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            // touches anywhere else on the screen keep it from going dark (icc/CampingScreen.kt); they still reach the app
            setOnTouchListener { _, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_OUTSIDE) CampingScreen.wake(); false }
        }
        // without the vehicle-data bridge, and once it has ended, nothing watches the battery: the screen may go off as it always does
        val keepOn = if (notice || CampingMode.state.value.limited) 0 else WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,     // CampingWindows sets it
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or keepOn,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = px(36); title = "Driftwood camping mode" }
        if (CampingWindows.add(c, row, lp, CampingWindows.Level.CHIP)) {
            view = row; text = label; forNotice = notice
            main.removeCallbacks(tick); main.post(tick)
        }
    }

    private fun detach() {
        main.removeCallbacks(tick)
        view?.let { CampingWindows.remove(it) }
        view = null; text = null
    }
}
