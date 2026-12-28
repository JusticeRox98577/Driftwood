package org.oceanlive.nova.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.nav.GoKind
import org.oceanlive.nova.nav.GoWays
import org.oceanlive.nova.nav.NavHandoff

/*
 * The buttons that lead to a place, the same on every page: a charger, a planned trip, Home and Work. Which ones there are
 * says nav/GoButtons.kt; here is what a tap does.
 */

/** The picture tests': what leads to a place, in place of this device's own answer. */
internal var goWaysForPreview: GoWays? = null

/** What leads to a place here, asked off the main thread; again after a sign-in or sign-out and when the pages change. */
@Composable
internal fun rememberGoWays(): GoWays {
    if (LocalInspectionMode.current) return goWaysForPreview ?: GoWays()
    val context = LocalContext.current
    val hardware = LocalHardware.current
    val tabs = LocalTabs.current
    val account = org.oceanlive.nova.copilot.Copilot.status.collectAsState().value
    val ways by produceState(GoWays(), hardware, tabs, account) {
        value = withContext(Dispatchers.IO) { runCatching { NavHandoff.ways(context, hardware) }.getOrDefault(GoWays()) }
    }
    return ways
}

/**
 * What a tap on one of those buttons does, for the place's name and position. [byItself]: the way there starts by itself in
 * Park too (Home and Work are one tap); else only while driving, and in Park the driver taps Start. Those have only a name on
 * them, so where they can't lead there yet, a word says why.
 */
@Composable
internal fun rememberGoTo(byItself: Boolean = false): (GoKind, String, Double, Double) -> Unit {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val toast = LocalToast.current
    val navigate = Tab.NAVIGATE in LocalTabs.current
    return remember(context, openTab, toast, byItself, navigate) {
        { kind, name, lat, lon ->
            when (kind) {
                GoKind.GO -> { NavHandoff.go(context, name, lat, lon, byItself || NavHandoff.startsByItself(Hub.state.value.vehicle)); openTab(Tab.NAVIGATE) }
                GoKind.MAPS -> openMaps(context, lat, lon, name)?.let(toast)
                GoKind.SIGN_IN -> {
                    if (byItself) toast(org.oceanlive.nova.voice.VoiceReplies.SIGN_IN_FIRST)
                    // that page has the sign-in on it, and says what it is for
                    if (byItself && navigate) openTab(Tab.NAVIGATE) else { SettingsFocus.request("Copilot"); openTab(Tab.SETTINGS) }
                }
                GoKind.SHOW_NAVIGATE -> {
                    if (byItself) toast("Navigate is hidden. Turn it on here first, then I can take you there.")
                    SettingsFocus.request("Dock tabs"); openTab(Tab.SETTINGS)
                }
            }
        }
    }
}
