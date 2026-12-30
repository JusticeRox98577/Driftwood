package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext

/** Settings, Language: English or Ukrainian for Driftwood's screens, each with its flag. */
@Composable
fun LanguageSettings() {
    val context = LocalContext.current
    val options = listOf("Car's language", "🇺🇸 English", "🇺🇦 Українська")
    val choice by Lang.choice.collectAsState()
    val selected = when (choice) {
        Lang.EN -> 1
        Lang.UK -> 2
        else -> 0
    }
    SettingPick(
        "Language", options, selected,
        line = "Ukrainian for Driftwood's screens",
    ) { i ->
        Lang.set(context, when (i) { 1 -> Lang.EN; 2 -> Lang.UK; else -> Lang.SYSTEM })
        (context as? android.app.Activity)?.recreate()
    }
}
