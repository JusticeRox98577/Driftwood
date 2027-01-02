package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.icc.ButtonsHide
import org.oceanlive.nova.ui.kit.OutlinedButton

/** Settings, Driving side, "Floating buttons" (ICC): Off, the seconds they stay after a touch, or Always (icc/ButtonsHide.kt). */
@Composable
internal fun FloatingButtonsSetting(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    remember { ButtonsHide.load(context) }                        // also while the buttons are off in Android's settings
    val v = ButtonsHide.after
    fun step(up: Boolean) = ButtonsHide.set(context, (v + if (up) 1 else -1).coerceIn(ButtonsHide.OFF, ButtonsHide.ALWAYS))
    val less = v > ButtonsHide.OFF; val more = v < ButtonsHide.ALWAYS
    OneLine("Floating buttons", modifier, line = if (v == ButtonsHide.OFF) "Home stays where it is needed" else "How long they stay after a touch") {
        if (Stock.on) StockStepper(ButtonsHide.label(v), canLess = less, canMore = more, widest = WORDS, onStep = ::step)
        else Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { step(false) }, enabled = less) { Text("−") }
            OneWidth(WORDS, Modifier.padding(horizontal = 14.dp), { Text(it, fontSize = 18.sp, maxLines = 1) }) { Text(ButtonsHide.label(v), color = NovaColors.Ink, fontSize = 18.sp, maxLines = 1) }
            OutlinedButton(onClick = { step(true) }, enabled = more) { Text("+") }
        }
    }
}

private val WORDS = listOf(ButtonsHide.OFF, ButtonsHide.DEFAULT, ButtonsHide.ALWAYS).map(ButtonsHide::label)

/** [content] in a place as wide as the widest of [words], so a control doesn't change its width with its value. */
@Composable
internal fun OneWidth(words: List<String>, modifier: Modifier = Modifier, word: @Composable (String) -> Unit, content: @Composable () -> Unit) =
    Box(modifier, contentAlignment = Alignment.Center) {
        for (w in words) Box(Modifier.alpha(0f).clearAndSetSemantics { }) { word(w) }
        content()
    }
