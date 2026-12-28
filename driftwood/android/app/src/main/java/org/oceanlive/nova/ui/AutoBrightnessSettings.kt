package org.oceanlive.nova.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.ScreenLightRunner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.DriverDisplaySettings
import org.oceanlive.nova.icc.ScreenLight
import org.oceanlive.nova.icc.ScreenLightRunner.Shown

/** Pure: the words of "Automatic brightness" (icc/ScreenLight.kt). */
internal object AutoBrightnessText {
    const val WHAT = "The center screen follows the light outside. Move the brightness slider and it gets brighter or darker by day and by night"
    /** Said in every build but the owner's ([driver]): a driver display that stays dim by day isn't a fault then. */
    const val NOT_THERE = "The driver display doesn't follow yet"

    /** One line: what it does, or why it does nothing in this car. */
    fun line(s: Shown): String = when {
        !s.here -> "Fisker's launcher does this itself while it is there"
        !s.allowed -> "Android doesn't let Driftwood change the brightness yet"
        !s.seen -> "Waiting for the car's light sensor"
        else -> WHAT
    }
    /** [line] where nothing stands under it (OV Oops' Display page): with what becomes of the driver display. */
    fun alone(s: Shown, owner: Boolean): String = if (owner || !s.here || !s.seen || !s.allowed) line(s) else "The center screen follows the light outside. $NOT_THERE"

    /** What it does now; null: nothing to say. */
    fun now(s: Shown): String? = if (!s.works) null else if (s.lux == null) "The light isn't read now, so nothing gets darker"
        else "Light ${s.lux} lux" + (s.level?.let { ", screen $it %" } ?: "")

    /** What becomes of the driver display: it is set on the owner's own car only, as nobody has seen that in a car yet. */
    fun driver(s: Shown, owner: Boolean, step: Int?): String? = when {
        !s.here -> null
        !owner -> NOT_THERE
        step == null -> "Driver display: not set yet (not tried in a car yet)"
        else -> "Driver display: step $step of 10, never below ${ScreenLight.DRIVER_STEPS.first} (not tried in a car yet)"
    }
}

/** Settings, Quick settings, "Automatic brightness"; the switch is by the brightness slider as well (ui/QuickSettings.kt). */
@Composable
internal fun AutoBrightnessSetting() {
    val context = LocalContext.current
    val s by org.oceanlive.nova.icc.ScreenLightRunner.shown.collectAsState()
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        OnFirst(StockFirst.BRIGHTNESS) {
            SettingSwitch("Automatic brightness", AutoBrightnessText.line(s) + ".", s.on, { org.oceanlive.nova.icc.ScreenLightRunner.setOn(context, it) }, line = AutoBrightnessText.line(s))
        }
        BrightnessAccess(s)
        AutoBrightnessText.now(s)?.let { SettingStatus(it, Modifier.padding(top = 4.dp)) }
        AutoBrightnessText.driver(s, OwnerPreview.untriedCommands, DriverDisplaySettings.last(DriverDisplaySettings.Setting.BRIGHTNESS))
            ?.let { SettingStatus(it, Modifier.padding(top = 4.dp)) }
    }
}

/** Only a driver's tap opens Android. Permission is decided there, never inferred from the activity result. */
@Composable
internal fun BrightnessAccess(s: Shown) {
    if (!s.here || s.allowed) return
    val context = LocalContext.current
    val parked by rememberParked()
    var unavailable by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        ScreenLightRunner.refreshAccess()
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        SettingStatus(when {
            !parked -> "Put the car in Park to set up brightness access."
            unavailable -> "Android could not open this page. In Special app access, choose Modify system settings, then Driftwood."
            else -> "Modify system settings lets Driftwood change brightness and other Android settings."
        })
        if (parked) ChoiceChip("Open brightness access", on = false) {
            if (Driving.parked(Hub.state.value.vehicle)) {
                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + context.packageName))
                unavailable = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure
            }
        }
    }
}
