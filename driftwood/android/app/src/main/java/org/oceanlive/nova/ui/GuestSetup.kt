package org.oceanlive.nova.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.cluster.ClusterConfig
import org.oceanlive.nova.cluster.Units
import org.oceanlive.nova.profile.Profiles
import org.oceanlive.nova.ui.kit.Button
import org.oceanlive.nova.ui.kit.OutlinedButton

/**
 * A guest just took the wheel (profile/Profiles.kt): what somebody new to this car sets first, on one page. In Park; once the
 * car drives it goes by itself. Seat and mirrors have only the car's own buttons so far, so it says that.
 */
@Composable
internal fun GuestSetupHost() {
    val s by Profiles.state.collectAsState()
    if (!s.settingUp || s.picker) return
    val moving = org.oceanlive.nova.car.Driving.knownDriving(org.oceanlive.nova.Hub.state.collectAsState().value.vehicle)
    if (moving) { LaunchedEffect(Unit) { Profiles.setUp() }; return }
    val open = LocalOpenTab.current
    GuestSetup(tabs = LocalTabs.current, onOpen = { Profiles.setUp(); open(it) }, onDone = { Profiles.setUp() })
}

@Composable
internal fun GuestSetup(tabs: Collection<Tab>, onOpen: (Tab) -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val units = ClusterConfig.settings.collectAsState().value.units
    Box(Modifier.fillMaxSize().overPanel().background(NovaColors.Deep)
        .clickable(interactionSource = null, indication = null) { }) {
        Backdrop()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 40.dp, vertical = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.fillMaxWidth().widthIn(max = 1000.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Text("Welcome", fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 40.sp, color = NovaColors.Ink)
                Text("Set up the car for this drive. Nothing is saved.", fontSize = 20.sp, color = NovaColors.Muted)
                Part("Steering wheel") { SteeringWheelControls(guest = true) }
                Part("Seat and mirrors") { Text("Adjust them with the car's own buttons.", fontSize = 18.sp, color = NovaColors.Muted) }
                Part("Units") {
                    SettingChoices(listOf("Miles", "Kilometers"), if (units == Units.MI) 0 else 1) { ClusterConfig.setUnits(context, if (it == 0) Units.MI else Units.KM) }
                }
                if (Tab.CLIMATE in tabs || Tab.MEDIA in tabs) Part("Climate and phone") {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (Tab.CLIMATE in tabs) OutlinedButton(onClick = { onOpen(Tab.CLIMATE) }) { Text("Climate") }
                        if (Tab.MEDIA in tabs) OutlinedButton(onClick = { onOpen(Tab.MEDIA) }) { Text("Connect a phone") }
                    }
                }
                Button(onClick = onDone) { Text("Done") }
            }
        }
    }
}

@Composable
private fun Part(title: String, content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth().glass(rounded(24.dp), CardFill).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(title, fontFamily = Body, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = NovaColors.Ink)
    content()
}
