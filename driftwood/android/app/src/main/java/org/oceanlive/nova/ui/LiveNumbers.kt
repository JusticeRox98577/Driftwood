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
 * Pure: [text] with its digits in [LiveNumberStyle]. Points and colons keep the text's font: they don't move the line, and
 * monospace ones are wide. Not [live]: the text as it is.
 */
fun liveNumbers(text: String, live: Boolean = true): AnnotatedString = if (!live) AnnotatedString(text) else buildAnnotatedString {
    var at = 0
    for (m in DIGITS.findAll(text)) {
        append(text.substring(at, m.range.first))
        withStyle(LiveNumberStyle) { append(m.value) }
        at = m.range.last + 1
    }
    append(text.substring(at))
}

private val DIGITS = Regex("[0-9]+")
