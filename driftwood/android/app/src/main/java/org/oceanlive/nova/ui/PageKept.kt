package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow

/**
 * Where a page stands, for Driftwood's other screen: CoastPlay closed or opened beside it swaps Driftwood's own screen and the floating
 * one, and the other builds the page anew (see [SettingsKept], [EnergyKept]). Only in memory, and only until another page is opened. Main thread.
 */
internal object PageKept {
    class Said(val screen: Int, val value: Any?)
    private val said = HashMap<Pair<Tab, String>, Said>()

    /** What the other screen last had for [name] on [tab]; null: nothing, or it was this very [screen], whose page begins anew on purpose. */
    fun from(screen: Int, tab: Tab, name: String): Said? = said[tab to name]?.takeIf { it.screen != screen && screen != 0 }
    fun note(screen: Int, tab: Tab, name: String, value: Any?) { if (screen != 0) said[tab to name] = Said(screen, value) }
    /** [tab] is shown: the others start as ever the next time. */
    fun shown(tab: Tab) { said.keys.removeAll { it.first != tab } }
}

/** A state of [tab]'s page that goes on in Driftwood's other screen. [saved]: in Android's saved state too, as rememberSaveable (only what fits into that, and nothing private). */
@Composable
internal fun <T> rememberKept(tab: Tab, name: String, vararg keys: Any?, saved: Boolean = true, first: () -> T): MutableState<T> {
    val screen = rememberScreenId()
    val state = if (saved) rememberSaveable(*keys) { mutableStateOf(first()) } else remember(*keys) { mutableStateOf(first()) }
    @Suppress("UNCHECKED_CAST")
    remember(state) { PageKept.from(screen, tab, name)?.let { state.value = it.value as T } }
    LaunchedEffect(state) { snapshotFlow { state.value }.collect { PageKept.note(screen, tab, name, it) } }
    return state
}
