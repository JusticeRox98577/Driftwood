package org.oceanlive.nova.icc

import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.oceanlive.nova.Hub
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.R
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.OpenParts.Part
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.link.Vehicle
import org.oceanlive.nova.ui.CarPaint
import org.oceanlive.nova.ui.CarTop
import org.oceanlive.nova.ui.NovaColors
import org.oceanlive.nova.ui.OpenShapes
import org.oceanlive.nova.ui.Stock
import org.oceanlive.nova.ui.StockArt
import org.oceanlive.nova.ui.Themes

/**
 * The card as the driver gets out: the car from above with what is still open, one sentence and OK. icc/OpenWatch.kt says
 * when. A window of its own over whatever is on the screen (CampingWindows), in plain views, there only while it has
 * something to say and the car reads P: it goes the moment another gear is in, as it would lie over the camera. The car
 * draws a side camera's picture above every app, so while one is open the card stands under it (icc/CameraPlace.kt).
 */
object OpenCard {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var view: View? = null
    private val late = Runnable { detach() }
    private var gear: Job? = null

    /** Pure: whether the card may stand over the screen now: only in a P that is read, and never while the car reverses. */
    internal fun mayStand(v: Vehicle?, reversing: Boolean = Driving.reversing(v)): Boolean = v?.gear == Gear.P && !reversing

    /**
     * Calls [away] (main thread) as soon as the card may no longer stand, whatever the reader in the background does meanwhile,
     * and [camera] once if a side camera opens before that.
     */
    internal fun whileItMay(scope: CoroutineScope, camera: () -> Unit = {}, away: () -> Unit): Job = scope.launch {
        val looks = launch { LiveCamera.open.first { it }; camera() }
        Hub.state.first { !mayStand(it.vehicle) }
        looks.cancel(); away()
    }

    /** Pure: how far down the screen the card begins, in its own pixels; null: in the middle. [camera]: the car's picture is up, or may be (the screen upright: turned there is none). */
    internal fun top(camera: Boolean): Int? = if (camera) CameraPlace.TOP + CameraPlace.HEIGHT + UNDER else null
    private const val UNDER = 24
    private fun WindowManager.LayoutParams.stand(camera: Boolean) = top(camera).let { y -> gravity = if (y == null) Gravity.CENTER else Gravity.TOP or Gravity.CENTER_HORIZONTAL; this.y = y ?: 0 }
    /** The reader may stop in between (the car goes to sleep): the card never stands longer than this. */
    private const val MOST_MS = OpenWatch.Rules.SHOWN_MS + 5_000L

    /** Shows [parts], or takes the card away when there are none. Any thread. */
    fun show(context: Context, parts: List<Part>) {
        val c = context.applicationContext ?: context
        main.post {
            detach()
            if (parts.isEmpty()) return@post
            if (!mayStand(Hub.state.value.vehicle)) { OpenWatch.engine.notSeen(); return@post }
            if (!CampingWindows.allowed(c)) { DriveLog.add("Still open: no overlay permission, the card isn't shown"); return@post }
            val e = OpenWatch.engine
            val v = build(c, parts, amount = OpenParts.now(e.seen.value) { p -> e.raws.value[p] }.amount) { OpenWatch.engine.dismiss() }
            val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,     // CampingWindows sets it
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT).apply { stand((LiveCamera.open.value || SideCamera.open) && LiveCamera.upright(c)); title = "Driftwood still open" }
            if (CampingWindows.add(c, v, lp, CampingWindows.Level.CHIP)) {
                view = v; main.postDelayed(late, MOST_MS)
                gear = whileItMay(CoroutineScope(Dispatchers.Main.immediate), camera = { lp.stand(LiveCamera.upright(c)); CampingWindows.moved(v) }) { gear = null; detach(); OpenWatch.engine.dismiss() }
            } else OpenWatch.engine.notSeen()
        }
    }

    private fun detach() {
        main.removeCallbacks(late)
        gear?.cancel(); gear = null
        view?.let { CampingWindows.remove(it) }
        view = null
    }

    /** The card's view, in the colours of the look on screen (OpenScreensTest draws it). */
    internal fun build(c: Context, parts: List<Part>, rhd: Boolean = DriveSide.rhd, amount: Map<Part, Float> = emptyMap(), onOk: () -> Unit): View {
        val d = c.resources.displayMetrics.density
        fun px(dp: Int) = Math.round(dp * d)
        val stock = Stock.on
        val s = Stock.colours
        val palette = Themes.current.palette
        fun font(id: Int) = org.oceanlive.nova.ui.AppFonts.face(c, if (id == R.font.sora_bold) 700 else 400) ?: runCatching { c.resources.getFont(id) }.getOrDefault(Typeface.DEFAULT)
        val says = TextView(c).apply {
            text = org.oceanlive.nova.ui.Lang.t(OpenParts.stillOpen(parts, amount)); textSize = 28f; maxWidth = px(520)
            typeface = font(R.font.sora_bold); setTextColor((if (stock) s.ink else NovaColors.Ink).toArgb())
        }
        val guess = if (!OwnerPreview.tellsGuess(OpenParts.CONFIRMED) || parts.all { it.settled }) null else TextView(c).apply {
            text = org.oceanlive.nova.ui.Lang.t("Unconfirmed: look for yourself"); textSize = 20f; typeface = font(R.font.inter); setTextColor((if (stock) s.quiet else NovaColors.Muted).toArgb())
        }
        val ok = TextView(c).apply {
            text = org.oceanlive.nova.ui.Lang.t("OK"); textSize = 22f; gravity = Gravity.CENTER; minWidth = px(140); minHeight = px(70)
            typeface = font(R.font.inter); setTextColor((if (stock) s.onKey else palette.onPrimary).toArgb())
            background = GradientDrawable().apply { cornerRadius = px(35).toFloat(); setColor((if (stock) s.on else palette.primary).toArgb()) }
            setOnClickListener { onOk() }
        }
        val words = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            fun own() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(says, own())
            guess?.let { addView(it, own().apply { topMargin = px(8) }) }
            addView(ok, own().apply { topMargin = px(28) })
        }
        return LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(px(30), px(30), px(44), px(30))
            background = GradientDrawable().apply { cornerRadius = px(if (stock) 20 else 28).toFloat(); setColor((if (stock) s.card else NovaColors.Panel.copy(alpha = 1f)).toArgb()); setStroke(px(2), (if (stock) s.secondary else NovaColors.Edge).toArgb()) }
            elevation = 8f * d
            // open doors aren't told here, so the car needs no room for them at its sides
            addView(CarView(c, parts, rhd, amount), LinearLayout.LayoutParams(px(150), px(CAR)).apply { marginEnd = px(34) })
            addView(words)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
    }

    /** How high the car's view is, and how much of that the car takes. */
    private const val CAR = 290
    private const val SHARE = .94f

    /** The car from above, in a plain view. */
    private class CarView(c: Context, private val parts: List<Part>, private val rhd: Boolean, private val amount: Map<Part, Float>) : View(c) {
        private val glass = CarPaint.glass(c).value
        private val key = CarTop.Key(CarPaint.colour(c).value, CarTop.open(parts, rhd), CarTop.small(CAR * c.resources.displayMetrics.density * SHARE), glass,
            if (glass) 0 else CarTop.tenths(parts, amount))
        private var car = CarTop.ready(c, key)
        init { if (car == null) StockArt.later { val b = CarTop.picture(c, key); post { car = b; invalidate() } } }
        override fun onDraw(canvas: Canvas) {
            val h = height * SHARE; val w = h * OpenShapes.WIDE
            val x = (width - w) / 2
            car?.let { CarTop.draw(canvas, it, x, 0f, w, h, key.open != 0) }
            OpenShapes.draw(canvas, x, 0f, w, h, parts, emptyList(), rhd, Stock.on && Themes.current.palette.light, amount)
        }
    }
}
