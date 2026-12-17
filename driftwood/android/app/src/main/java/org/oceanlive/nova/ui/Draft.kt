package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable

/**
 * Text typed into a field for a saved value (a key, a token). It survives the floating Nova being made again
 * (icc/DriveOverlay.kt keeps its state for a few minutes), but only while the saved value is the one the typing
 * started from: a value saved since (in the real Nova, in Park) wins over an old draft, so Save never writes an
 * old key back.
 */
object Draft {
    /** Pure: what the field shows: the typed [draft] while the saved value is still [base], else the saved value [stored]. */
    fun shown(draft: String, base: String?, stored: String): String = if (base == stored) draft else stored
}

/** A field's text for the saved value [stored] (null: not read yet, the field waits for it). See [Draft]. */
@Composable
fun rememberDraft(stored: String?): MutableState<String> {
    val base = rememberSaveable { mutableStateOf(stored) }
    val draft = rememberSaveable { mutableStateOf(stored.orEmpty()) }
    LaunchedEffect(stored) {
        if (stored != null && base.value != stored) { draft.value = Draft.shown(draft.value, base.value, stored); base.value = stored }
    }
    return draft
}
