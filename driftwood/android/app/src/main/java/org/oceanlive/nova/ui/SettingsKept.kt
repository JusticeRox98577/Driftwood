package org.oceanlive.nova.ui

/**
 * Where Settings stands. CoastPlay hidden or opened beside it swaps Driftwood's own screen and the floating one, and the other
 * builds Settings anew: it goes on here, not at the page's start (the owner, 2027-01-01). Main thread.
 */
internal object SettingsKept {
    data class At(val more: Boolean = false, val down: Int = 0, val row: Int = -1, val place: String? = null, val dev: Boolean = false, val drive: Boolean = false, val help: Boolean = false)

    private var root = 0
    private var at: At? = null
    private val sections = HashMap<String, Boolean>()

    /** What the other screen had open; null: nothing, or it is this very [screen], whose page was begun anew on purpose. */
    fun from(screen: Int): At? = at?.takeIf { root != screen && screen != 0 }
    /** Whether the folding section [title] was open there. */
    fun section(screen: Int, title: String): Boolean? = sections[title]?.takeIf { from(screen) != null }

    fun note(screen: Int, change: At.() -> At) { if (screen == 0) return; at = (at ?: At()).change(); root = screen }
    fun fold(title: String, open: Boolean) { sections[title] = open }

    /** Settings was left for another page: the next time it starts as ever. */
    fun forget() { at = null; root = 0; sections.clear() }
}

/** Which of Driftwood's two screens this is; 0: a picture test, where each picture starts as new. */
@androidx.compose.runtime.Composable
internal fun rememberScreenId(): Int = if (androidx.compose.ui.platform.LocalInspectionMode.current) 0 else System.identityHashCode(androidx.compose.ui.platform.LocalView.current.rootView)
