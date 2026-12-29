package org.oceanlive.nova.message

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.CameraCrossRunner
import org.oceanlive.nova.icc.CameraPlace
import org.oceanlive.nova.icc.CampingWindows
import org.oceanlive.nova.icc.LiveCamera
import org.oceanlive.nova.icc.SideCamera
import org.oceanlive.nova.ui.NovaLook
import org.oceanlive.nova.ui.Themes

/**
 * Driftwood's short messages: one pill with an icon over whatever is on the screen, in the look's colours, at the height
 * CoastPlay's own messages have ([CoastPlayHeight]). A tap takes it away; touches beside it go to the app below. The rules
 * are [MessageRules] and [MessageTurn].
 *
 * The window is one of [CampingWindows]: through the buttons' service while that runs, else an ordinary overlay. Where Android
 * allows neither, Android's own toast says it: the only one in the app besides CrashGuard's (MessageRulesTest).
 */
object Messages {
    private const val LOOK_MS = 250L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val turn = MessageTurn()

    private class Up(val pill: MessagePill, val lp: WindowManager.LayoutParams, val wear: Triple<Message, NovaLook, Int>)
    private var up: Up? = null
    /** The message Android's toast says, for want of a window. */
    private var toast: Pair<Message, Toast>? = null
    private var app: Context? = null
    private var gear: Job? = null

    /** Shows [text] with [icon]. Any thread; never waits, never throws. */
    fun show(context: Context, text: String, icon: MessageIcon = MessageIcon.INFO) {
        val c = context.applicationContext ?: context
        main.post {
            app = c
            toast?.second?.cancel(); toast = null
            turn.say(Message(org.oceanlive.nova.ui.Lang.t(text), icon), SystemClock.elapsedRealtime(), reversing())
            look.run()
            // the camera comes first: at once, not at the next look
            if (gear == null) gear = CoroutineScope(Dispatchers.Main.immediate).launch {
                Hub.state.map { Driving.reversing(it.vehicle) }.distinctUntilChanged().collect { main.post(look) }
            }
            CoastPlayHeight.refresh(c) { main.post { if (up != null) look.run() } }
        }
    }

    private fun reversing() = Driving.reversing(Hub.state.value.vehicle)

    /** Now and then while there is a message: its time, the gear, the camera, the screen's size and the look may all change under it. */
    private val look = object : Runnable {
        override fun run() {
            main.removeCallbacks(this)
            val m = turn.look(SystemClock.elapsedRealtime(), reversing())
            val c = app
            if (m == null || c == null) away() else runCatching { draw(c, m) }.onFailure { away(); say(c, m) }
            if (turn.message == null) { gear?.cancel(); gear = null } else main.postDelayed(this, LOOK_MS)
        }
    }

    private fun draw(c: Context, m: Message) {
        if (toast?.first == m) return
        val was = up
        val pill = was?.pill ?: MessagePill(c).apply { setOnClickListener { turn.dismiss(); look.run() } }
        if (was == null) Themes.load(c)                              // (a message may be the first thing of Driftwood on the screen)
        val size = DisplayMetrics()
        @Suppress("DEPRECATION") c.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(size)
        val wear = Triple(m, Themes.current, size.widthPixels)
        val same = was?.takeIf { it.wear == wear }
        if (same == null) { pill.say(m, wear.second); pill.fit(size.widthPixels) }
        val w = same?.lp?.width ?: pill.measuredWidth; val h = same?.lp?.height ?: pill.measuredHeight
        val top = MessageRules.top(CoastPlayHeight.percent(c), size.heightPixels, h, camera(c), Math.round(12 * size.density))
        val lp = was?.lp ?: WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,     // CampingWindows sets it
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = top; windowAnimations = android.R.style.Animation_Toast; title = "Driftwood message" }
        val moved = lp.width != w || lp.height != h || lp.y != top
        lp.width = w; lp.height = h; lp.y = top
        if (was == null && !CampingWindows.add(c, pill, lp, CampingWindows.Level.MESSAGE)) { say(c, m); return }
        if (was != null && moved) CampingWindows.moved(pill)
        up = Up(pill, lp, wear)
    }

    /** The rows of the car's camera picture while one is, or may be, up. */
    private fun camera(c: Context): IntRange? =
        if ((LiveCamera.open.value || SideCamera.open || CameraCrossRunner.pictureUp) && LiveCamera.upright(c)) CameraPlace.TOP until CameraPlace.TOP + CameraPlace.HEIGHT else null

    private fun away() {
        up?.let { u -> up = null; CampingWindows.remove(u.pill) }
        toast?.second?.cancel(); toast = null
    }

    private fun say(c: Context, m: Message) {
        runCatching { toast = m to Toast.makeText(c, m.text, if (m.text.length > 30) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).also { it.show() } }
    }
}
