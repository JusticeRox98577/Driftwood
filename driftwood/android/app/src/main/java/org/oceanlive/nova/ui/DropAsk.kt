package org.oceanlive.nova.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.TextButton

/** A card that stands over the page's top, no wider than its words need: the same in both of Driftwood's screens. */
@Composable
internal fun DropCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(30.dp)
    Column(modifier.widthIn(max = WIDE).shadow(18.dp, shape).background(if (Stock.on) Stock.colours.control else NovaColors.Panel.copy(alpha = 1f), shape)
        .then(if (Stock.on) Modifier else Modifier.border(1.dp, NovaColors.EdgeHi, shape)).padding(start = 26.dp, end = 22.dp, top = 20.dp, bottom = 18.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }, content = content)
}
private val WIDE = 560.dp

/**
 * A small question that drops down from the top and goes back up with the answer. [title], [line]: in the driver's language already.
 * [yes] null: nothing to agree to, it happens by itself unless [no] is tapped, which counts at once. [show] false: it goes back up. [atOnce]: [onYes]
 * doesn't wait until it is gone.
 */
@Composable
internal fun DropAsk(icon: NovaIcon, title: String, line: String?, yes: String?, modifier: Modifier = Modifier, no: String = "Not now", show: Boolean = true, atOnce: Boolean = false, onNo: () -> Unit, onYes: () -> Unit = {}) {
    val moves = LocalMotion.current
    val shown = remember { MutableTransitionState(!moves && show) }
    var answered by remember { mutableStateOf(false) }
    LaunchedEffect(show) { shown.targetState = show; if (show) answered = false }
    val scope = rememberCoroutineScope()
    fun answer(then: () -> Unit) {
        if (answered) return
        answered = true; shown.targetState = false
        scope.launch { if (moves) delay(OUT_MS.toLong()); then() }
    }
    AnimatedVisibility(shown, modifier, enter = slideInVertically(tween(320)) { -it } + fadeIn(tween(220)), exit = slideOutVertically(tween(OUT_MS)) { -it } + fadeOut(tween(OUT_MS))) {
        DropCard(Modifier.overPanel()) {
            val stock = Stock.on
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Icon(icon, if (stock) Stock.colours.on else NovaColors.Cyan, 40.dp)
                Column {
                    androidx.compose.material3.Text(title, color = if (stock) Stock.colours.ink else NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.Bold,
                        fontSize = if (stock) stockHeading(StockType.Body) else NovaType.Lead)
                    line?.let { androidx.compose.material3.Text(it, Modifier.padding(top = 2.dp), color = if (stock) Stock.colours.quiet else NovaColors.Muted, fontFamily = Body,
                        fontSize = if (stock) StockType.Small else NovaType.Secondary) }
                }
            }
            Row(Modifier.align(Alignment.End).padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { if (yes != null) answer(onNo) else if (!answered) { answered = true; onNo() } }) { Text(no) }
                if (yes != null) Button(onClick = { if (!atOnce) answer(onYes) else if (!answered) { answered = true; onYes() } }) { Text(yes) }
            }
        }
    }
}
private const val OUT_MS = 200
