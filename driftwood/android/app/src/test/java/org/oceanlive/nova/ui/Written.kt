package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult

/** A word on a finished picture: how big it is written, in the picture's own units, and whether some of it is cut off. */
internal class Written(val text: String, val size: Float, val cut: Boolean, val font: Any?)

/** Shows [content] and reads every word that ends up on the picture into [into], as it was laid out. */
@Composable
internal fun Reading(into: MutableList<Written>, content: @Composable () -> Unit) {
    val root = LocalView.current as RootForTest
    Box(Modifier.onGloballyPositioned {
        into.clear()
        fun look(n: SemanticsNode) {
            if (!n.layoutInfo.isPlaced) return
            n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { get ->
                val got = mutableListOf<TextLayoutResult>(); get(got)
                for (r in got) into += Written(r.layoutInput.text.text, r.layoutInput.style.fontSize.value, cut(r), r.layoutInput.style.fontFamily)
            }
            n.children.forEach(::look)
        }
        look(root.semanticsOwner.unmergedRootSemanticsNode)
    }) { content() }
}

/** Dots at the end, lines that aren't shown, or letters that reach over the place's right edge or, with their tails, over its foot. */
private fun cut(r: TextLayoutResult): Boolean {
    if (r.multiParagraph.didExceedMaxLines || (0 until r.lineCount).any { r.isLineEllipsized(it) || r.getLineRight(it) - r.getLineLeft(it) > r.size.width + 1 }) return true
    val px = r.layoutInput.style.fontSize.value * r.layoutInput.density.density
    return r.lastBaseline + (if (r.layoutInput.text.text.any { it in "gjpqy" }) .2f else 0f) * px > r.size.height + 1
}
