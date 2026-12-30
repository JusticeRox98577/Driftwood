package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.phone.Calls

/** Settings, "Phone": the Phone page's own switch, and the wheel's button. Only where the page is offered. */
@Composable
internal fun PhoneSettings() {
    val context = LocalContext.current
    val toast = LocalToast.current
    val switches by Calls.switches.collectAsState()
    val on = remember(switches) { Calls.enabled(context) }
    val turnOn = rememberPhoneSwitch { it?.let(toast) }
    SettingSwitch("Calls on this screen", "Calls, contacts and recent calls of the phone that is connected by Bluetooth. They stay in the car.", on,
        { if (it) turnOn() else Calls.setEnabled(context, false) }, line = "Your phone's calls and contacts; they stay in the car")
    if (on) PhoneWheel(Modifier.padding(top = 12.dp))
}

/** "Phone button on the wheel": also behind the page's "More". */
@Composable
internal fun PhoneWheel(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val switches by Calls.switches.collectAsState()
    val on = remember(switches) { Calls.wheel(context) }
    SettingSwitch("Phone button on the wheel", "It answers and hangs up while Fisker's launcher is hidden. First press it in Settings, Car buttons, Press a button: it has to say key 284.",
        on, { Calls.setWheel(context, it) }, modifier, line = "Answers and hangs up. Check first that Car buttons calls it key 284")
}
