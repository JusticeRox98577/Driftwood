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

    /** The see-through plate of a floating button: a third of black, whatever the look, so what is under it shows. */
    const val PLATE = 0x59000000
    /** Its light line, read on black; the soft dark edge around that is read on white. */
    const val LINE = 0xD9FFFFFF.toInt()
    /** The dark edge's outermost pixel; each one further in is that much darker. */
    private const val EDGE = 0x24000000

    /** The see-through ground of a floating button [size] px square, in [look]'s shape: [PLATE], [LINE], and a soft dark edge outside. */
    fun glass(look: NovaLook, density: Float, size: Int): Drawable {
        val edge = Math.round(3 * density).coerceAtLeast(2)
        // each ring reaches in under the light line, so no gap shows between them
        val rings = List(edge) { button(look, 0, EDGE, edge - it, size - 2 * it) }
        val plate = button(look, PLATE, LINE, Math.round(1.5f * density).coerceAtLeast(1), size - 2 * edge)
        return LayerDrawable((rings + plate).toTypedArray()).apply { for (i in 0..edge) setLayerInset(i, i, i, i, i) }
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
