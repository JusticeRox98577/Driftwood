package org.oceanlive.nova.message

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import org.oceanlive.nova.R
import org.oceanlive.nova.icc.LookDrawables
import org.oceanlive.nova.ui.NovaIcon
import org.oceanlive.nova.ui.NovaLook
import org.oceanlive.nova.ui.NunitoSans
import org.oceanlive.nova.ui.StockArt
import org.oceanlive.nova.ui.atSize

/** The message itself: an icon and words on a pill in the look's colours, shape and font. A plain view (no Compose host in a window). */
@SuppressLint("ViewConstructor")
internal class MessagePill(context: Context) : LinearLayout(context) {
    /** One dp; less on a small screen, where the words would else fill it. */
    private val d = resources.displayMetrics.let { minOf(it.density, minOf(it.widthPixels, it.heightPixels) / SMALLEST) }
    private fun px(dp: Int) = Math.round(dp * d)
    private val picture = ImageView(context)
    private val words = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, TEXT * d * resources.configuration.fontScale); includeFontPadding = false; maxLines = LINES; ellipsize = TextUtils.TruncateAt.END
        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE; hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(26), px(20), px(34), px(20))
        addView(picture, LayoutParams(px(ICON), px(ICON)).apply { marginEnd = px(GAP) })
        addView(words, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun say(m: Message, look: NovaLook) {
        val c = MessageColours.of(look, m.icon)
        words.text = org.oceanlive.nova.ui.Reading.line(org.oceanlive.nova.ui.Lang.t(m.text)).replace(UNIT, "$1\u00a0")
        words.setTextColor(c.ink.toArgb())
        words.typeface = org.oceanlive.nova.ui.AppFonts.face(context, 500) ?: StockArt.medium?.takeIf { look.stock }
            ?: runCatching { resources.getFont(if (look.body === NunitoSans) R.font.nunito_sans_semibold else R.font.inter) }.getOrDefault(Typeface.DEFAULT)
        picture.setImageDrawable(IconDrawable(m.icon.icon, c.icon.toArgb()))
        val line = px(2).coerceAtLeast(1)
        // half the height of one line: round ends, and the same corners when the words take more lines
        background = if (look.roundPills) GradientDrawable().apply { cornerRadius = 39 * d; setColor(c.fill.toArgb()); setStroke(line, c.line.toArgb()) }
            else LookDrawables.box(look, c.fill.toArgb(), c.line.toArgb(), line, 24 * d)
    }

    /**
     * Measures it for a screen [width] px wide: at most [SHARE] of it, beside its margins, and no wider than its longest line.
     * Each line is filled before the next one begins, so words that take more than one make a wide pill.
     */
    fun fit(width: Int) {
        val most = minOf(width - 2 * px(MARGIN), Math.round(width * SHARE), px(READABLE)).coerceAtLeast(1)
        val room = (most - paddingLeft - paddingRight - px(ICON) - px(GAP)).coerceAtLeast(1)
        words.maxWidth = room
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        measure(any, any)
        val l = words.layout
        if (l == null || l.lineCount < 2) return
        words.maxWidth = Math.ceil((0 until l.lineCount).maxOf { l.getLineWidth(it).toDouble() }).toInt().plus(1).coerceAtMost(room)
        measure(any, any)
    }

    /** Whether some of the words didn't fit (MessagePillScreensTest). */
    internal val cut: Boolean get() = words.layout?.let { l -> l.lineCount > LINES || (0 until l.lineCount).any { l.getEllipsisCount(it) > 0 } } ?: false

    private companion object {
        /** The space in "12 V": a line doesn't end there. */
        val UNIT = Regex("([0-9]) (?=(?:V|A|W|kW|kWh|km|mi|min|s|h|%)(?![A-Za-z]))")
        const val LINES = 6
        const val TEXT = 28
        const val ICON = 38
        const val GAP = 16
        const val MARGIN = 24
        const val SHARE = .85f
        /** Longer lines are hard to read: the car's upright screen stays below this, its turned one doesn't. */
        const val READABLE = 1150
        /** The shorter side, in dp, below which everything is drawn smaller. */
        const val SMALLEST = 672f
    }
}

/** One of the app's icons for a plain view, drawn as ui/Icons.kt draws it. */
private class IconDrawable(private val icon: NovaIcon, colour: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colour; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private var path: Path? = null

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        val by = minOf(bounds.width(), bounds.height()) / 24f
        path = atSize(icon.path, by)
        paint.style = if (icon.filled) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = 1.8f * by
    }
    override fun draw(canvas: Canvas) {
        val p = path ?: return
        val n = canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat()); canvas.drawPath(p.asAndroidPath(), paint); canvas.restoreToCount(n)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
