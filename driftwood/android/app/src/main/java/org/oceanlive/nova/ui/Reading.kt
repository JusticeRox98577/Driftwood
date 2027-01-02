package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit

/*
 * Arabic reads from right to left. What is read does so everywhere: every text, and the pages made of texts (Settings, Help,
 * lists, questions), which have their names at the right and their controls at the left. Whatever shows the car or is moved by a
 * finger stays as it is in every language: left is the car's left on the climate, the seats, the car's pictures, maps, charts,
 * sliders and the driver display. So a screen is laid out from the left unless it says [AsRead].
 */

/** A page to read: from the right in a language that is read so. */
@Composable
internal fun AsRead(content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalLayoutDirection provides if (Lang.rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr, content = content)

/** A control or a picture, also on a page to read: left is left. */
@Composable
internal fun AsDriven(content: @Composable () -> Unit) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr, content = content)

/** An arrow back or on, turned round on a page read from the right. */
@Composable
internal fun Modifier.asRead(): Modifier = if (LocalLayoutDirection.current == LayoutDirection.Rtl) scale(-1f, 1f) else this

internal object Reading {
    /** Pure: [words] has Arabic letters. */
    fun arabic(words: CharSequence): Boolean = words.any { it in '\u0600'..'\u06FF' && it.isLetter() || it in '\uFB50'..'\uFDFF' || it in '\uFE70'..'\uFEFC' }

    /** Pure: the way [words] run, on a page laid out [page]: Arabic from the right, a value or a name ("−5°C") from the left, a lone sign ("›") as its page. */
    fun direction(words: CharSequence, page: LayoutDirection): TextDirection =
        if (arabic(words) || page == LayoutDirection.Rtl && words.none { it.isLetterOrDigit() }) TextDirection.Rtl else TextDirection.Ltr

    /** Pure: a value or a name inside an Arabic line, kept in one piece in its own direction: the minus stays before its number. */
    fun own(word: String): String = if (arabic(word) || word.all { it.isDigit() }) word else "\u2066$word\u2069"

    /** [words] for a plain view or canvas, which takes the way of a line from its first letter: an Arabic one may begin with a name. */
    fun line(words: String): String = if (Lang.rightToLeft && arabic(words)) "\u200F$words" else words

    /** [style] for [words]. A text stands on the side its page starts at, whichever way it runs. */
    @Composable
    fun style(words: CharSequence, style: TextStyle): TextStyle =
        if (!Lang.rightToLeft) style else style.copy(textDirection = direction(words, LocalLayoutDirection.current))

    /** Arabic letters are joined: air between them would tear the words apart. */
    fun spacing(words: CharSequence, asked: TextUnit): TextUnit = if (Lang.rightToLeft && asked != TextUnit.Unspecified && arabic(words)) TextUnit.Unspecified else asked

    @Composable
    fun align(asked: TextAlign?, style: TextStyle): TextAlign? {
        if (!Lang.rightToLeft) return asked
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        return when (asked ?: style.textAlign) {
            TextAlign.Center -> TextAlign.Center
            TextAlign.Left -> TextAlign.Left
            TextAlign.Right -> TextAlign.Right
            TextAlign.End -> if (rtl) TextAlign.Left else TextAlign.Right
            else -> if (rtl) TextAlign.Right else TextAlign.Left
        }
    }
}
