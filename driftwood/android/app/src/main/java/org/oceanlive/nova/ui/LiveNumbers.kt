package org.oceanlive.nova.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle

/**
 * Numbers that change while you look at them: download MB and %, time left, live volts and kW, counters, seconds. Their
 * digits all take the same width, so the line doesn't shift with every new value; words and units keep the text's font.
 * Not for clocks, trips, settings and other values that stand still.
 */
val LiveNumberStyle = SpanStyle(fontFamily = FontFamily.Monospace)

/**
 * The same where the words keep one font: with a font of the driver's choice (ui/AppFonts.kt), and in OV Oops. That font's
 * own figures of equal width, or Inter's where it has none.
 */
internal val OwnNumberStyle: SpanStyle get() = SpanStyle(fontFamily = if (evenFigures()) Body else Inter, fontFeatureSettings = "tnum")
/** Inter has them behind "tnum", Nunito Sans has no others; the car's font is measured. */
private fun evenFigures(): Boolean = when (AppFonts.shown) {
    AppFont.FISKER -> AppFonts.car?.even == true
    AppFont.THEME -> StockArt.evenFigures
    else -> true
}
/** Whether an updater's status line counts a download just now. */
internal fun isDownload(status: String): Boolean = status.startsWith("Downloading")

/**
 * [text] with its digits in [LiveNumberStyle] or [OwnNumberStyle]. Points and colons keep the text's font: they don't move the line, and
 * monospace ones are wide. Not [live]: the text as it is.
 */
fun liveNumbers(text: String, live: Boolean = true): AnnotatedString {
    val text = Lang.t(text)
    if (!live) return AnnotatedString(text)
    return buildAnnotatedString {
    val style = if (Themes.current.heading != FontFamily.Monospace && (Stock.on || Themes.current.mine == null && AppFonts.family != null)) OwnNumberStyle else LiveNumberStyle
    var at = 0
    for (m in DIGITS.findAll(text)) {
        append(text.substring(at, m.range.first))
        withStyle(style) { append(m.value) }
        at = m.range.last + 1
    }
    append(text.substring(at))
    }
}

private val DIGITS = Regex("[0-9]+")
