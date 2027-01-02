package org.oceanlive.nova.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * The signs of Settings: which one stands before a setting's name ([SETTING_SIGNS], for every look), and those in a choice.
 * They stand in the margin beside the names: nothing moves for them and no words get less room. Decoration, silent for TalkBack.
 */

/** A small picture: one of the line icons, a logo, or an app by its own icon. */
sealed interface Sign {
    /** In the colour of the words beside it. */
    data class Line(val icon: NovaIcon) : Sign
    /** Driftwood's own mark. */
    data object Driftwood : Sign
    /** Pulse's wave, always yellow. */
    data object Pulse : Sign
    /** CoastPlay as it is installed here; without it none. */
    data object CoastPlay : Sign
}

/** The color of Pulse's own sign, whatever the theme. */
internal val PulseYellow = Color(0xFFF2B417)

/** Pure: the sign before a setting or a section, by its name; null: none fits, or it is a part of the setting over it. */
internal fun signOf(title: String): Sign? = SETTING_SIGNS[title]

internal val SETTING_SIGNS: Map<String, Sign> = buildMap {
    fun NovaIcon.on(vararg names: String) { for (n in names) check(put(n, Sign.Line(this)) == null) { n } }
    // ---- the screen and its looks
    NovaIcon.WHEEL.on("Driving side", "Steering wheel", "Car buttons", "Use the car's buttons", "Phone button on the wheel", "Also heat the steering wheel")
    NovaIcon.TUNE.on("Quick settings", "Equalizer")
    NovaIcon.RULER.on("Units")
    NovaIcon.APPS.on("Close background apps", "Pages")
    NovaIcon.POWER.on("Start with the car")
    NovaIcon.KEYPAD.on("Button actions")
    NovaIcon.KEY_LIGHT.on("Button lights")
    NovaIcon.EYE.on("Floating buttons")
    NovaIcon.LAMP.on("Ambient lighting")
    NovaIcon.PALETTE.on("Theme")
    NovaIcon.FONT.on("Font")
    NovaIcon.GIFT.on("Holiday")
    NovaIcon.STAR.on("Galaxy theme", "Shortcuts", "Dock shortcuts")
    NovaIcon.DAY_NIGHT.on("Appearance")
    NovaIcon.GLOBE.on("Language")
    NovaIcon.ROOF.on("Roof")
    NovaIcon.SUN.on("Automatic brightness")
    NovaIcon.LIST.on("Settings layout", "What you can say")
    NovaIcon.ROTATE.on("Screen orientation")
    NovaIcon.CLOCK.on("Screen sleep time")
    NovaIcon.DOCK.on("Dock tabs", "Dock position")
    NovaIcon.SCREEN.on("Screen", "Driftwood while driving", "Stay on screen while driving", "Keep Driftwood on screen in Drive", "Show on the car's screen", "Screen off")
    NovaIcon.BELL.on("Show notifications")
    // ---- driving, trips and charging
    NovaIcon.GAUGE.on("Driver display", "Open FiPilot's speed warning on start")
    NovaIcon.TURN_RIGHT.on("Directions on the driver display", "Directions on the car's driver display")
    NovaIcon.WARNING.on("Driver warnings", "Warning lights", "Fault codes", "Fault code descriptions")
    NovaIcon.CAMERA.on("Turn signal camera", "Dashcam (test)")
    NovaIcon.PLUG.on("Charging", "Charge limit", "Chargers", "Charger status key")
    NovaIcon.BATTERY.on("Battery at arrival")
    NovaIcon.ROUTE_CHARGE.on("Route planner", "Battery at charging stops", "ABRP live data")
    NovaIcon.BOLT.on("Minimum charger power", "Charging current")
    NovaIcon.PRICE.on("Electricity price")
    NovaIcon.ROAD.on("Road view", "Road view on Home")
    NovaIcon.ROUTE.on("Trips", "Trip history")
    NovaIcon.MAP.on("Map")
    NovaIcon.TIRE.on("Tires", "Tire pressures")
    // ---- music and voice
    NovaIcon.MUSIC.on("Media", "Music source")
    NovaIcon.IMAGE.on("Cover art", "Look up cover art online", "Your picture", "Background picture")
    NovaIcon.MIC.on("Karaoke", "Microphone")
    NovaIcon.PAUSE.on("Pause music while you talk", "Pause music while listening")
    NovaIcon.VOLUME.on("Sound", "Speak replies")
    NovaIcon.PLAY.on("Now playing", "Demo", "Take the tour again", "Show the tour again")
    NovaIcon.VOICE.on("Voice", "Voice commands")
    NovaIcon.DOWNLOAD.on("Voice model")
    NovaIcon.CHAT.on("Hey Nova")
    NovaIcon.SPARK.on("Copilot", "Use the copilot")
    // ---- connections and drivers
    NovaIcon.WIFI.on("Wi-Fi")
    NovaIcon.BLUETOOTH.on("Bluetooth")
    NovaIcon.SIGNAL.on("Car's internet")
    NovaIcon.PHONE.on("Phone", "Calls on this screen")
    NovaIcon.MOBILE.on("Trips from your phone", "Knows you by your phone")
    NovaIcon.FILE.on("Files from your phone")
    NovaIcon.PERSON.on("Profiles", "Driver", "Ocean Live account")
    NovaIcon.HELP.on("Ask who is driving", "Ask who's driving at start", "Help")
    NovaIcon.PLUS.on("Add a driver")
    NovaIcon.PIN.on("Favorite places", "Places and the trip planner's choices")
    // ---- the car
    NovaIcon.CLIMATE.on("Climate bar", "Driftwood climate strip", "Show Adjust on the climate bar", "My climate", "Climate by voice", "Climate on Auto at start", "Set climate to Auto at start")
    NovaIcon.BATTERY_12V.on("12 V battery")
    NovaIcon.PULSE.on("Car health")
    NovaIcon.WINDOWS.on("Tell me what's open")
    NovaIcon.CAR_SIGNAL.on("Car data", "Car data source", "Car data bridge")
    NovaIcon.SEAT.on("Automatic heated seats")
    NovaIcon.TENT.on("Camping mode")
    NovaIcon.SETTINGS.on("Fisker's own settings")
    NovaIcon.HOME.on("Fisker's launcher", "Open Driftwood instead of Fisker's home", "Home map")
    // ---- software
    NovaIcon.UPDATE.on("Updates", "Automatic updates")
    NovaIcon.FLASK.on("Beta updates", "Beta updates (earlier, less tested)")
    NovaIcon.INFO.on("About")
    NovaIcon.WRENCH.on("Developer options", "Developer tools")
    put("Driftwood", Sign.Driftwood); put("This Driftwood", Sign.Driftwood)
    put("CoastPlay", Sign.CoastPlay); put("Install CoastPlay", Sign.CoastPlay)
}

/** Day or night, in the order of [org.oceanlive.nova.nav.map.MapTheme.Mode]. */
internal val DAY_SIGNS = org.oceanlive.nova.nav.map.MapTheme.Mode.entries.map {
    Sign.Line(when (it) {
        org.oceanlive.nova.nav.map.MapTheme.Mode.AUTO -> NovaIcon.DAY_NIGHT
        org.oceanlive.nova.nav.map.MapTheme.Mode.DAY -> NovaIcon.SUN
        org.oceanlive.nova.nav.map.MapTheme.Mode.NIGHT -> NovaIcon.MOON
    })
}

/** Set by a page of Settings whose names have room for a sign beside them (not on a small screen); everywhere else there is none. */
internal val LocalSignRoom = staticCompositionLocalOf { false }

/** What stands in a button: a name there has no margin beside it, so its sign would lie across the button's edge. */
@Composable
internal fun InButton(content: @Composable () -> Unit) = CompositionLocalProvider(LocalSignRoom provides false, content = content)

/** A sign's size, and the air between it and the name. */
internal val SIGN = 32.dp
internal val SIGN_AIR = 10.dp

/** The sign of [title] beside this name, out in the margin and at the name's middle. */
@Composable
internal fun Modifier.settingSign(title: String, ink: Color = if (Stock.on) Stock.colours.ink else NovaColors.Ink): Modifier {
    if (!LocalSignRoom.current) return this
    val sign = signOf(title) ?: return this
    val app = appOf(sign)
    if (sign is Sign.CoastPlay && app == null) return this
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return drawBehind {
        val s = SIGN.toPx(); val out = SIGN_AIR.toPx()
        translate(if (rtl) size.width + out else -out - s, (size.height - s) / 2) { drawSign(sign, ink, s, app) }
    }
}

/** The same for a row in a section: none where the section's own name has that sign already. */
@Composable
internal fun Modifier.rowSign(title: String, ink: Color = NovaColors.Ink): Modifier {
    val section = LocalSettingsSection.current
    return if (title == section || !Stock.on && section != null && signOf(section) == signOf(title)) this else settingSign(title, ink)
}

/** A sign by itself, [size] large. */
@Composable
internal fun SignPicture(sign: Sign, ink: Color, size: Dp, modifier: Modifier = Modifier) {
    val app = appOf(sign)
    Canvas(modifier.size(size)) { drawSign(sign, ink, this.size.minDimension, app) }
}

/** The words of a choice with its sign before them; just the words without one. */
@Composable
internal fun Signed(sign: Sign?, ink: Color, size: Dp, words: @Composable RowScope.() -> Unit) {
    if (sign == null || sign is Sign.CoastPlay && appOf(sign) == null) { Row { words() }; return }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CHOICE_AIR)) { SignPicture(sign, ink, size); words() }
}

/** What a control beside a setting's name may take ([Beside] says): whether [wide] px instead of [plain] leave the words over it as they are. */
internal class BesideRoom { var takes: (plain: Int, wide: Int) -> Boolean = { _, _ -> true } }
internal val LocalBesideRoom = staticCompositionLocalOf<BesideRoom?> { null }

/** A choice with its signs where they have room, else without: they never move it, make it higher, or take a line from the words beside it. [words]: given true, with signs. */
@Composable
internal fun RoomForSigns(modifier: Modifier = Modifier, words: @Composable (Boolean) -> Unit) {
    val beside = LocalBesideRoom.current
    androidx.compose.ui.layout.SubcomposeLayout(modifier) { k ->
        val loose = k.copy(minHeight = 0)
        val plain = subcompose(false) { words(false) }.map { it.measure(loose) }
        val w = plain.maxOfOrNull { it.width } ?: 0
        val signed = subcompose(true) { words(true) }.map { it.measure(androidx.compose.ui.unit.Constraints(minWidth = w)) }
        val s = signed.maxOfOrNull { it.width } ?: 0
        val fits = s <= k.maxWidth && (signed.maxOfOrNull { it.height } ?: 0) <= (plain.maxOfOrNull { it.height } ?: 0) && (s <= w || beside == null || beside.takes(w, s))
        val shown = if (fits) signed else plain
        layout(shown.maxOfOrNull { it.width } ?: 0, shown.maxOfOrNull { it.height } ?: 0) { for (p in shown) p.place(0, 0) }
    }
}

/** Between a choice's sign and its words. */
internal val CHOICE_AIR = 8.dp

private fun DrawScope.drawSign(sign: Sign, ink: Color, s: Float, app: ImageBitmap?) {
    when (sign) {
        is Sign.Line -> drawIcon(sign.icon, ink, s)
        Sign.Pulse -> drawIcon(NovaIcon.PULSE_UNIT, PulseYellow, s)
        Sign.Driftwood -> inset(0f, 0f, size.width - s, size.height - s) { drawDriftwoodMark() }
        Sign.CoastPlay -> if (app != null) drawImage(app, dstOffset = IntOffset.Zero, dstSize = IntSize(s.toInt(), s.toInt()))
    }
}

private fun DrawScope.drawIcon(icon: NovaIcon, ink: Color, s: Float) = (s / 24f).let { k ->
    drawPath(atSize(icon.path, k), ink, style = if (icon.filled) Fill else Stroke(1.8f * k, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** The installed app's own icon for a [sign] that is one; null for the others, without the app, and until it is read. */
@Composable
private fun appOf(sign: Sign): ImageBitmap? = if (sign is Sign.CoastPlay) rememberCoastPlay()?.let { rememberAppIcon(it) } else null

/** An installed app's own icon, read off the main thread and kept; null until then, or when Android has none. */
@Composable
internal fun rememberAppIcon(pkg: String): ImageBitmap? {
    if (LocalInspectionMode.current) return AppsList.preview(pkg)
    val context = LocalContext.current
    val icon by produceState(AppIcons.kept.get(pkg), pkg) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()?.also { AppIcons.kept.put(pkg, it) }
        }
    }
    return icon
}

private object AppIcons { val kept = android.util.LruCache<String, ImageBitmap>(8) }
