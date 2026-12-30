package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext

/** Settings, Language: every language Driftwood's screens have, each with its flag, and the car's own. */
@Composable
fun LanguageSettings() {
    val context = LocalContext.current
    val choice by Lang.choice.collectAsState()
    val all = Tongue.entries
    SettingPick(
        "Language", all.map { it.label } + "Car's language", all.indexOf(Tongue.of(choice)).takeIf { it >= 0 } ?: all.size,
        line = "The words on Driftwood's screens", lay = ChoiceRow.FLOW,
    ) { i ->
        Lang.set(context, all.getOrNull(i)?.code ?: Lang.SYSTEM)
        (context as? android.app.Activity)?.recreate()
    }
}
