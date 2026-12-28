package org.oceanlive.nova.icc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View

/**
 * The card of the driver display test (icc/InlayTest.kt): black, with a grid of eight by three named fields and a thin
 * frame round it all. Drawn once and still. Black lets the car's own half see-through parts look as they always do; lines
 * and letters are plain greys, bright enough to come through such a part, and never a warning light's colour. Everything is
 * in the display's own pixels.
 */
@SuppressLint("ViewConstructor")
internal class InlayCard(context: Context) : View(context) {
    private val line = Paint().apply { color = LINE; strokeWidth = LINE_W }
    private val frame = Paint().apply { color = LETTER; style = Paint.Style.STROKE; strokeWidth = FRAME_W }
    private val letter = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LETTER; textSize = LETTER_H; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(InlayDisplay.WIDTH, InlayDisplay.HEIGHT)

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        for (x in 1 until InlayTestRules.COLUMNS) c.drawLine(x * FIELD_W, 0f, x * FIELD_W, HIGH, line)
        for (y in 1 until InlayTestRules.ROWS) c.drawLine(0f, y * FIELD_H, WIDE, y * FIELD_H, line)
        val base = (FIELD_H - letter.ascent() - letter.descent()) / 2
        for (r in 0 until InlayTestRules.ROWS) for (k in 0 until InlayTestRules.COLUMNS) c.drawText(InlayTestRules.field(k, r), (k + .5f) * FIELD_W, r * FIELD_H + base, letter)
        c.drawRect(FRAME_W / 2, FRAME_W / 2, WIDE - FRAME_W / 2, HIGH - FRAME_W / 2, frame)
    }

    companion object {
        private const val WIDE = InlayDisplay.WIDTH.toFloat()
        private const val HIGH = InlayDisplay.HEIGHT.toFloat()
        const val FIELD_W = WIDE / InlayTestRules.COLUMNS
        const val FIELD_H = HIGH / InlayTestRules.ROWS
        private const val LINE_W = 4f
        private const val FRAME_W = 4f
        private const val LETTER_H = 76f
        const val LINE = 0xFF9EA3A8.toInt()
        const val LETTER = 0xFFE4E7EA.toInt()
    }
}
