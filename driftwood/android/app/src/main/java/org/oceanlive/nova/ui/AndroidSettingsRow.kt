package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.icc.DarkSettingsRunner

/** Settings, Theme, on the Ocean's own screen: Android's Settings dark with a dark look (icc/DarkSettings.kt). [page]: on OV Oops' first view of Display. */
@Composable
internal fun AndroidSettingsRow(page: Boolean = false) {
    if (LocalPlatform.current != org.oceanlive.nova.Platform.ICC) return
    val context = LocalContext.current
    val s by DarkSettingsRunner.shown.collectAsState()
    val note = if (s.on && s.waits) "Starts after the screen's next restart" else "Dark when your theme is dark, light when it's light"
    val set = { on: Boolean -> DarkSettingsRunner.setOn(context, on) }
    if (Stock.on) StockSettingAs("Android Settings match the theme", "Android Settings match the theme", line = note, page = page) {
        StockSwitch(s.on, set, Modifier.semantics { contentDescription = "Android Settings match the theme" })
    } else SettingSwitch("Android Settings match the theme", note, s.on, set, Modifier.padding(top = 18.dp))
}
