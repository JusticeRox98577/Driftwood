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

/** The same in OV Oops, which keeps its own type: that font's figures of equal width (its headings' stand-in has none, so it is the one its words are in). */
internal val OopsNumberStyle: SpanStyle get() = SpanStyle(fontFamily = Body, fontFeatureSettings = "tnum")

/**
 * [text] with its digits in [LiveNumberStyle], or as OV Oops has them. Points and colons keep the text's font: they don't move the line, and
 * monospace ones are wide. Not [live]: the text as it is.
 */
fun liveNumbers(text: String, live: Boolean = true): AnnotatedString {
    val text = Lang.t(text)
    if (!live) return AnnotatedString(text)
    return buildAnnotatedString {
    val style = if (Stock.on && StockArt.evenFigures) OopsNumberStyle else LiveNumberStyle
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
