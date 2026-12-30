package org.oceanlive.nova.icc

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb
import org.oceanlive.nova.ui.AppFonts
import org.oceanlive.nova.ui.MyFont
import org.oceanlive.nova.ui.StripStyle

/**
 * How the climate bar is drawn in a theme of the driver's own (Settings, Theme, "Make your own theme", Climate bar, Design).
 * [STANDARD] is the bar every other look has. The others are dark and flat, and each has a way of its own to show what is on.
 * The places, the pages and what a tap does are the same in all of them (icc/ClimatePages.kt).
 *
 * [bar], [ink] and [quiet] are its colours, 0xRRGGBB: the ground, numbers and words, and what is off. What is on has the theme's
 * accent. The driver's own go before them, and icc/ClimateColours.kt makes them all readable.
 */
enum class StripDesign(val title: String, val line: String, val font: MyFont?, val bar: Int?, val ink: Int?, val quiet: Int?,
    /** Whether it can be chosen; a theme that has another one keeps it. */
    val offered: Boolean = true) {
    STANDARD("Standard", "The bar as every theme has it", null, null, null, null),
    ECLIPSE("Eclipse", "A thin ring of light round what is on", MyFont.INTER, 0x000000, 0xFFF6EC, 0x9C9187),
    RIDGE("Ridge", "What is on stands in moonlight", MyFont.NUNITO, 0x090C19, 0xF2F4FC, 0x98A2C6, offered = false),
    INDEX("Index", "Words only", MyFont.GROTESK, 0x0A0B0D, 0xF3F5F7, 0x969CA3, offered = false),
    JOURNEY("Journey", "A line runs through, with a point where something is on", MyFont.INTER, 0x09080D, 0xF4F2FA, 0x958FA8, offered = false),
    SLATE("Slate", "Edge to edge tiles", MyFont.SORA, 0x15171A, 0xF4F6F7, 0xA2A8AE),
    NOCTURNE("Nocturne", "Fan and seat levels as bars", MyFont.GROTESK, 0x0B0708, 0xFFF1F3, 0xA98D93),
    BEAM("Beam", "What is on is lit from above", MyFont.INTER, 0x030405, 0xF2F6FA, 0x8D97A1)
}

/** Pure: a place in words, for the design that has no icons. */
internal fun stripWords(s: ClimatePages.Slot, l: ClimatePages.Look, r: ClimatePages.Readings): String = when (s) {
    is ClimatePages.Slot.Temp -> l.text ?: "–"
    ClimatePages.Slot.OpenClimate -> "Climate"
    ClimatePages.Slot.Fan -> "Fan ${l.text?.lowercase() ?: "–"}"
    ClimatePages.Slot.Volume -> if (r.muted) "Muted" else "Vol ${l.text ?: "–"}"
    is ClimatePages.Slot.Toggle -> when (s.control) {
        ClimateControl.Control.FRONT_DEFROST -> "Defrost"
        ClimateControl.Control.REAR_DEFROST -> "Rear defrost"
        ClimateControl.Control.WHEEL_HEAT -> "Wheel heat"
        ClimateControl.Control.RECIRC -> "Recirculate"
        ClimateControl.Control.AC -> "A/C"
        ClimateControl.Control.AUTO -> "Auto"
        else -> s.control.label
    }
    is ClimatePages.Slot.Seat -> (l.dots ?: 0).let { if (it > 0) "Seat $it" else "Seat" }
    is ClimatePages.Slot.SeatCool -> "Seat cooling"
    ClimatePages.Slot.MaxAc -> "Max A/C"
    is ClimatePages.Slot.Airflow -> when (r.airflow) { 1 -> "Face"; 2 -> "Face and feet"; 3 -> "Feet"; 4 -> "Feet and glass"; 5 -> "Windshield"; else -> "Air" }
}

/**
 * Draws the bar of a theme of the driver's own in the climate display's own pixels: on the bar itself (icc/ClimateOverlay.kt) and
 * small in Settings (ui/MyLookEditor.kt). What a place shows is measured and put in its middle, and made smaller where the font
 * or the size would bring it to the "−" and "+" beside it.
 */
internal class StripPainter(private val context: Context) {
    private val z = ClimatePages.Sizes
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = LINE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()
    private val path = Path()

    private var design = StripDesign.STANDARD
    private var font: MyFont? = null
    private var size = 1f
    private var ink = 0; private var mark = 0; private var quiet = 0; private var lit = 0; private var light = 0; private var onLit = 0; private var tile = 0; private var gap = 0

    /** Whether it stands flat from edge to edge, without the sheen of the usual bar. */
    val flat: Boolean get() = design != StripDesign.STANDARD

    fun wear(s: StripStyle, c: ClimateColours) {
        val f = s.font ?: s.design.font
        if (f != font || text.typeface == null) text.typeface = f?.let { AppFonts.strip(context, it) } ?: Typeface.DEFAULT_BOLD
        design = s.design; font = f; size = s.size
        ink = c.ink.toArgb(); mark = c.icon.toArgb(); quiet = c.quiet?.toArgb() ?: at(mark, 178); lit = c.onFill.toArgb(); light = c.light.toArgb(); onLit = c.onText.toArgb()
        tile = c.mid.toArgb(); gap = c.note.toArgb()
    }

    /** What lies under the whole bar and stays while a page slides. */
    fun ground(cv: Canvas, bar: RectF) {
        if (design == StripDesign.SLATE) { fill.shader = null; fill.color = gap; cv.drawRect(bar, fill) }
        if (design == StripDesign.JOURNEY) { fill.shader = null; fill.color = at(lit, 70); cv.drawRect(bar.left, bar.bottom - RAIL - 1f, bar.right, bar.bottom - RAIL + 1f, fill) }
    }

    /** Where the page dots are: at the foot, but for the design that has its line there. */
    fun dotsAt(bar: RectF): Float = when (design) { StripDesign.STANDARD -> bar.bottom - 5f; StripDesign.JOURNEY -> bar.top + 6f; else -> bar.bottom - 6f }

    /** One place, [w] wide round [cx] on [bar]. */
    fun place(cv: Canvas, bar: RectF, s: ClimatePages.Slot, l: ClimatePages.Look, rd: ClimatePages.Readings, cx: Float, w: Float, rhd: Boolean, fahrenheit: Boolean = false) {
        val on = l.tone == ClimatePages.Tone.ACTIVE
        val gone = l.tone == ClimatePages.Tone.UNAVAILABLE
        val cy = bar.centerY() - when (design) { StripDesign.JOURNEY -> 5f; StripDesign.STANDARD -> 2f; else -> 0f }
        val step = ClimatePages.adjustable(s)
        val at = ClimatePages.stepAt(w)
        val what = shown(s, l, rd, if (fahrenheit) z.WARMTH_F_PX else z.VALUE_PX)
        // between the "−" and the "+", clear of both; a place without them has all of its width
        val room = if (step) 2f * (w / 2f - at - STEP / 2f - CLEAR) else w - 16f
        measure(what, room)
        if (on) behind(cv, bar, cx, cy, w, maxOf(26f, wide / 2f + 9f)) else if (design == StripDesign.SLATE) tile(cv, bar, cx, w, tile)
        val picture = when { !on -> if (gone) at(quiet, 120) else quiet; else -> litColor(mark) }
        // numbers and words are what is read at a glance: bright also where the icon beside them is quiet
        val words = when { on -> litColor(ink); gone || design == StripDesign.INDEX && !step -> picture; else -> ink }
        icon.color = picture; icon.strokeWidth = if (on) LINE + .4f else LINE
        draw(cv, what, s, l, rd, cx, cy, words, rhd)
        if (step) {
            icon.color = if (flat) quiet else mark; icon.strokeWidth = 3f
            StripIcons.minus(cv, icon, cx - w / 2f + at, cy, STEP)
            StripIcons.plus(cv, icon, cx + w / 2f - at, cy, STEP)
        }
    }
    private fun litColor(own: Int) = when (design) { StripDesign.SLATE -> onLit; StripDesign.INDEX, StripDesign.NOCTURNE -> lit; else -> own }

    /** What a place shows: an icon [icon] wide (0: none), and after it words of [size] px or [bars] level bars (0: none). */
    private class What(val icon: Float, val words: String?, val size: Float = 0f, val bars: Int = 0, val level: Int = 0)

    private fun shown(s: ClimatePages.Slot, l: ClimatePages.Look, rd: ClimatePages.Readings, warmth: Float): What {
        if (design == StripDesign.INDEX) return What(0f, stripWords(s, l, rd), if (s is ClimatePages.Slot.Temp) warmth else z.WORD_PX)
        val sz = z.ICON_PX
        return when (s) {
            is ClimatePages.Slot.Temp -> What(0f, l.text ?: "–", warmth)
            ClimatePages.Slot.OpenClimate -> What(13f, "Climate", z.NAME_PX)
            ClimatePages.Slot.Fan -> rd.fan?.takeIf { design == StripDesign.NOCTURNE && !rd.fanOff && it > 0 }?.let { What(23f, null, bars = 7, level = it) } ?: What(23f, l.text ?: "–", z.VALUE_PX)
            ClimatePages.Slot.Volume -> What(20f, l.text ?: "–", z.VALUE_PX)
            is ClimatePages.Slot.Toggle -> when (s.control) {
                ClimateControl.Control.AC -> What(23f, "A/C", z.WORD_PX)
                ClimateControl.Control.FRONT_DEFROST, ClimateControl.Control.REAR_DEFROST, ClimateControl.Control.WHEEL_HEAT, ClimateControl.Control.RECIRC -> What(sz, null)
                else -> What(0f, l.text ?: s.control.label, z.WORD_PX)
            }
            is ClimatePages.Slot.Seat -> l.dots?.takeIf { design == StripDesign.NOCTURNE && it > 0 }?.let { What(sz, null, bars = 3, level = it) } ?: What(sz, null)
            is ClimatePages.Slot.SeatCool, is ClimatePages.Slot.Airflow -> What(sz, null)
            ClimatePages.Slot.MaxAc -> What(23f, "MAX", z.WORD_PX)
        }
    }

    /** How wide what was measured last is in all, and its words; the text size it fits with is in [text]; a row of bars is drawn [scale] as large. */
    private var wide = 0f
    private var wordsWide = 0f
    private var scale = 1f

    private fun measure(a: What, room: Float) {
        scale = 1f; wordsWide = 0f
        val t = a.words
        if (t == null) { wide = a.icon + if (a.bars > 0) BETWEEN + a.bars * PITCH - PITCH + BAR else 0f; if (wide > room) { scale = room / wide; wide = room }; return }
        text.textSize = a.size * size
        val before = if (a.icon > 0f) a.icon + BETWEEN else 0f
        wordsWide = text.measureText(t)
        if (before + wordsWide > room) {
            text.textSize = maxOf(SMALLEST, text.textSize * (room - before) / wordsWide)
            wordsWide = text.measureText(t)
            // no smaller than that: then the icon shrinks with it
            if (before + wordsWide > room) scale = room / (before + wordsWide)
        }
        wide = (before + wordsWide) * scale
    }

    private fun draw(cv: Canvas, a: What, s: ClimatePages.Slot, l: ClimatePages.Look, rd: ClimatePages.Readings, cx: Float, cy: Float, words: Int, rhd: Boolean) {
        cv.save(); cv.translate(cx, cy); cv.scale(scale, scale)
        val left = -wide / scale / 2f
        if (a.icon > 0f) picture(cv, s, l, rd, left + a.icon / 2f, a.bars > 0, rhd)
        val from = left + if (a.icon > 0f) a.icon + BETWEEN else 0f
        a.words?.let { text.color = words; cv.drawText(it, from + wordsWide / 2f, text.textSize * .35f, text) }
        if (a.bars > 0) levels(cv, from, a.bars, a.level)
        cv.restore()
    }

    private fun picture(cv: Canvas, s: ClimatePages.Slot, l: ClimatePages.Look, rd: ClimatePages.Readings, x: Float, bars: Boolean, rhd: Boolean) {
        val sz = z.ICON_PX
        when (s) {
            ClimatePages.Slot.OpenClimate -> StripIcons.thermometer(cv, icon, x, 0f, sz * .9f)
            ClimatePages.Slot.Fan -> StripIcons.fan(cv, icon, x, 0f, sz * .8f)
            ClimatePages.Slot.Volume -> StripIcons.speaker(cv, icon, x + 3f, 0f, sz * .8f, muted = rd.muted)
            is ClimatePages.Slot.Toggle -> when (s.control) {
                ClimateControl.Control.FRONT_DEFROST -> StripIcons.frontDefrost(cv, icon, x, 0f, sz)
                ClimateControl.Control.REAR_DEFROST -> StripIcons.rearDefrost(cv, icon, x, 0f, sz)
                ClimateControl.Control.WHEEL_HEAT -> StripIcons.wheelHeat(cv, icon, x, 0f, sz)
                ClimateControl.Control.RECIRC -> StripIcons.recirc(cv, icon, x, 0f, sz)
                ClimateControl.Control.AC -> StripIcons.snowflake(cv, icon, x, 0f, sz * .8f)
                else -> {}
            }
            is ClimatePages.Slot.Seat -> {
                StripIcons.seatHeat(cv, icon, x, if (bars) 0f else -4f, sz, null, mirror = !s.driver xor rhd)
                if (!bars) {
                    fill.shader = null
                    for (i in 0..2) { fill.color = if (i < (l.dots ?: 0)) icon.color else at(icon.color, 90); cv.drawCircle(x + (i - 1) * 8f, 15f, 2.4f, fill) }
                }
            }
            is ClimatePages.Slot.SeatCool -> StripIcons.seatCool(cv, icon, x, 0f, sz, mirror = !s.driver xor rhd)
            ClimatePages.Slot.MaxAc -> StripIcons.snowflake(cv, icon, x, 0f, sz * .8f)
            is ClimatePages.Slot.Airflow -> StripIcons.airflow(cv, icon, x, 0f, sz, rd.airflow, mirror = !s.driver xor rhd)
            is ClimatePages.Slot.Temp -> {}
        }
    }

    /** What shows that a place is on; [half]: half the width of what it shows, and a little air. */
    private fun behind(cv: Canvas, bar: RectF, cx: Float, cy: Float, w: Float, half: Float) {
        // a gradient is drawn as strong as the paint's color is: it may still have that of a faint dot
        fill.shader = null; fill.color = OPAQUE
        when (design) {
            StripDesign.STANDARD -> {
                val r = maxOf(z.ICON_PX * 1.1f, half)
                fill.shader = RadialGradient(cx, cy, r, intArrayOf(at(lit, ClimateColours.GLOW_ALPHA), at(lit, 0)), null, Shader.TileMode.CLAMP)
                cv.drawCircle(cx, cy, r, fill)
            }
            StripDesign.ECLIPSE -> for ((thick, alpha) in RING) {
                // light that fades outward, then the thin bright line
                box.set(cx - half, cy - 26f, cx + half, cy + 26f)
                ring.color = at(lit, alpha); ring.strokeWidth = thick
                cv.drawRoundRect(box, 26f, 26f, ring)
            }
            StripDesign.RIDGE -> {
                // a wide low moonrise at the bar's foot: a round light, flattened
                val k = 1.25f * maxOf(1f, half / 40f)
                cv.save(); cv.translate(cx, bar.bottom); cv.scale(k, 1f)
                fill.shader = RadialGradient(0f, 0f, 62f, intArrayOf(at(light, 235), at(light, 120), at(light, 0)), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
                cv.drawRect(-62f, -62f, 62f, 0f, fill)
                cv.restore()
            }
            StripDesign.JOURNEY -> {
                fill.color = at(lit, 70); cv.drawCircle(cx, bar.bottom - RAIL, 10f, fill)
                fill.color = lit; cv.drawCircle(cx, bar.bottom - RAIL, 6f, fill)
            }
            StripDesign.SLATE -> tile(cv, bar, cx, w, lit)
            StripDesign.BEAM -> {
                val foot = maxOf(60f, half + 18f); val top = foot * .26f
                path.reset(); path.moveTo(cx - top, bar.top); path.lineTo(cx + top, bar.top); path.lineTo(cx + foot, bar.bottom); path.lineTo(cx - foot, bar.bottom); path.close()
                fill.shader = LinearGradient(0f, bar.top, 0f, bar.bottom, at(light, 255), at(light, 0), Shader.TileMode.CLAMP)
                cv.drawPath(path, fill)
            }
            StripDesign.INDEX, StripDesign.NOCTURNE -> {}      // the words or the icon themselves are lit
        }
        fill.shader = null
    }

    private fun tile(cv: Canvas, bar: RectF, cx: Float, w: Float, color: Int) {
        fill.shader = null; fill.color = color
        cv.drawRect(cx - w / 2f + 2f, bar.top, cx + w / 2f - 2f, bar.bottom, fill)
    }

    /** [n] little bars from [x] on, each taller than the one before, the first [level] of them lit. */
    private fun levels(cv: Canvas, x: Float, n: Int, level: Int) {
        fill.shader = null
        for (i in 0 until n) {
            val h = 10f + 24f * i / (n - 1); val from = x + i * PITCH
            fill.color = if (i < level) lit else at(quiet, 90)
            box.set(from, -h / 2f, from + BAR, h / 2f); cv.drawRoundRect(box, 2f, 2f, fill)
        }
    }

    private fun at(c: Int, alpha: Int) = c and 0xFFFFFF or (alpha shl 24)

    private companion object {
        const val LINE = 2.6f
        const val OPAQUE = 0xFF shl 24
        /** How far the line of [StripDesign.JOURNEY] is from the bar's foot. */
        const val RAIL = 9f
        const val SMALLEST = 17f
        /** The "−" and "+": how wide, and how far what is between them stays away. */
        const val STEP = 18f
        const val CLEAR = 9f
        /** Between an icon and what is beside it; a level bar's width, and from one to the next. */
        const val BETWEEN = 8f
        const val BAR = 4f
        const val PITCH = 6.8f
        val RING = listOf(12f to 22, 7f to 48, 2.2f to 255)
    }
}
