package org.oceanlive.nova.icc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import androidx.compose.ui.graphics.toArgb
import org.oceanlive.nova.icc.FloatingGroup.Rect
import org.oceanlive.nova.icc.FloatingGroup.Side
import org.oceanlive.nova.ui.Themes

/**
 * What the floating buttons do, in a word beside each, over a dimmed Driftwood: once, in Park, when the buttons are first
 * there (or this is), and again from Help. Any touch ends it; one on a button does that button's job as well.
 *
 * The rules are pure (ButtonHintsTest); BackButtonService.kt looks at the car and has the window, [ButtonHintsView] draws.
 */
object ButtonHints {
    /** In the buttons' own settings file: it was really on the screen ([SEEN_MS]). */
    const val SEEN = "hintsSeen"
    /** Everything has to be clear this long before it comes up by itself. */
    const val CALM_MS = 2_000L
    /** On the screen this long, it was seen. */
    const val SEEN_MS = 1_000L

    /**
     * The car and the screen now. [ocean]: the Ocean's own screen; [awake]: it is on; [parked]: P is read, and nothing says that the car
     * moves; [lock]: the car's driving lock is up; [camera]: a view of the car's cameras is open; [question]: Android asks something (a
     * phone's pairing code); [own]: Driftwood is what is in front, so no dialog of anyone else's; [busy]: Driftwood itself asks or
     * shows something over its pages (the tour, "Who's driving?", the voice); [still]: the buttons are all up, and nobody drags them.
     */
    data class Look(val ocean: Boolean, val awake: Boolean, val parked: Boolean, val reverse: Boolean, val lock: Boolean, val camera: Boolean, val call: Boolean,
                    val question: Boolean, val own: Boolean, val busy: Boolean, val still: Boolean)

    /** Pure: whether it may be on the screen. A gear that isn't read is not Park. */
    fun clear(l: Look): Boolean = l.ocean && l.awake && l.parked && l.own && l.still && !l.reverse && !l.lock && !l.camera && !l.call && !l.question && !l.busy

    /** Pure: when it comes up by itself. One that ended before it was seen waits for the next Park. */
    class Once {
        private var clearSince: Long? = null
        private var tried = false

        /** One look. [seen]: it was, some time; [left]: a gear other than P is read. */
        fun due(clear: Boolean, seen: Boolean, left: Boolean, now: Long): Boolean {
            if (left) tried = false
            if (!clear || seen || tried) { clearSince = null; return false }
            val since = clearSince ?: now.also { clearSince = it }
            return now - since >= CALM_MS
        }
        /** It came up. */
        fun shown() { tried = true; clearSince = null }
    }

    /** Pure: the word beside the button [tag] (FloatingGroup.ORDER); [toDriftwood]: a tap on swap opens Driftwood now. */
    fun word(tag: String, toDriftwood: Boolean): String? = when (tag) {
        "mic_" -> "Voice"
        "" -> "Back"
        "home_" -> "Driftwood"
        "swap_" -> if (toDriftwood) "Driftwood" else "CoastPlay"
        else -> null
    }

    /** Pure: what holding does, a line each. [fisker]: Fisker's screen is on this car (without it holding opens nothing). */
    fun holds(tags: List<String>, fisker: Boolean): List<String> {
        val voice = "mic_" in tags
        return listOfNotNull(
            "Hold Voice for Driftwood's Settings".takeIf { voice },
            (if (voice) "Hold any other for Fisker's screen" else "Hold any of them for Fisker's screen").takeIf { fisker && tags.any { it != "mic_" } },
        )
    }

    /** Pure: the side of the buttons that has room for words, on a screen [w] wide. */
    fun side(button: Rect, w: Int): Side = if (button.x + button.w / 2 <= w / 2) Side.RIGHT else Side.LEFT

    /** Where the words stand, and the lines about holding (null: none). */
    data class Place(val words: List<Rect>, val note: Rect?)

    /**
     * Pure: each word ([words]: width and height) beside its button, [gap] from it; the [note] under the stack, or over it
     * where the clear band of [area] ends there, else beside the words.
     */
    fun place(buttons: List<Rect>, words: List<Pair<Int, Int>>, note: Pair<Int, Int>?, area: FloatingGroup.Area, gap: Int): Place {
        if (buttons.isEmpty()) return Place(emptyList(), null)
        val side = side(buttons.first(), area.w)
        val at = buttons.zip(words) { b, (w, h) -> Rect(if (side == Side.RIGHT) b.x + b.w + gap else b.x - gap - w, b.y + (b.h - h) / 2, w, h) }
        if (note == null) return Place(at, null)
        val (w, h) = note
        val stackLeft = buttons.minOf { it.x }; val stackRight = buttons.maxOf { it.x + it.w }
        val first = buttons.minOf { it.y }; val last = buttons.maxOf { it.y + it.h }
        val top = area.top + area.margin; val bottom = area.h - area.bottom - area.margin
        val under = last + 2 * gap; val over = first - 2 * gap - h
        var x = if (side == Side.RIGHT) stackLeft else stackRight - w
        val y = when {
            under + h <= bottom -> under
            over >= top -> over
            else -> {
                x = if (side == Side.RIGHT) at.maxOf { it.x + it.w } + 2 * gap else at.minOf { it.x } - 2 * gap - w
                ((first + last - h) / 2).coerceIn(top, (bottom - h).coerceAtLeast(top))
            }
        }
        return Place(at, Rect(x.coerceIn(0, (area.w - w).coerceAtLeast(0)), y, w, h))
    }
}

/**
 * The words over the whole screen ([ButtonHints]), under the buttons' own windows. [buttons]: where those are on the screen, with their
 * [words]; [holds]: the lines about holding. It takes every touch that isn't on a button, so none reaches what is under it, and
 * says so once the finger is up again ([touched]). [shown]: it has been on the screen for [ButtonHints.SEEN_MS].
 */
@SuppressLint("ViewConstructor")
internal class ButtonHintsView(context: Context, private val buttons: List<Rect>, words: List<String>, holds: List<String>,
                               private val area: FloatingGroup.Area, private val shown: () -> Unit = {}, private val touched: () -> Unit = {}) : View(context) {
    private val dp = resources.displayMetrics.density
    @Suppress("DEPRECATION") private val sp = resources.displayMetrics.scaledDensity

    private class Card(val text: StaticLayout, val padX: Int, val padY: Int) {
        val size = (0 until text.lineCount).maxOf { kotlin.math.ceil(text.getLineWidth(it)).toInt() } + 2 * padX to text.height + 2 * padY
    }
    private fun card(text: String, size: Float, bold: Boolean, padX: Float, padY: Float): Card {
        val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size * sp; if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }
        val room = (area.w - 2 * area.margin - 2 * padX * dp).toInt().coerceAtLeast(1)
        return Card(StaticLayout.Builder.obtain(text, 0, text.length, ink, room).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false)
            .setLineSpacing(4 * dp, 1f).build(), (padX * dp).toInt(), (padY * dp).toInt())
    }
    private val names = words.map { card(it, 24f, true, 16f, 9f) }
    private val note = holds.takeIf { it.isNotEmpty() }?.let { card(it.joinToString("\n"), 20f, false, 18f, 13f) }
    private val at = ButtonHints.place(buttons, names.map { it.size }, note?.size, area, (12 * dp).toInt())

    init { contentDescription = (words + holds + "Tap to close").joinToString(". ") }

    private var drawn = false
    private val seen = Runnable { shown() }
    private val here = IntArray(2)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!drawn) { drawn = true; postDelayed(seen, ButtonHints.SEEN_MS) }
        canvas.drawColor(DIM)
        getLocationOnScreen(here)                                  // the buttons' places are the screen's, not this window's
        canvas.translate(-here[0].toFloat(), -here[1].toFloat())
        names.zip(at.words).forEach { (c, r) -> draw(canvas, c, r) }
        if (note != null && at.note != null) draw(canvas, note, at.note)
    }

    private fun draw(canvas: Canvas, c: Card, r: Rect) {
        val look = Themes.current
        LookDrawables.box(look, look.palette.navy.copy(alpha = 1f).toArgb(), look.palette.edge.toArgb(), dp.toInt().coerceAtLeast(1), 18 * dp)
            .apply { setBounds(r.x, r.y, r.x + r.w, r.y + r.h) }.draw(canvas)
        c.text.paint.color = look.palette.ink.toArgb()
        canvas.save()
        canvas.translate((r.x + c.padX).toFloat(), (r.y + c.padY).toFloat())
        c.text.draw(canvas)
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) touched()
        return true
    }

    override fun onDetachedFromWindow() { removeCallbacks(seen); super.onDetachedFromWindow() }

    private companion object { const val DIM = 0xA6000000.toInt() }
}
