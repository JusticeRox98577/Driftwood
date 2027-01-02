package org.oceanlive.nova.icc

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.oceanlive.nova.ui.Lang
import org.oceanlive.nova.ui.StripArt
import org.oceanlive.nova.ui.StripPic
import org.oceanlive.nova.ui.StripPictures

/** What a look draws and does itself in the climate strip's view (ClimateOverlay.StripView). Main thread; whatever it throws ends it. */
internal interface StripFace {
    /** The whole strip, with [note] over it. */
    fun draw(cv: Canvas, note: String?)
    fun touch(e: MotionEvent)
    /** Which of its views it shows. */
    val page: Int get() = 0
    /** Something was done or said on it: the view that shows stays for a while longer. */
    fun used() {}
    /** The screens are dark: it stands on its first view when they come back. */
    fun rest() {}
    /** Another look, or it failed: nothing of it may run on. */
    fun gone()
}

/**
 * The Stock look's strip (icc/StockStripPages.kt says what is where), drawn into [host]: the enabled views stand side by
 * side and slide with the finger, and so does the bright part of the scroll bar. Nothing is made while it slides: the
 * pictures are bitmaps, and what a view shows is worked out only when it changes.
 *
 * [act]: a tap that reaches the car or the main screen; false: it wasn't taken, and nothing lights up for it. [noteOff]: the
 * note is to go away. [failed]: the strip can't be drawn.
 */
internal class StockStripFace(
    private val host: View, private val state: () -> Shown, private val act: (StockStripPages.Act) -> Boolean, private val noteOff: () -> Unit,
    private val failed: (Throwable) -> Unit, private val pictures: StripPictures = StripArt,
    adjustEnabled: Boolean = false,
) : StripFace {
    /** What it shows. */
    data class Shown(val readings: ClimatePages.Readings, val fahrenheit: Boolean, val rhd: Boolean, val has: StockClimate.Offers)

    private val p = StockStripPages
    private val main = Handler(Looper.getMainLooper())
    private var ended = false
    private var count = p.pageCount(adjustEnabled)

    // ---- the pictures ----

    private var cars: StripArt? = null
    /** For what the car's haven't come for yet. */
    private var ours: StripArt? = null
    private fun art(p: StripPic): StripArt.Ready? = cars?.get(p) ?: ours?.get(p)

    /** The car's own pictures take too long: ours until they come. */
    private val oursDue = Runnable {
        runCatching {
            if (cars?.whole != true) pictures.ours(host.context) { got ->
                handed(got) { a -> if (cars?.whole != true) { ours = a; if (cars == null) write(a) else host.invalidate() } }
            }
        }.onFailure(failed)
    }

    private fun carsCame(a: StripArt) {
        cars = a
        if (a.whole) { main.removeCallbacks(oursDue); ours = null }
        write(a)
    }

    /** Whatever goes wrong with what was handed over ends this strip, not Driftwood. */
    private fun handed(got: StripArt?, take: (StripArt) -> Unit) {
        if (!ended) runCatching { take(got ?: error("no pictures")) }.onFailure(failed)
    }

    /** The font that came with [a]. */
    private fun write(a: StripArt) {
        word.typeface = a.face
        // figures and capitals stand with their middle on the line the pictures are centred on
        word.textSize = 100f
        word.getTextBounds("0", 0, 1, bounds)
        capital = bounds.height() / 100f
        marksFor = null; notedFor = null
        host.invalidate()
    }

    override fun gone() {
        ended = true
        for (r in listOf(oursDue, back, dim, fanHold)) main.removeCallbacks(r)
        anim?.cancel(); anim = null; cars = null; ours = null
    }

    // ---- drawing ----

    private val word = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.6f; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val bounds = Rect()
    private val tints = StockStripPages.Ink.entries.associateWith { PorterDuffColorFilter(it.argb, PorterDuff.Mode.SRC_IN) }
    /** A figure's height as a part of the text size. */
    private var capital = .72f
    private val width: (String, Float) -> Float = { t, size -> word.textSize = size; word.measureText(t) }

    private var marksFor: Shown? = null
    private val marks = arrayOfNulls<List<StockStripPages.Mark>>(StockStripPages.PAGES)
    private fun marks(page: Int, s: Shown): List<StockStripPages.Mark> {
        if (s != marksFor) { marks.fill(null); marksFor = s; beside = null }
        return marks[page] ?: p.marks(page, s.readings, s.fahrenheit, s.rhd, s.has, width).also { marks[page] = it }
    }

    /** The note that shows (as it was drawn last), and its pill for the view it was made for. */
    private var noteText: String? = null
    private var noted: StockStripPages.Note? = null
    private var notedFor: Pair<String, Int>? = null
    private fun noted(english: String): StockStripPages.Note {
        val text = Lang.t(english)
        val key = text to page
        return noted?.takeIf { notedFor == key } ?: p.note(text, page, width).also { noted = it; notedFor = key; beside = null }
    }
    /** What stays of the view beside the note, kept while both stand still. */
    private var beside: StockStripPages.Beside? = null
    private fun beside(n: StockStripPages.Note, view: Int, s: Shown): StockStripPages.Beside {
        val marks = marks(view, s)
        val still = view == page && at == page.toFloat()
        beside?.let { if (still) return it }
        return p.beside(n, view, marks, s.rhd, s.has, (view - at) * p.W, width).also { beside = if (still) it else null }
    }

    override fun draw(cv: Canvas, note: String?) {
        cv.drawColor(Color.BLACK)
        // the display is as wide as its layout; another one shows the same, larger or smaller
        val sx = host.width / p.W; val sy = host.height / p.H
        if (sx != 1f || sy != 1f) cv.scale(sx, sy)
        noteText = note
        val s = state()
        val pill = note?.let { noted(it) }
        for (view in 0 until count) {
            val dx = (view - at) * p.W
            if (dx <= -p.W || dx >= p.W) continue
            cv.save(); cv.translate(dx, 0f)
            lit?.let { (from, to) -> if (view == litOn) { box.set(from, p.LIT_TOP, to, p.LIT_BOTTOM); fill.color = TRACK; cv.drawRoundRect(box, LIT_ROUND, LIT_ROUND, fill) } }
            for (m in if (pill == null) marks(view, s) else beside(pill, view, s).shown) draw(cv, m)
            cv.restore()
        }
        val r = (p.BAR_BOTTOM - p.BAR_TOP) / 2
        fill.color = TRACK; cv.drawRoundRect(p.BAR_LEFT, p.BAR_TOP, p.BAR_LEFT + p.BAR_W, p.BAR_BOTTOM, r, r, fill)
        val left = p.thumb(at, count)
        fill.color = THUMB; cv.drawRoundRect(left, p.BAR_TOP, left + p.BAR_W / count, p.BAR_BOTTOM, r, r, fill)
        if (pill != null) pill(cv, pill)
    }

    private fun draw(cv: Canvas, m: StockStripPages.Mark) { when (m) {
        is StockStripPages.Pic -> if (m.pic in StripPic.SEAT_LEFT_0..StripPic.SEAT_RIGHT_3) {
            val left = m.pic <= StripPic.SEAT_LEFT_3
            val level = m.pic.ordinal - StripPic.seat(left, 0).ordinal
            val mid = m.x + m.pic.w / 2f
            // Draw the seat without the bitmap's background or dots. Mirror the gauge toward the center.
            val inward = if (left) 1f else -1f
            line.color = StockStripPages.Ink.WHITE.argb
            StripIcons.seatHeat(cv, line, mid - inward * 9f, 35f, 72f, level = null, mirror = !left)
            val x = mid + inward * 31f
            for (i in 0..2) {
                val bottom = 56f - 17f * i
                fill.color = if (i < level) StockStripPages.Ink.HEAT.argb else TRACK
                cv.drawRoundRect(x - 5f, bottom - 13f, x + 5f, bottom, 3f, 3f, fill)
            }
        } else art(m.pic)?.let { a ->
            picture.colorFilter = m.ink?.let { tints.getValue(it) }
            cv.drawBitmap(a.image, m.x + a.dx, m.y + a.dy, picture)
        }
        is StockStripPages.Word -> {
            word.color = m.ink.argb; word.textSize = m.size
            word.textAlign = when (m.align) { StockStripPages.Align.LEFT -> Paint.Align.LEFT; StockStripPages.Align.MIDDLE -> Paint.Align.CENTER; StockStripPages.Align.RIGHT -> Paint.Align.RIGHT }
            cv.drawText(m.text, m.x, p.MID_Y + capital * m.size / 2, word)
        }
        is StockStripPages.Sign -> {
            line.color = StockStripPages.Ink.STEP.argb
            val h = p.SIGN_PX / 2
            cv.drawLine(m.x - h, p.MID_Y, m.x + h, p.MID_Y, line)
            if (m.plus) cv.drawLine(m.x, p.MID_Y - h, m.x, p.MID_Y + h, line)
        }
    } }

    /** A note: a black pill with a thin grey edge. */
    private fun pill(cv: Canvas, n: StockStripPages.Note) {
        val r = (p.NOTE_BOTTOM - p.NOTE_TOP) / 2
        box.set((p.W - n.w) / 2, p.NOTE_TOP, (p.W + n.w) / 2, p.NOTE_BOTTOM)
        fill.color = Color.BLACK; cv.drawRoundRect(box, r, r, fill)
        box.inset(.75f, .75f)
        line.color = TRACK; val w = line.strokeWidth; line.strokeWidth = 1.5f
        cv.drawRoundRect(box, r, r, line)
        line.strokeWidth = w
        word.color = Color.WHITE; word.textSize = n.size; word.textAlign = Paint.Align.CENTER
        val step = n.size * 1.2f
        for ((i, l) in n.lines.withIndex())
            cv.drawText(org.oceanlive.nova.ui.Reading.line(l), p.W / 2, (p.NOTE_TOP + p.NOTE_BOTTOM) / 2 + (i - (n.lines.size - 1) / 2f) * step + capital * n.size / 2, word)
    }

    /** The touched place, lit up for a moment behind its sign: a tap was taken. */
    private var lit: Pair<Float, Float>? = null
    private var litOn = 0
    private val dim = Runnable { lit = null; host.invalidate() }

    // ---- sliding and taps ----

    /** The view it shows, or slides to. */
    override var page = StockStripPages.STOCK
        private set
    /** Where it stands: 0 the first view, 2 the last, and between them. */
    private var at = 0f
    private var anim: ValueAnimator? = null
    /** A finger is on it that came down on it; what is left of one that was there before counts for nothing. */
    private var down = false
    private var downX = 0f
    private var downY = 0f
    private var from = 0f
    private var swiped = false
    /** It was sliding as the finger came down: that finger holds it, it doesn't press what happened to be there. */
    private var caught = false
    /** The finger came down on a note: it takes the note away, and presses nothing under it. */
    private var onNote = false

    private var heldFan = false
    private val fanHold = Runnable {
        if (down && !ended && !swiped && !caught && !onNote && page == p.STOCK) {
            heldFan = true
            tap(downX, auto = true)
        }
    }

    override fun touch(e: MotionEvent) {
        val x = if (host.width > 0) e.x * p.W / host.width else e.x
        if (e.actionMasked != MotionEvent.ACTION_MOVE ||
            ClimatePages.gesture(x - downX, e.y - downY) != ClimatePages.Gesture.TAP) main.removeCallbacks(fanHold)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                caught = anim?.isRunning == true || SystemClock.uptimeMillis() - wentBack < p.JUST_MOVED_MS
                onNote = noteText?.let { t -> beside(noted(t), page, state()).let { x >= it.left && x < it.right } } ?: false
                anim?.cancel(); anim = null
                down = true; downX = x; downY = e.y; from = at; swiped = false
                main.removeCallbacks(back)
                heldFan = false
                if (!caught && !onNote && page == p.STOCK) {
                    val s = state()
                    val place = p.places(page, s.rhd, s.has).firstOrNull { x >= it.left && x < it.right }
                    if (place?.item == StockStripPages.Item.FAN) main.postDelayed(fanHold, 550L)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> { down = false; slideTo(page); used() }
            MotionEvent.ACTION_MOVE -> if (down && (swiped || ClimatePages.swiping(x - downX, e.y - downY))) {
                swiped = true
                at = p.follow(from, x - downX, count)
                host.invalidate()
            }
            MotionEvent.ACTION_UP -> if (down) {
                down = false
                val dx = x - downX; val dy = e.y - downY
                when (ClimatePages.gesture(dx, dy)) {
                    ClimatePages.Gesture.NEXT_PAGE, ClimatePages.Gesture.PREVIOUS_PAGE -> slideTo(ClimatePages.afterSwipe(page, dx, pages = count))
                    ClimatePages.Gesture.TAP -> { slideTo(page); if (!heldFan && ClimatePages.tapAfter(swiped)) { if (onNote) noteOff() else if (!caught) tap(downX) } }
                    ClimatePages.Gesture.NONE -> slideTo(page)
                }
                used()
            }
            MotionEvent.ACTION_CANCEL -> { down = false; slideTo(page); used() }
        }
    }

    private fun tap(x: Float, auto: Boolean = false) {
        val s = state()
        val target = p.target(x, page, s.rhd, s.has)
        val t = if (auto) target.copy(act = StockStripPages.Act.AutoOn) else target
        when (t.act) {
            StockStripPages.Act.None -> return
            StockStripPages.Act.ToAdjust -> if (p.ADJUST < count) slideTo(p.ADJUST) else return
            else -> {
                if (!act(t.act)) return
                val temperatureWidth = if (page == p.STOCK && t.act == StockStripPages.Act.Sync) {
                    val x = if (t.left == 0f) p.EDGE else p.W - p.EDGE
                    val number = marks(page, s).firstOrNull { it is StockStripPages.Word && it.x == x } as? StockStripPages.Word
                    number?.let { width(it.text, it.size) }
                } else null
                lit = p.lit(t, page, s.rhd, s.has, temperatureWidth); litOn = page
                main.removeCallbacks(dim); main.postDelayed(dim, p.LIT_MS)
                host.invalidate()
            }
        }
        if (auto) host.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) else host.performClick()
    }

    /** Changing the setting cancels a gesture or animation targeting a page which may no longer exist. */
    fun setAdjustPage(enabled: Boolean) {
        val pages = p.pageCount(enabled)
        if (pages == count || ended) return
        count = pages
        main.removeCallbacks(fanHold)
        down = false
        lit = null
        show(if (page < count) page else p.STOCK)
        at = page.toFloat()
        used()
        host.invalidate()
    }

    private fun show(next: Int) {
        host.contentDescription = "Climate strip, view ${next + 1} of $count: ${p.title(next)}"
        page = next
        anim?.cancel(); anim = null
    }

    private fun slideTo(requested: Int) {
        val next = requested.coerceIn(0, count - 1)
        show(next)
        if (at == next.toFloat()) { host.invalidate(); return }
        anim = ValueAnimator.ofFloat(at, next.toFloat()).apply {
            duration = SLIDE_MS
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { at = it.animatedValue as Float; host.invalidate() }
            start()
        }
    }

    // ---- back to the first view, where the defrosts are ----

    /** When it last went back by itself (uptime ms). */
    private var wentBack = Long.MIN_VALUE / 2
    private val back = Runnable { if (!down && !ended) { wentBack = SystemClock.uptimeMillis(); slideTo(p.STOCK) } }

    // a note is up for less than that, so none is when it goes
    override fun used() { main.removeCallbacks(back); if (page != p.STOCK && !down && !ended) main.postDelayed(back, p.RETURN_MS) }

    override fun rest() {
        main.removeCallbacks(fanHold)
        down = false
        if (page == p.STOCK && at == 0f) return
        main.removeCallbacks(back)
        show(p.STOCK); at = 0f; host.invalidate()
    }

    // last, when everything it draws with is there
    init {
        show(p.STOCK)
        val now = pictures.now(host.context)
        if (now != null) carsCame(now) else {
            main.postDelayed(oursDue, WAIT_MS)
            pictures.load(host.context) { got -> handed(got) { carsCame(it) } }
        }
    }

    /** Pictures for the tests: the strip standing at [where] (0..2, and between them). */
    internal fun standAt(where: Float) { at = where.coerceIn(0f, count - 1f); show(Math.round(at)) }

    private companion object {
        /** How long a picture's place may stay empty while the car's own is read. */
        const val WAIT_MS = 300L
        const val SLIDE_MS = 220L
        const val LIT_ROUND = 12f
        const val TRACK = 0xFF434546.toInt()
        const val THUMB = 0xFFD6D7DC.toInt()
    }
}
