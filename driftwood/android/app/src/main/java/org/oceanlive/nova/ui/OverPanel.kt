package org.oceanlive.nova.ui

import android.graphics.Rect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import kotlin.math.roundToInt

/**
 * What Driftwood shows over CoastPlay's panel. Touches on the panel go through Driftwood's window to CoastPlay ([PanelHost]), so a
 * card that lies over it has to say where it is, or its buttons can be seen and not pressed.
 */
internal class OverPanel {
    private data class Place(val area: Rect, val page: Boolean)
    private val places = mutableStateMapOf<Any, Place>()
    /** On the screen, each only while it is shown. */
    val areas: List<Rect> get() = places.values.map { it.area }
    /** Those that are drawn with the page itself, where the opening for CoastPlay is cut out of it ([PanelWindow.frame]). */
    val onPage: List<Rect> get() = places.values.filter { it.page }.map { it.area }
    fun at(key: Any, area: Rect, page: Boolean = false) {
        val now = Place(area, page)
        if (area.isEmpty) places.remove(key) else if (places[key] != now) places[key] = now
    }
    fun gone(key: Any) { places.remove(key) }
}

/**
 * On the visible part of a card that can lie over the panel, never on a full page's empty frame: CoastPlay gets no touch there.
 * [page]: the card is part of the page the opening is cut out of, and has to be left out of the opening to be seen at all.
 */
internal fun Modifier.overPanel(over: OverPanel? = null, page: Boolean = false): Modifier = composed {
    val to = over ?: LocalPanelWindow.current?.over ?: return@composed Modifier
    val key = remember { Any() }
    DisposableEffect(to, key) { onDispose { to.gone(key) } }
    Modifier.onGloballyPositioned { at ->
        val p = at.positionOnScreen()
        val x = p.x.roundToInt(); val y = p.y.roundToInt()
        to.at(key, Rect(x, y, x + at.size.width, y + at.size.height), page)
    }
}
