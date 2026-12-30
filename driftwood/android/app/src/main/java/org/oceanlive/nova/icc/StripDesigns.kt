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

/**
 * How the climate bar is drawn in a theme of the driver's own (Settings, Theme, "Make your own theme", Climate bar, Design).
 * [STANDARD] is the bar every other look has. The others are dark and flat, and each has a way of its own to show what is on.
 * The places, the pages and what a tap does are the same in all of them (icc/ClimatePages.kt).
 *
 * [bar], [lit], [ink] and [quiet] are its colours, 0xRRGGBB: the ground, what is on, numbers and words, and what is off. The
 * driver's own go before them, and icc/ClimateColours.kt makes them all readable.
 */
enum class StripDesign(val title: String, val line: String, val font: Font, val bar: Int?, val lit: Int?, val ink: Int?, val quiet: Int?) {
    STANDARD("Standard", "The bar as every theme has it", Font.USUAL, null, null, null, null),
    ECLIPSE("Eclipse", "A thin ring of light round what is on", Font.INTER, 0x000000, 0xFFE3C0, 0xFFF6EC, 0x9C9187),
    RIDGE("Ridge", "What is on stands in moonlight", Font.NUNITO, 0x090C19, 0x7686D6, 0xF2F4FC, 0x98A2C6),
    INDEX("Index", "Words only", Font.GROTESK, 0x0A0B0D, 0xC5F0FF, 0xF3F5F7, 0x969CA3),
    JOURNEY("Journey", "A line runs through, with a point where something is on", Font.INTER, 0x09080D, 0xCFC4FF, 0xF4F2FA, 0x958FA8),
    SLATE("Slate", "Edge to edge tiles; what is on turns light", Font.SORA, 0x15171A, 0xE6EAED, 0xF4F6F7, 0xA2A8AE),
    NOCTURNE("Nocturne", "Fan and seat levels as bars", Font.GROTESK, 0x0B0708, 0xFF9DB0, 0xFFF1F3, 0xA98D93),
    BEAM("Beam", "What is on is lit from above", Font.INTER, 0x030405, 0x7F9DBA, 0xF2F6FA, 0x8D97A1);

    enum class Font { USUAL, INTER, NUNITO, GROTESK, SORA }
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

/** Draws the designs in the climate display's own pixels: on the bar itself (icc/ClimateOverlay.kt) and small in Settings (ui/MyLookEditor.kt). */
internal class StripPainter(private val context: Context) {
    private val z = ClimatePages.Sizes
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = LINE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val box = RectF()
    private val path = Path()

    private var design = StripDesign.STANDARD
    private var ink = 0; private var quiet = 0; private var lit = 0; private var light = 0; private var onLit = 0; private var tile = 0; private var gap = 0

    fun wear(d: StripDesign, c: ClimateColours) {
        if (d != design || text.typeface == null) text.typeface = AppFonts.strip(context, d.font) ?: Typeface.DEFAULT_BOLD
        design = d
        ink = c.ink.toArgb(); quiet = (c.quiet ?: c.ink).toArgb(); lit = c.onFill.toArgb(); light = c.light.toArgb(); onLit = c.onText.toArgb()
        tile = c.mid.toArgb(); gap = c.note.toArgb()
    }

    /** What lies under the whole bar and stays while a page slides. */
    fun ground(cv: Canvas, bar: RectF) {
        if (design == StripDesign.SLATE) { fill.shader = null; fill.color = gap; cv.drawRect(bar, fill) }
        if (design == StripDesign.JOURNEY) { fill.shader = null; fill.color = at(lit, 70); cv.drawRect(bar.left, bar.bottom - RAIL - 1f, bar.right, bar.bottom - RAIL + 1f, fill) }
    }

    /** Where the page dots are: at the foot, but for the design that has its line there. */
    fun dotsAt(bar: RectF): Float = if (design == StripDesign.JOURNEY) bar.top + 6f else bar.bottom - 6f

    /** One place, [w] wide round [cx] on [bar]. */
    fun place(cv: Canvas, bar: RectF, s: ClimatePages.Slot, l: ClimatePages.Look, rd: ClimatePages.Readings, cx: Float, w: Float, rhd: Boolean) {
        val on = l.tone == ClimatePages.Tone.ACTIVE
        val gone = l.tone == ClimatePages.Tone.UNAVAILABLE
        val cy = bar.centerY() - if (design == StripDesign.JOURNEY) 5f else 0f
        if (on) behind(cv, bar, cx, cy, w, half(s)) else if (design == StripDesign.SLATE) tile(cv, bar, cx, w, tile)
        val mark = when {
            !on -> if (gone) at(quiet, 120) else quiet
            design == StripDesign.SLATE -> onLit
            design == StripDesign.INDEX || design == StripDesign.NOCTURNE -> lit
            else -> ink
        }
        // numbers and words are what is read at a glance: bright also where the icon beside them is quiet
        val word = if (on || gone) mark else ink
        icon.color = mark; icon.strokeWidth = if (on) LINE + .4f else LINE
        val step = ClimatePages.adjustable(s)
        val room = if (step) w - 2 * minOf(ClimatePages.STEP_HIT_PX, w / 3f) + 34f else w - 16f
        if (design == StripDesign.INDEX) say(cv, stripWords(s, l, rd), cx, cy, if (s is ClimatePages.Slot.Temp) 32f else 25f, if (step) ink else mark, room)
        else picture(cv, s, l, rd, cx, cy, word, room, rhd)
        if (step) {
            val hit = minOf(ClimatePages.STEP_HIT_PX, w / 3f)
            icon.color = quiet; icon.strokeWidth = 3f
            StripIcons.minus(cv, icon, cx - w / 2f + hit / 2f, cy, 18f)
            StripIcons.plus(cv, icon, cx + w / 2f - hit / 2f, cy, 18f)
        }
    }

    private fun picture(cv: Canvas, s: ClimatePages.Slot, l: ClimatePages.Look, rd: ClimatePages.Readings, cx: Float, cy: Float, word: Int, room: Float, rhd: Boolean) {
        val sz = z.ICON_PX
        when (s) {
            is ClimatePages.Slot.Temp -> say(cv, l.text ?: "–", cx, cy, 32f, word, room)
            ClimatePages.Slot.OpenClimate -> {
                // the two of them in the middle, however wide the font is
                text.textSize = 22f
                val wide = text.measureText("Climate")
                StripIcons.thermometer(cv, icon, cx - wide / 2f - 5f, cy, sz * .9f); say(cv, "Climate", cx + 11f, cy, 22f, word, wide)
            }
            ClimatePages.Slot.Fan -> {
                val level = rd.fan?.takeIf { !rd.fanOff && it > 0 }
                if (design == StripDesign.NOCTURNE && level != null) {
                    StripIcons.fan(cv, icon, cx - 29f, cy, sz * .8f)
                    levels(cv, cx - 9f, cy, 7, level, 10f, 4f)
                } else { StripIcons.fan(cv, icon, cx - 16f, cy, sz * .8f); say(cv, l.text ?: "–", cx + 18f, cy, z.TEXT_PX, word, 46f) }
            }
            ClimatePages.Slot.Volume -> { StripIcons.speaker(cv, icon, cx - 14f, cy, sz * .8f, muted = rd.muted); say(cv, l.text ?: "–", cx + 20f, cy, z.TEXT_PX, word, 44f) }
            is ClimatePages.Slot.Toggle -> when (s.control) {
                ClimateControl.Control.FRONT_DEFROST -> StripIcons.frontDefrost(cv, icon, cx, cy, sz)
                ClimateControl.Control.REAR_DEFROST -> StripIcons.rearDefrost(cv, icon, cx, cy, sz)
                ClimateControl.Control.WHEEL_HEAT -> StripIcons.wheelHeat(cv, icon, cx, cy, sz)
                ClimateControl.Control.RECIRC -> StripIcons.recirc(cv, icon, cx, cy, sz)
                ClimateControl.Control.AC -> { StripIcons.snowflake(cv, icon, cx - 26f, cy, sz * .8f); say(cv, "A/C", cx + 16f, cy, 24f, word, 52f) }
                else -> say(cv, l.text ?: s.control.label, cx, cy, 24f, word, room)
            }
            is ClimatePages.Slot.Seat -> {
                val level = l.dots ?: 0
                val mirror = !s.driver xor rhd
                if (design == StripDesign.NOCTURNE && level > 0) {
                    StripIcons.seatHeat(cv, icon, cx - 18f, cy, sz, null, mirror)
                    levels(cv, cx + 12f, cy, 3, level, 16f, 8f)
                } else {
                    StripIcons.seatHeat(cv, icon, cx, cy - 4f, sz, null, mirror)
                    fill.shader = null
                    for (i in 0..2) { fill.color = if (i < level) icon.color else at(icon.color, 90); cv.drawCircle(cx + (i - 1) * 8f, cy + 15f, 2.4f, fill) }
                }
            }
            is ClimatePages.Slot.SeatCool -> StripIcons.seatCool(cv, icon, cx, cy, sz, mirror = !s.driver xor rhd)
            ClimatePages.Slot.MaxAc -> { StripIcons.snowflake(cv, icon, cx - 30f, cy, sz * .8f); say(cv, "MAX", cx + 16f, cy, 24f, word, 56f) }
            is ClimatePages.Slot.Airflow -> StripIcons.airflow(cv, icon, cx, cy, sz, rd.airflow, mirror = !s.driver xor rhd)
        }
    }

    /** Half the width of what a place shows, for the ring round it. */
    private fun half(s: ClimatePages.Slot): Float = when {
        s == ClimatePages.Slot.MaxAc -> 60f
        s is ClimatePages.Slot.Toggle && s.control == ClimateControl.Control.AC -> 56f
        s is ClimatePages.Slot.Toggle && s.control == ClimateControl.Control.AUTO -> 50f
        else -> 26f
    }

    /** What shows that a place is on. */
    private fun behind(cv: Canvas, bar: RectF, cx: Float, cy: Float, w: Float, half: Float) {
        fill.shader = null
        when (design) {
            StripDesign.ECLIPSE -> for ((wide, alpha) in RING) {
                // light that fades outward, then the thin bright line
                box.set(cx - half, cy - 26f, cx + half, cy + 26f)
                ring.color = at(lit, alpha); ring.strokeWidth = wide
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
            else -> {}      // Index and Nocturne: the words or the icon themselves are lit
        }
        fill.shader = null
    }

    private fun tile(cv: Canvas, bar: RectF, cx: Float, w: Float, color: Int) {
        fill.shader = null; fill.color = color
        cv.drawRect(cx - w / 2f + 2f, bar.top, cx + w / 2f - 2f, bar.bottom, fill)
    }

    /** [n] little bars, each [step] taller than the one before, the first [level] of them lit. */
    private fun levels(cv: Canvas, x: Float, cy: Float, n: Int, level: Int, first: Float, step: Float) {
        fill.shader = null
        for (i in 0 until n) {
            val h = first + i * step; val at = x + i * 8f
            fill.color = if (i < level) lit else at(quiet, 90)
            box.set(at, cy - h / 2f, at + 5f, cy + h / 2f); cv.drawRoundRect(box, 2f, 2f, fill)
        }
    }

    /** Words in the middle of [cy], made smaller until they fit in [room]. */
    private fun say(cv: Canvas, t: String, cx: Float, cy: Float, size: Float, color: Int, room: Float) {
        text.color = color; text.textSize = size
        val wide = text.measureText(t)
        if (wide > room) text.textSize = maxOf(SMALLEST, size * room / wide)
        cv.drawText(t, cx, cy + text.textSize * .35f, text)
    }

    private fun at(c: Int, alpha: Int) = c and 0xFFFFFF or (alpha shl 24)

    private companion object {
        const val LINE = 2.6f
        /** How far the line of [StripDesign.JOURNEY] is from the bar's foot. */
        const val RAIL = 9f
        const val SMALLEST = 18f
        val RING = listOf(12f to 22, 7f to 48, 2.2f to 255)
    }
}
