package org.oceanlive.nova.ui

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The tab open in Nova, for the whole process: the real Nova (MainActivity) and the floating one (icc/DriveOverlay.kt)
 * each draw their own NovaApp, and the floating one is made again each time it comes back (after the keyboard, a gear
 * change, Reverse). Both follow this, so a Nova that comes back shows the tab the owner was on, not Home, and the
 * real Nova under the floating one shows the same tab.
 */
object OpenTab {
    /** The last tab opened in either NovaApp (null until one is). Equal values are ignored, so the two settle at once. */
    val flow = MutableStateFlow<Tab?>(null)

    /** Pure: the tab a new NovaApp opens on: the last one opened when it's offered here, else [start], else Home. */
    fun startTab(remembered: Tab?, start: Tab, tabs: List<Tab>): Tab =
        remembered?.takeIf { it in tabs } ?: start.takeIf { it in tabs } ?: Tab.HOME
}
