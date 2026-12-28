package org.oceanlive.nova.ui

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.oceanlive.nova.OwnerPreview
import org.oceanlive.nova.icc.ClimateOverlay
import org.oceanlive.nova.icc.DriveSide
import org.oceanlive.nova.icc.FiskerLauncher
import org.oceanlive.nova.media.CarSound
import org.oceanlive.nova.media.SoundRules
import org.oceanlive.nova.ui.kit.OutlinedButton
import kotlin.math.roundToInt

/** Whether this car's sound can be set at all (media/CarSound.kt): one with the car's sound library. */
@Composable
internal fun soundOffered(): Boolean {
    val context = LocalContext.current
    if (!LocalInspectionMode.current) LaunchedEffect(Unit) { CarSound.look(context) }
    return CarSound.flow.collectAsState().value.here == true && LocalPlatform.current == org.oceanlive.nova.Platform.ICC
}

/** The page's passing words, from any thread. */
@Composable
internal fun rememberSay(): (String) -> Unit {
    val toast = LocalToast.current
    return remember(toast) { val main = Handler(Looper.getMainLooper()); { words: String -> main.post { toast(words) }; Unit } }
}

/** A number with minus and plus as the looks but Stock draw it. */
@Composable
internal fun StepRow(title: String, value: String, line: String?, canLess: Boolean = true, canMore: Boolean = true, onStep: (Boolean) -> Unit) =
    SettingStepper(title, value, line, canLess, canMore, onStep) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = NovaColors.Ink, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(150.dp))
            OutlinedButton(onClick = { onStep(false) }, enabled = canLess) { Text("−") }
            Text(value, color = NovaColors.Ink, fontSize = 18.sp, modifier = Modifier.padding(horizontal = 14.dp))
            OutlinedButton(onClick = { onStep(true) }, enabled = canMore) { Text("+") }
        }
    }

/**
 * The car's sound: the equalizer with its presets, where it plays, and surround. Settings, "Sound" in every look, and in OV Oops
 * behind Media's "More" too. A change is heard at once; what stops it is said.
 */
@Composable
internal fun SoundSettings() {
    val context = LocalContext.current
    val openTab = LocalOpenTab.current
    val say = rememberSay()
    val s by CarSound.flow.collectAsState()
    val launcher by ClimateOverlay.launcher.collectAsState()
    val rhd = DriveSide.flow(context).collectAsState().value == true
    if (!LocalInspectionMode.current) LaunchedEffect(Unit) { ClimateOverlay.refreshLauncher(context); CarSound.refresh(context) }
    val now = s.settings
    // a change is made of what is there by then, not of what was drawn last: two fingers may move two sliders between two frames
    fun set(change: (SoundRules.Settings) -> SoundRules.Settings) = CarSound.set(context, change) { it?.let(say) }
    fun move(change: (SoundRules.Settings) -> SoundRules.Settings) = CarSound.move(context, change)
    if (launcher == FiskerLauncher.State.INSTALLED) {
        SettingStatus(SoundRules.LAUNCHER + ".", color = NovaColors.Warn)
        OutlinedButton(onClick = { SettingsFocus.request("Fisker's launcher"); openTab(Tab.SETTINGS) }, modifier = Modifier.padding(top = 12.dp)) { Text("Fisker's launcher") }
    } else (if (s.failed) CarSound.FAILED else s.kept)?.let { SettingStatus("$it.", color = NovaColors.Warn) }

    val low = LocalConfiguration.current.screenHeightDp < 600
    val high = if (low) 220.dp else 300.dp                                // upright all of it is there without scrolling
    val apart = Modifier.padding(top = 18.dp)
    val equalizer: @Composable () -> Unit = {
        Column {
            SoundTitle("Equalizer", SoundRules.line(now, s.five))
            SoundChoices(SoundRules.choices(now), SoundRules.chosen(now, s.five), apart) { i -> set { SoundRules.choose(it, i, s.five) } }
            ToneSliders(SoundRules.sliders(s.five), now.tones, high, apart, dim = s.flat,
                onMove = { t, level -> move { it.copy(tones = it.tones.with(t, level)) } }, onEnd = { t, level -> set { it.copy(tones = it.tones.with(t, level)) } })
        }
    }
    val keys: @Composable () -> Unit = {
        Row(apart, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            HoldKey("Hold to hear it flat", "Flat now", s.flat, enabled = now.tones.on(s.five).let { it != it.flat() }) { CarSound.flat(context, it) { why -> why?.let(say) } }
            SoundKey("Reset", enabled = now != now.reset(s.five)) { set { it.reset(s.five) } }
        }
    }
    // [fills]: the drawing takes what height there is
    val place: @Composable (Boolean) -> Unit = { fills ->
        Column {
            SoundTitle("Where it plays", "Drag the point, or tap a place")
            val areas = SoundRules.Area.entries
            SoundPlace(now.place, rhd, apart.then(if (fills) Modifier.weight(1f) else Modifier.height(if (low) 260.dp else 400.dp)), onMove = { p -> move { it.copy(place = p) } }, onEnd = { p -> set { it.copy(place = p) } })
            SoundChoices(areas.map { it.label }, SoundRules.Area.of(now.place)?.ordinal, apart) { i -> set { it.copy(place = areas[i].place) } }
        }
    }
    val surround: @Composable () -> Unit = {
        // a car whose amplifier says nothing about it hasn't got it
        if (s.around) {
            // as the amplifier says it, else as it was chosen here; neither: no side is lit
            val on = (s.surround ?: now.surround)?.let { if (it) 1 else 0 }
            val line = "Sound from all around you. In Park only"
            if (Stock.on) SettingPick("Surround", listOf("Off", "On"), on, line = line) { i -> set { it.copy(surround = i == 1) } }
            else { SoundTitle("Surround", line, 32.dp); SoundChoices(listOf("Off", "On"), on, apart) { i -> set { it.copy(surround = i == 1) } } }
        }
    }
    val note: @Composable () -> Unit = { SettingNote(NOTE + ".", Modifier.padding(top = 18.dp), line = NOTE) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 900.dp) Column {
            Beside(equalizer) { place(true) }
            Row(horizontalArrangement = Arrangement.spacedBy(BETWEEN)) { Column(Modifier.weight(LEFT)) { keys(); note() }; Column(Modifier.weight(RIGHT)) { surround() } }
        } else Column { equalizer(); keys(); Spacer(Modifier.height(16.dp)); place(false); surround(); note() }
    }
}

private val NOTE = "Each driver keeps their own sound" + if (SoundRules.CONFIRMED) "" else ". ${OwnerPreview.NEW}: listen to each change"
private val BETWEEN = 40.dp
private const val LEFT = 6f
private const val RIGHT = 5f

/** The page's two halves side by side, the [second] exactly as high as the [first], so that both end on one line. */
@Composable
private fun Beside(first: @Composable () -> Unit, second: @Composable () -> Unit) = Layout({ Box { first() }; Box(propagateMinConstraints = true) { second() } }) { (a, b), room ->
    val gap = BETWEEN.roundToPx()
    val left = ((room.maxWidth - gap) * LEFT / (LEFT + RIGHT)).roundToInt()
    val x = a.measure(Constraints.fixedWidth(left))
    val y = b.measure(Constraints.fixed(room.maxWidth - gap - left, x.height))
    layout(room.maxWidth, x.height) { x.place(0, 0); y.place(left + gap, 0) }
}

/** The name over a part of the page, and one line on it. */
@Composable
private fun SoundTitle(text: String, line: String, top: Dp = 18.dp) {
    if (Stock.on) { SettingTitle(text, line = line); return }
    RowTitle(text, Modifier.padding(top = top), color = NovaColors.Ink, fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = NovaType.Lead)
    Text(line, Modifier.padding(top = 4.dp), color = NovaColors.Muted, fontSize = NovaType.Secondary)
}
