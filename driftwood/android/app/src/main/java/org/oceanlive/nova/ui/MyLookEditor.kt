package org.oceanlive.nova.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.oceanlive.nova.Hub
import org.oceanlive.nova.car.Driving
import org.oceanlive.nova.icc.ClimateColours
import org.oceanlive.nova.icc.ClimateControl
import org.oceanlive.nova.icc.ClimatePages
import org.oceanlive.nova.icc.StripDesign
import org.oceanlive.nova.icc.StripPainter
import org.oceanlive.nova.ui.kit.OutlinedButton
import org.oceanlive.nova.ui.kit.Slider

/** Colours to start from; the sliders and the code make any other. */
internal val ACCENTS = listOf(0x5CE1E6, 0x4DA3FF, 0x8AB4F8, 0x9B8CFF, 0xC792FF, 0xFF5FD7, 0xFF8FD0, 0xFF4343, 0xFF9A52, 0xF2C14E, 0x7FF0C2, 0xF4F4F5)
internal val GROUNDS = listOf(0x000000, 0x111213, 0x050F22, 0x0E0820, 0x1A1024, 0x07140F, 0x02111A, 0x1C0A0A, 0x151210, 0xFFFFFF, 0xFBF4E6, 0xE9F1FA)

/** Settings, Theme: every look in one list, then the driver's own and a new one; under it the page of the one that is on, when it is the driver's. */
@Composable
fun ThemePicker(page: Boolean = false) {
    val context = LocalContext.current
    val toast = LocalToast.current
    // read so it is drawn again on a change: the chosen names are plain, and change only together with this
    Themes.current
    val mine = MyLooks.find(Themes.chosenMine)
    val now = mine?.title ?: NovaLooks.byName(Themes.chosenName).title
    OneLine("Theme", page = page) {
        Dropped("Theme", now, { Text(now, maxLines = 1) }) { close ->
            ThemeList({ close(); Themes.set(context, it) }) {
                close()
                val stock = Stock.on
                if (MyLooks.make(context) == null) toast("That's ${MyLooks.MAX} themes. Delete one to make another.")
                // OV Oops has a Settings page of its own, which closes with it: the theme's opens instead
                else if (stock) SettingsFocus.request("Theme")
            }
        }
    }
    if (mine != null) MyLookEditor(mine)
}

/** What the list of [ThemePicker] holds: each look with its picture. [onNew]: "Make your own theme". */
@Composable
internal fun ThemeList(onPick: (NovaLook) -> Unit, onNew: () -> Unit) {
    // Themes.hour is state: Night Sky's picture follows the clock with the app
    for (look in NovaLooks.all) ThemeItem(look.at(Themes.hour), Themes.chosenMine == null && look.name == Themes.chosenName) { onPick(look) }
    for (m in MyLooks.all) androidx.compose.runtime.key(m.id) {
        val whole = remember(m) { m.look() }
        ThemeItem(whole.at(Themes.hour).after(Themes.night), m.id == Themes.chosenMine) { onPick(whole) }
    }
    DropdownMenuItem(modifier = Modifier.width(560.dp).heightIn(min = 72.dp), onClick = onNew,
        text = { Text("Make your own theme", fontSize = NovaType.Body, color = NovaColors.Ink) })
}

@Composable
private fun ThemeItem(look: NovaLook, on: Boolean, onPick: () -> Unit) =
    DropdownMenuItem(modifier = Modifier.width(560.dp).semantics { selected = on }.background(if (on) NovaColors.CyanSoft else androidx.compose.ui.graphics.Color.Transparent), onClick = onPick, text = {
        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            ThemeMiniature(look, Modifier.width(112.dp).height(66.dp).edge(1.dp, NovaColors.Edge, miniFrame(look)))
            Column {
                Text(look.title, fontFamily = AppFonts.heading(look), fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, fontSize = NovaType.Body, color = NovaColors.Ink, maxLines = 1)
                Text(look.description, color = NovaColors.Muted, fontSize = NovaType.Secondary, maxLines = 2)
            }
        }
    })

/**
 * The page of the theme that is on. What is tapped is there at once; a slider changes the small picture as it moves and the
 * screen when it is let go, since the whole app is drawn again then. Not while the car is driving.
 */
@Composable
private fun MyLookEditor(saved: MyLook) {
    val context = LocalContext.current
    val toast = LocalToast.current
    val bar = LocalPlatform.current == org.oceanlive.nova.Platform.ICC
    val car by Hub.state.collectAsState()
    if (Driving.knownDriving(car.vehicle)) {
        SettingStatus("Your theme can be changed when the car has stopped.", Modifier.padding(top = 18.dp))
        return
    }
    var draft by remember(saved) { mutableStateOf(saved) }
    val change: (MyLook) -> Unit = { draft = it; MyLooks.change(context, it) }
    val whole = remember(draft) { draft.look() }
    // the half of the day whose colours are picked: the one that is on, until the other is chosen
    var atNight by remember(saved.id) { mutableStateOf(Themes.night) }
    val look = whole.after(atNight)
    val start = remember(draft.base) { draft.start() }
    val plain = start.after(atNight).palette
    val accent = if (atNight) draft.nightAccent else draft.accent
    val ground = if (atNight && draft.night) draft.nightGround else draft.ground
    // what is there without one of its own: at night the accent of the day, where one was picked
    val noAccent = draft.accent?.takeIf { atNight } ?: plain.accent.rgb()
    val noGround = draft.ground?.takeIf { atNight && start.nightPalette == null } ?: plain.deep.rgb()
    val shape = rounded(24.dp)
    Column(Modifier.fillMaxWidth().padding(top = 14.dp).background(NovaColors.haze(0x0D), shape).edge(1.dp, NovaColors.Edge, shape).padding(20.dp)) {
        val frame = rounded(18.dp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ThemeMiniature(look, Modifier.width(196.dp).height(PREVIEW).edge(1.dp, NovaColors.Edge, frame))
            if (bar) Box(Modifier.weight(1f)) { ClimateBarPicture(draft, look) }
        }
        // saved when the typing stops, or the page is left before that: the whole app is drawn again for it
        var name by rememberDraft(saved.title)
        val rename by androidx.compose.runtime.rememberUpdatedState { if (name.isNotBlank() && name != draft.title) change(draft.copy(title = name)) }
        LaunchedEffect(name) { kotlinx.coroutines.delay(800); rename() }
        androidx.compose.runtime.DisposableEffect(saved.id) { onDispose { rename() } }
        val gap = Modifier.padding(top = 18.dp)
        OneLine("Theme name", gap) {
            val spoken = Lang.t("Theme name")
            OutlinedTextField(value = name, onValueChange = { name = MyLook.title(it) }, singleLine = true, modifier = Modifier.width(380.dp).semantics { contentDescription = spoken })
        }
        DayOrNight(atNight, gap) { atNight = it }
        ColorLine("Accent color", accent ?: noAccent, noAccent, accent == null, ACCENTS, { draft.withAccent(atNight, it).look().after(atNight) }, gap, { draft = draft.withAccent(atNight, it) }) { change(draft.withAccent(atNight, it)) }
        MyPalette.mistaken(look.palette)?.let { SettingStatus("Close to the color Driftwood uses for $it. Another one is easier to tell apart at a glance.", Modifier.padding(top = 6.dp), NovaColors.Warn) }
        ColorLine("Background color", ground ?: noGround, noGround, ground == null, GROUNDS, { draft.withGround(atNight, it).look().after(atNight) }, gap, { draft = draft.withGround(atNight, it) }) { change(draft.withGround(atNight, it)) }
        PictureEdit(draft, gap, { draft = it }, change) { change(draft) }
        SettingDrop("Cards", SurfaceStyle.entries.map { it.label }, look.surfaces.style.ordinal, gap) { change(draft.copy(cards = SurfaceStyle.entries[it])) }
        SlideLine("Round corners", look.cornerScale, 0f..MyLook.MAX_CORNERS, gap, { draft = draft.copy(corners = it) }) { change(draft) }
        val fonts = MyFont.entries.filter { it.forText }
        SettingDrop("Font", fonts.map { it.label } + "Theme", if (draft.heading == null && draft.body == null) fonts.size else fonts.indexOf(draft.body).takeIf { it >= 0 && draft.heading == draft.body },
            gap, fonts = fonts.map { it.family } + start.ownBody) { change(draft.copy(heading = fonts.getOrNull(it), body = fonts.getOrNull(it))) }
        // the climate bar under the screen (icc/ClimateOverlay.kt), Driftwood's own and not Fisker's; it follows as soon as a slider is let go
        if (bar) OneLine("Bar design", gap) {
            Dropped("Bar design", draft.stripDesign.title, { Text(draft.stripDesign.title, maxLines = 1) }) { close ->
                DesignList(draft, saved.stripDesign) { close(); change(draft.withStrip(it)) }
            }
        }

        // ---- the theme as a whole
        var sure by remember(saved.id) { mutableStateOf(false) }
        LaunchedEffect(sure) { if (sure) { kotlinx.coroutines.delay(5_000); sure = false } }
        Row(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = { if (MyLooks.make(context, copy = true) == null) toast("That's ${MyLooks.MAX} themes. Delete one to make another.") }) { Text("Duplicate this theme") }
            OutlinedButton(onClick = { if (sure) MyLooks.delete(context, saved.id) else sure = true }) { Text(if (sure) "Tap again to delete" else "Delete this theme") }
        }
    }
}

/** Whose colours the lines under it are: those of the day, or those after dark. */
@Composable
internal fun DayOrNight(night: Boolean, modifier: Modifier = Modifier, page: Boolean = false, onPick: (Boolean) -> Unit) =
    OneLine("Colors for", modifier, page = page) { DropButton("Colors for", listOf("Day", "Night"), if (night) 1 else 0) { onPick(it == 1) } }

private val PREVIEW = 116.dp

/** The climate bar's designs as this theme makes them, the one that is on with the driver's own changes. [saved]: an older one stays in the list while it is used. */
@Composable
internal fun DesignList(draft: MyLook, saved: StripDesign, onPick: (StripDesign) -> Unit) {
    for (d in StripDesign.entries.filter { it.offered || it == saved }) {
        val on = d == draft.stripDesign
        val shown = remember(d, draft) { draft.withStrip(d) }
        val look = remember(shown) { shown.look() }.after(Themes.night)
        Column(Modifier.width(420.dp).press(role = Role.RadioButton) { onPick(d) }.semantics { selected = on }
            .background(if (on) NovaColors.CyanSoft else androidx.compose.ui.graphics.Color.Transparent).padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(d.title, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, fontSize = NovaType.Body, color = NovaColors.Ink)
            Text(d.line, color = NovaColors.Muted, fontSize = NovaType.Secondary, modifier = Modifier.padding(bottom = 6.dp))
            ClimateBarPicture(shown, look)
        }
    }
}

/** Part of the bar as the theme makes it, drawn by what draws the bar itself: the fan, the A/C on, a seat at 2 of 3, a temperature. */
@Composable
private fun ClimateBarPicture(draft: MyLook, look: NovaLook) {
    val corners = draft.stripCorners; val rim = draft.stripRim
    val context = LocalContext.current
    val painter = remember(look) { StripPainter(context).apply { wear(look.strip ?: StripStyle(), ClimateColours.of(look)) } }
    val c = remember(look) { ClimateColours.of(look) }
    val shape = androidx.compose.foundation.shape.RoundedCornerShape((28 * corners).dp)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(56.dp).background(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to c.end, .5f to c.mid, 1f to c.end), shape)
        .edge(if (rim) 3.dp else 1.dp, if (rim) c.onFill else NovaColors.Edge, shape).clip(shape)) {
        // the bar's own height fills the picture; as many of the places as there is room for
        val k = size.height / ClimatePages.Sizes.STRIP_H
        val shown = SAMPLE.take((size.width / k / PLACE).toInt().coerceIn(1, SAMPLE.size))
        val w = size.width / k / shown.size
        drawIntoCanvas { canvas ->
            val cv = canvas.nativeCanvas
            cv.save(); cv.scale(k, k)
            val bar = android.graphics.RectF(0f, 0f, size.width / k, ClimatePages.Sizes.STRIP_H.toFloat())
            painter.ground(cv, bar)
            for ((i, s) in shown.withIndex()) painter.place(cv, bar, s, ClimatePages.look(s, SAMPLED, false), SAMPLED, w * (i + .5f), w, rhd = false)
            cv.restore()
        }
    }
}
private val SAMPLE = listOf(ClimatePages.Slot.Fan, ClimatePages.Slot.Toggle(ClimateControl.Control.AC), ClimatePages.Slot.Seat(true), ClimatePages.Slot.Temp(true))
/** A place is at least this wide in the picture, in the bar's own pixels: nearly as wide as on the bar. */
private const val PLACE = 140f
private val SAMPLED = ClimatePages.Readings(driverT = 21.0, fan = 3, toggles = mapOf(ClimateControl.Control.AC to true), seats = mapOf(true to 2))

/** The driver's own picture behind everything, and how much of the background color lies over it. */
@Composable
private fun PictureEdit(draft: MyLook, gap: Modifier, onDraft: (MyLook) -> Unit, change: (MyLook) -> Unit, onEnd: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var said by remember { mutableStateOf("") }
    val on = draft.art == MyArt.PICTURE && draft.picture != null
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        said = "Copying the picture…"
        scope.launch {
            val name = withContext(Dispatchers.IO) { Wallpaper.copy(context.applicationContext, uri, draft.id) }
            said = if (name == null) "That file couldn't be read as a picture." else ""
            // the theme as it is by now: something else may have been changed while it was read
            if (name != null) MyLooks.find(draft.id)?.let { change(it.copy(art = MyArt.PICTURE, picture = name)) } ?: Wallpaper.delete(context, name)
        }
    }
    OneLine("Background picture", gap) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = {
                runCatching { pick.launch(arrayOf("image/*")) }.onFailure { said = "This screen has no app to pick a file with." }
            }) { Text(if (draft.picture == null) "Pick a picture" else "Pick another") }
            if (draft.picture != null) OutlinedButton(onClick = { change(draft.copy(art = draft.art.takeIf { it != MyArt.PICTURE }, picture = null)) }) { Text("Remove it") }
        }
    }
    if (said.isNotEmpty()) SettingStatus(said, Modifier.padding(top = 6.dp))
    // never so bright that the words on it can't be read
    if (on) SlideLine("How much it is dimmed", draft.look().dim, .5f..1f, gap, { onDraft(draft.copy(dim = it)) }, onEnd)
}
