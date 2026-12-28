package org.oceanlive.nova.icc

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import androidx.compose.ui.graphics.toArgb
import org.oceanlive.nova.ui.CornerStyle
import org.oceanlive.nova.ui.NovaLook

/**
 * Backgrounds for the plain Android views Nova draws outside Compose (the ICC's climate strip, the floating back
 * buttons), in the look's own corners: rounded (scaled by the look), round, or stepped like pixels (Arcade).
 */
internal object LookDrawables {
    /** A box with corners written for Ocean's [radius] px, in [look]'s corners. */
    fun box(look: NovaLook, fill: Int, stroke: Int, strokeWidth: Int, radius: Float): Drawable =
        if (look.corners == CornerStyle.PIXEL) PixelDrawable(fill, stroke, strokeWidth, radius * look.cornerScale)
        else GradientDrawable().apply { cornerRadius = radius * look.cornerScale; setColor(fill); setStroke(strokeWidth, stroke) }

    /** A button [size] px square: round on looks with round pills, else the look's square (rounded or stepped). */
    fun button(look: NovaLook, fill: Int, stroke: Int, strokeWidth: Int, size: Int): Drawable =
        if (look.roundPills) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill); setStroke(strokeWidth, stroke) }
        else box(look, fill, stroke, strokeWidth, size * .5f)

    /**
     * What a floating button is drawn with: its [line] and its [sign], both opaque, and the thin [rim] around them, their
     * opposite, for the ground that has their own colour.
     */
    data class Signs(val line: Int, val sign: Int, val rim: Int)

    private const val WHITE = 0xFFFFFFFF.toInt()

    /** Pure: how light a colour is, 0 to 1. */
    fun light(c: Int): Double = (.2126 * (c shr 16 and 0xFF) + .7152 * (c shr 8 and 0xFF) + .0722 * (c and 0xFF)) / 255

    /** White in a dark look; in a light one its own text colour, and its accent as the line where that is dark as well. */
    fun signs(look: NovaLook): Signs {
        val ink = look.palette.ink.toArgb() or 0xFF000000.toInt(); val accent = look.palette.accent.toArgb() or 0xFF000000.toInt()
        return if (light(ink) >= .5) Signs(WHITE, WHITE, 0xBF000000.toInt()) else Signs(if (light(accent) < .4) accent else ink, ink, 0xCCFFFFFF.toInt())
    }

    /** How far the line stands from the button's edge, px. */
    fun edge(density: Float): Int = Math.round(3 * density).coerceAtLeast(2)

    /** A floating button [size] px square, in [look]'s shape: a thin line with its rim outside, and nothing inside. (A rim on
     * both sides would be two rings on ground of the line's colour.) */
    fun ring(look: NovaLook, density: Float, size: Int): Drawable {
        val c = signs(look); val edge = edge(density)
        val line = Math.round(1.5f * density).coerceAtLeast(1); val rim = Math.round(density).coerceIn(1, edge)
        // one wide rim under the line, so no gap shows between them
        return LayerDrawable(arrayOf(button(look, 0, c.rim, line + rim, size - 2 * (edge - rim)), button(look, 0, c.line, line, size - 2 * edge))).apply {
            setLayerInset(0, edge - rim, edge - rim, edge - rim, edge - rim); setLayerInset(1, edge, edge, edge, edge)
        }
    }
}

/** A filled, outlined box with stair-stepped corners (3 steps), as PixelShape draws them in Compose. */
internal class PixelDrawable(fill: Int, stroke: Int, private val strokeWidth: Int, private val radius: Float) : Drawable() {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = fill }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = stroke; this.strokeWidth = strokeWidth.toFloat() }
    private val outer = Path()
    private val line = Path()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val r = radius.coerceAtMost(minOf(bounds.width(), bounds.height()) / 2f)
        steps(outer, bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), r)
        val h = strokeWidth / 2f
        steps(line, bounds.left + h, bounds.top + h, bounds.right - h, bounds.bottom - h, (r - h).coerceAtLeast(0f))
    }

    private fun steps(p: Path, l: Float, t: Float, rt: Float, b: Float, r: Float, n: Int = 3) {
        p.reset()
        if (r < 1f) { p.addRect(l, t, rt, b, Path.Direction.CW); return }
        val s = r / n
        p.moveTo(l + r, t); p.lineTo(rt - r, t)
        for (i in 0 until n) { p.lineTo(rt - r + (i + 1) * s, t + i * s); p.lineTo(rt - r + (i + 1) * s, t + (i + 1) * s) }
        p.lineTo(rt, b - r)
        for (i in 0 until n) { p.lineTo(rt - i * s, b - r + (i + 1) * s); p.lineTo(rt - (i + 1) * s, b - r + (i + 1) * s) }
        p.lineTo(l + r, b)
        for (i in 0 until n) { p.lineTo(l + r - (i + 1) * s, b - i * s); p.lineTo(l + r - (i + 1) * s, b - (i + 1) * s) }
        p.lineTo(l, t + r)
        for (i in 0 until n) { p.lineTo(l + i * s, t + r - (i + 1) * s); p.lineTo(l + (i + 1) * s, t + r - (i + 1) * s) }
        p.close()
    }

    override fun draw(canvas: Canvas) {
        canvas.drawPath(outer, fillPaint)
        if (strokeWidth > 0) canvas.drawPath(line, strokePaint)
    }

    override fun setAlpha(alpha: Int) { fillPaint.alpha = alpha; strokePaint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { fillPaint.colorFilter = colorFilter; strokePaint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
