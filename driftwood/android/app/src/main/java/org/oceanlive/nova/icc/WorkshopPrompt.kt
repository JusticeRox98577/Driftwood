package org.oceanlive.nova.icc

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import org.oceanlive.nova.message.MessageIcon
import org.oceanlive.nova.message.Messages

/** When Workshop Mode is on without camping mode: what the owner is asked, and when Driftwood ends it itself. Pure. */
object WorkshopPromptLogic {
    /** Left unanswered this long, Driftwood turns off the Workshop Mode it turned on itself: nothing watches it now. */
    const val AUTO_OFF_MS = 60_000L
    /** Tried again this often when turning it off didn't work. */
    const val RETRY_MS = 10_000L
    /** The connection to the car may take a while after a start: only then "can't reach the car" is shown. */
    const val UNREACHABLE_MS = 20_000L

    enum class Show {
        NONE,
        /** Driftwood turned it on (and was restarted, or couldn't turn it off): turned off by itself after a minute. */
        OURS,
        /** Something else turned it on: only the owner decides. */
        OTHER,
        /** Driftwood turned it on and can't read whether it still is. */
        UNREACHABLE,
    }

    data class State(val show: Show = Show.NONE, val since: Long = 0L, val unreadSince: Long? = null,
                     val dismissed: Boolean = false, val triedAt: Long? = null)

    /**
     * [ours]: Driftwood turned it on and hasn't seen it off since. [feedback]: VCU_WRKSHPMODFB, null when not read.
     * [parked]: the car is known to stand in Park ([parked]); anything else counts as driving.
     */
    data class Obs(val now: Long, val feedback: Int?, val ours: Boolean, val camping: Boolean, val parked: Boolean)

    /** Pure: Park is proven by the readings (a moving car has no head-unit gear at all, so an unknown one isn't Park). */
    fun parked(r: GatedWrites.Readings): Boolean = GatedWrites.parkReason(r) == null && !GatedWrites.driven(r)

    /** [turnOff]: send Workshop Mode off now. [done]: nothing left to watch. */
    data class Step(val state: State, val turnOff: Boolean = false, val done: Boolean = false)

    fun step(s: State, o: Obs): Step {
        // camping mode runs (again): its own guard and its end deal with Workshop Mode
        if (o.camping) return Step(State(), done = true)
        if (o.feedback == null) {
            if (!o.ours) return Step(State(dismissed = s.dismissed))
            val since = s.unreadSince ?: o.now
            val show = if (o.now - since >= UNREACHABLE_MS && !s.dismissed) Show.UNREACHABLE else Show.NONE
            return Step(s.copy(show = show, unreadSince = since))
        }
        val mayTry = s.triedAt == null || o.now - s.triedAt >= RETRY_MS
        if (o.feedback != GatedWrites.FEEDBACK_ACTIVE) {
            if (!o.ours) return Step(State(), done = true)
            // it reads off, but Driftwood's request (and the power-off prevention with it) was never taken back
            return if (mayTry) Step(State(triedAt = o.now), turnOff = true) else Step(State(triedAt = s.triedAt))
        }
        if (o.ours) {
            val since = if (s.show == Show.OURS) s.since else o.now
            val off = (!o.parked || o.now - since >= AUTO_OFF_MS) && mayTry       // driving: at once
            return Step(State(Show.OURS, since, triedAt = if (off) o.now else s.triedAt), turnOff = off)
        }
        // not Driftwood's: asked in Park only, until it is answered
        if (s.dismissed) return Step(s.copy(show = Show.NONE, unreadSince = null), done = true)
        return Step(State(if (o.parked) Show.OTHER else Show.NONE, o.now))
    }

    fun secondsLeft(s: State, now: Long): Int = ((AUTO_OFF_MS - (now - s.since)).coerceAtLeast(0) / 1000).toInt()

    const val TITLE = "Workshop Mode is still on"
    const val TITLE_UNREACHABLE = "Workshop Mode may still be on"

    fun text(s: State, now: Long): String = when (s.show) {
        Show.OURS -> "Camping mode isn't running, so nothing is watching the batteries. " +
            if (secondsLeft(s, now) > 0) "Driftwood turns Workshop Mode off in ${secondsLeft(s, now)} s."
            else "Driftwood is turning Workshop Mode off."
        Show.OTHER -> "It keeps the car powered until the batteries are empty, and camping mode isn't running. Turn it off?"
        Show.UNREACHABLE -> "Camping mode turned it on, and Driftwood can't reach the car to turn it off. It keeps trying. " +
            "Until then the car may stay on and use up its batteries. Check the car before you leave it."
        Show.NONE -> ""
    }
}

/**
 * The prompt about Workshop Mode (icc/CampingMode.kt starts it: at every start of Driftwood in the owner's build, and
 * when camping mode ended but couldn't turn it off): a large window over every app, never silent. Plain views; without
 * the overlay permission a message, and Settings, "Camping mode" shows it as well. It only ever turns Workshop Mode off.
 */
object WorkshopPrompt {
    private const val POLL_MS = 5_000L
    private const val SHOWN_POLL_MS = 1_000L
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var thread: Thread? = null
    @Volatile private var state = WorkshopPromptLogic.State()
    /** The two buttons (taps on the main thread, dealt with by the loop). */
    @Volatile private var offNow = false
    @Volatile private var dismissNow = false

    private fun log(m: String) {
        runCatching { Log.i("WorkshopPrompt", m) }
        runCatching { DriveLog.add("Workshop Mode: $m") }
    }

    /** Starts looking (once at a time; it ends by itself when there is nothing left to ask). */
    fun start(context: Context) {
        val c = context.applicationContext ?: context
        synchronized(lock) {
            if (thread?.isAlive == true) return
            state = WorkshopPromptLogic.State(); offNow = false; dismissNow = false
            thread = Thread({ loop(c) }, "workshop-prompt").apply { isDaemon = true; start() }
        }
    }

    private fun loop(c: Context) {
        try {
            while (true) {
                val o = WorkshopPromptLogic.Obs(SystemClock.elapsedRealtime(), CampingMode.workshopFeedback(),
                    CampingMode.ownsWorkshop(), CampingMode.active, WorkshopPromptLogic.parked(GatedWrites.read()))
                val before = state.show
                // "Leave it on" (not Driftwood's), or "OK" (the car can't be reached; Driftwood keeps trying)
                if (dismissNow) { dismissNow = false; state = state.copy(dismissed = true); log("prompt dismissed") }
                val step = WorkshopPromptLogic.step(state, o)
                state = step.state
                if (state.show != before) log("prompt ${state.show.name.lowercase()} (feedback ${GatedWrites.feedbackText(o.feedback)})")
                val asked = offNow
                offNow = false
                draw(c)
                if (step.turnOff || (asked && !o.camping)) {
                    val off = CampingMode.workshopOff(c, if (asked) "turned off by the owner" else "camping mode isn't running")
                    log("turned off ${if (asked) "by the owner" else "by Driftwood"}: ${if (off) "the car reads it off" else "not confirmed, trying again"}")
                    if (off) Messages.show(c, "Workshop Mode is off", MessageIcon.DONE)
                }
                if (step.done) return
                Thread.sleep(if (state.show == WorkshopPromptLogic.Show.NONE) POLL_MS else SHOWN_POLL_MS)
            }
        } catch (_: InterruptedException) {
        } catch (e: Throwable) {
            log("prompt stopped: ${e.message}")
        } finally {
            state = WorkshopPromptLogic.State()
            draw(c)
        }
    }

    // ---- the window (main thread) ----

    private var view: LinearLayout? = null
    private var title: TextView? = null
    private var text: TextView? = null
    private var second: TextView? = null
    private var offButton: TextView? = null
    private var toasted: WorkshopPromptLogic.Show? = null

    private fun draw(c: Context) {
        main.post {
            val s = state
            if (s.show == WorkshopPromptLogic.Show.NONE) { toasted = null; detach(); return@post }
            val msg = WorkshopPromptLogic.text(s, SystemClock.elapsedRealtime())
            if (view == null && !attach(c)) {
                if (toasted != s.show) { toasted = s.show; Messages.show(c, "${WorkshopPromptLogic.TITLE}. $msg", MessageIcon.WARNING) }
                return@post
            }
            val unreachable = s.show == WorkshopPromptLogic.Show.UNREACHABLE
            title?.text = org.oceanlive.nova.ui.Lang.t(if (unreachable) WorkshopPromptLogic.TITLE_UNREACHABLE else WorkshopPromptLogic.TITLE)
            text?.text = org.oceanlive.nova.ui.Lang.t(msg)
            offButton?.visibility = if (unreachable) View.GONE else View.VISIBLE
            second?.visibility = if (s.show == WorkshopPromptLogic.Show.OURS) View.GONE else View.VISIBLE
            second?.text = org.oceanlive.nova.ui.Lang.t(if (unreachable) "OK" else "Leave it on")
        }
    }

    private fun attach(c: Context): Boolean {
        if (!CampingWindows.allowed(c)) return false
        val d = c.resources.displayMetrics.density
        fun px(dp: Int) = Math.round(dp * d)
        fun button(label: String, fill: Long, ink: Long, tap: () -> Unit) = TextView(c).apply {
            this.text = org.oceanlive.nova.ui.Lang.t(label); textSize = 22f; setTextColor(ink.toInt()); typeface = Typeface.DEFAULT_BOLD
            setPadding(px(28), px(16), px(28), px(16))
            background = GradientDrawable().apply { cornerRadius = px(28).toFloat(); setColor(fill.toInt()) }
            setOnClickListener { tap() }
        }
        val t = TextView(c).apply { textSize = 28f; setTextColor(0xFFE8EEF4.toInt()); typeface = Typeface.DEFAULT_BOLD }
        val m = TextView(c).apply { textSize = 20f; setTextColor(0xFFE8EEF4.toInt()); setPadding(0, px(12), 0, px(22)) }
        val off = button("Turn it off now", 0xFF7FD3C4, 0xFF05080D) { offNow = true; text?.text = org.oceanlive.nova.ui.Lang.t("Turning Workshop Mode off…") }
        val other = button("Leave it on", 0xFF26313D, 0xFFE8EEF4) { dismissNow = true; detach() }
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(off, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = px(14) })
            addView(other)
        }
        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(32), px(28), px(32), px(28))
            background = GradientDrawable().apply { cornerRadius = px(28).toFloat(); setColor(0xF70E151E.toInt()); setStroke(px(2), 0xFFFFC46B.toInt()) }
            elevation = 10f * d
            addView(t); addView(m); addView(row)
        }
        val width = minOf(px(720), c.resources.displayMetrics.widthPixels - px(32))
        val lp = WindowManager.LayoutParams(
            width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,     // CampingWindows sets it
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER; this.title = "Driftwood workshop mode" }
        if (!CampingWindows.add(c, card, lp, CampingWindows.Level.PROMPT)) return false
        view = card; title = t; text = m; second = other; offButton = off
        return true
    }

    private fun detach() {
        view?.let { CampingWindows.remove(it) }
        view = null; title = null; text = null; second = null; offButton = null
    }
}
